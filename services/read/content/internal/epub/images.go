package epub

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"image"
	"image/color"
	_ "image/gif" // register decoder
	"image/jpeg"
	_ "image/png" // register decoder
	"log/slog"
	"sync"
	"sync/atomic"
	"time"

	"github.com/andrew-craig/cairn-reader/pkg/rss/fetch"
	"golang.org/x/image/draw"
	_ "golang.org/x/image/webp" // register decoder
	"golang.org/x/net/html"
)

const (
	// fetchBudget bounds the time spent on all of an article's images. It has
	// to leave room within the servers' 30s WriteTimeout.
	fetchBudget = 20 * time.Second

	fetchConcurrency = 6
	maxImages        = 100
	maxDownloadSize  = 10 << 20 // bytes per image, as served
	maxTotalSize     = 20 << 20 // bytes of all images, as embedded

	// maxPixels bounds the memory a decoded image takes: a small file can
	// declare huge dimensions. It fits a 24-megapixel photo.
	maxPixels = 25_000_000

	// maxWidth is the screen width of a 10.3" e-reader; most are smaller.
	// Height isn't limited, as that would make tall infographics unreadable.
	maxWidth = 1404

	// maxOriginalSize is the largest JPEG or PNG embedded as is.
	maxOriginalSize = 1 << 20
	jpegQuality     = 85
)

// decodeSlot allows one decoded image in memory at a time across all exports:
// a single large 16-bit PNG takes over 200 MB, and small hosts have 1 GB.
var decodeSlot = make(chan struct{}, 1)

var errTrackingPixel = errors.New("tracking pixel")

// bookImage is one image of the article, used by one or more <img> nodes.
type bookImage struct {
	url   string
	nodes []*html.Node

	// Set by fetchImages: data is nil when the image is left out, err says why.
	Name      string
	MediaType string
	data      []byte
	err       error
}

// place points n at the embedded image, or replaces it when there is none:
// with its alt text, or nothing for a tracking pixel.
func (img *bookImage) place(n *html.Node) {
	if img.data != nil {
		n.Attr = append(n.Attr, html.Attribute{Key: "src", Val: img.Name})
		return
	}
	if alt := attr(n, "alt"); alt != "" && !errors.Is(img.err, errTrackingPixel) {
		n.Parent.InsertBefore(&html.Node{Type: html.TextNode, Data: "[" + alt + "]"}, n)
	}
	n.Parent.RemoveChild(n)
}

// fetchImages downloads and converts images. A failing image is left without
// data; the only error is ctx being cancelled by the caller.
func fetchImages(ctx context.Context, images []*bookImage) error {
	start := time.Now()
	budget, cancel := context.WithTimeout(ctx, fetchBudget)
	defer cancel()

	var total atomic.Int64
	var wg sync.WaitGroup
	slots := make(chan struct{}, fetchConcurrency)
	for i, img := range images {
		if i >= maxImages {
			img.err = errors.New("too many images")
			continue
		}
		slots <- struct{}{}
		wg.Go(func() {
			defer func() { <-slots }()
			data, mediaType, err := fetchImage(budget, img.url)
			if err == nil && total.Add(int64(len(data))) > maxTotalSize {
				total.Add(-int64(len(data)))
				err = errors.New("article's images exceed the total size limit")
			}
			if err != nil {
				img.err = err
				return
			}
			img.data, img.MediaType = data, mediaType
			img.Name = fmt.Sprintf("images/%d.%s", i, mediaType[len("image/"):])
		})
	}
	wg.Wait()

	embedded := 0
	for _, img := range images {
		if img.err != nil {
			slog.Debug("epub: image left out", slog.Any("error", img.err))
		} else {
			embedded++
		}
	}
	slog.Info("epub: images fetched",
		slog.Int("found", len(images)),
		slog.Int("embedded", embedded),
		slog.Int64("bytes", total.Load()),
		slog.Duration("duration", time.Since(start)),
	)
	return ctx.Err()
}

// fetchImage downloads one image through the SSRF-guarded client and returns
// it in a form e-readers can show.
func fetchImage(ctx context.Context, url string) (data []byte, mediaType string, err error) {
	// The decoders run on untrusted input outside the request goroutine, where
	// the recovery middleware wouldn't catch a panic.
	defer func() {
		if r := recover(); r != nil {
			err = fmt.Errorf("decoder panic: %v", r)
		}
	}()

	resp, err := fetch.Fetch(ctx, url, fetch.FetchOpts{MaxBodySize: maxDownloadSize})
	if err != nil {
		return nil, "", err
	}

	select {
	case decodeSlot <- struct{}{}:
		defer func() { <-decodeSlot }()
	case <-ctx.Done():
		return nil, "", ctx.Err()
	}
	return convertImage(resp.Body)
}

// convertImage returns original as is when it is a JPEG or PNG of reasonable
// size, and as a JPEG no wider than the screen otherwise. KOReader itself can show
// GIF and WebP too, but not every e-reader can.
func convertImage(original []byte) (data []byte, mediaType string, err error) {
	config, format, err := image.DecodeConfig(bytes.NewReader(original))
	if err != nil {
		return nil, "", err
	}
	if config.Width <= 1 || config.Height <= 1 {
		return nil, "", errTrackingPixel
	}
	if config.Width > maxPixels/config.Height {
		return nil, "", fmt.Errorf("image is too large: %dx%d", config.Width, config.Height)
	}
	// Decode even when the original is used, so a corrupt file is left out.
	src, _, err := image.Decode(bytes.NewReader(original))
	if err != nil {
		return nil, "", err
	}

	if config.Width <= maxWidth && len(original) <= maxOriginalSize && (format == "jpeg" || format == "png") && config.ColorModel != color.CMYKModel {
		return original, "image/" + format, nil
	}

	var out bytes.Buffer
	if err := jpeg.Encode(&out, toScreen(src), &jpeg.Options{Quality: jpegQuality}); err != nil {
		return nil, "", err
	}
	return out.Bytes(), "image/jpeg", nil
}

// toScreen shrinks src to maxWidth if it is wider, and puts it on a white
// background in case it is transparent. It goes in steps of at most half:
// ApproxBiLinear skips pixels when shrinking further than that, and the scalers
// that don't need several times the image's own memory.
func toScreen(src image.Image) image.Image {
	size := src.Bounds().Size()
	target := size
	if size.X > maxWidth {
		target = image.Pt(maxWidth, max(1, size.Y*maxWidth/size.X))
	}
	for {
		size = image.Pt(max(target.X, size.X/2), max(target.Y, size.Y/2))
		dst := image.NewRGBA(image.Rectangle{Max: size})
		draw.Draw(dst, dst.Bounds(), image.White, image.Point{}, draw.Src)
		draw.ApproxBiLinear.Scale(dst, dst.Bounds(), src, src.Bounds(), draw.Over, nil)
		if size == target {
			return dst
		}
		src = dst
	}
}
