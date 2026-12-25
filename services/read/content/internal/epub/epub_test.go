package epub

import (
	"archive/zip"
	"bytes"
	"context"
	"encoding/base64"
	"encoding/binary"
	"encoding/xml"
	"errors"
	"fmt"
	"hash/crc32"
	"image"
	"image/color"
	"image/gif"
	"image/jpeg"
	"image/png"
	"io"
	"math/rand"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/andrew-craig/cairn-reader/pkg/rss/fetch/fetchtest"
	"github.com/andrew-craig/cairn-reader/services/read/content/internal/models"
	"github.com/google/uuid"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func testContent(html string) *models.Content {
	author := "Ann & Bob <editors>"
	published := time.Date(2026, 3, 4, 5, 6, 7, 0, time.UTC)
	return &models.Content{
		ID:          uuid.MustParse("5a1c0f0e-8d1b-4c55-9d62-0f5c3a7d1e21"),
		Title:       `Fish & "Chips" <review>`,
		Author:      &author,
		OriginalURL: "https://example.com/post?a=1&b=2",
		PublishedAt: &published,
		UpdatedAt:   time.Date(2026, 3, 5, 0, 0, 0, 0, time.UTC),
		CleanedHTML: html,
	}
}

// build exports html, allowing images from loopback test servers, and returns
// the archive's files after checking its structure.
func build(t *testing.T, content *models.Content) map[string]string {
	t.Helper()
	data, err := Build(fetchtest.AllowLoopback(context.Background()), content)
	require.NoError(t, err)
	return open(t, data)
}

type opf struct {
	Identifier string `xml:"metadata>identifier"`
	Title      string `xml:"metadata>title"`
	Creator    string `xml:"metadata>creator"`
	Date       string `xml:"metadata>date"`
	Source     string `xml:"metadata>source"`
	Language   string `xml:"metadata>language"`
	Items      []struct {
		Href      string `xml:"href,attr"`
		MediaType string `xml:"media-type,attr"`
	} `xml:"manifest>item"`
}

// open unzips an EPUB and checks what every reader relies on: the mimetype
// entry, well-formed XML, and a manifest that lists exactly the files present.
func open(t *testing.T, data []byte) map[string]string {
	t.Helper()
	zr, err := zip.NewReader(bytes.NewReader(data), int64(len(data)))
	require.NoError(t, err)

	require.Equal(t, "mimetype", zr.File[0].Name)
	require.Equal(t, zip.Store, zr.File[0].Method)
	require.Empty(t, zr.File[0].Extra)

	files := map[string]string{}
	for _, f := range zr.File {
		r, err := f.Open()
		require.NoError(t, err)
		body, err := io.ReadAll(r)
		require.NoError(t, err)
		files[f.Name] = string(body)

		if strings.HasSuffix(f.Name, "ml") || strings.HasSuffix(f.Name, ".opf") {
			dec := xml.NewDecoder(bytes.NewReader(body))
			for {
				token, err := dec.Token()
				if errors.Is(err, io.EOF) {
					break
				}
				require.NoError(t, err, "%s isn't well-formed:\n%s", f.Name, body)
				if start, ok := token.(xml.StartElement); ok {
					seen := map[xml.Name]bool{}
					for _, a := range start.Attr {
						require.False(t, seen[a.Name], "duplicate attribute %s in %s", a.Name.Local, f.Name)
						seen[a.Name] = true
					}
				}
			}
		}
	}
	require.Equal(t, "application/epub+zip", files["mimetype"])

	want := []string{"mimetype", "META-INF/container.xml", "OEBPS/content.opf"}
	for _, item := range metadata(t, files).Items {
		want = append(want, "OEBPS/"+item.Href)
	}
	var got []string
	for name := range files {
		got = append(got, name)
	}
	require.ElementsMatch(t, want, got)
	return files
}

func metadata(t *testing.T, files map[string]string) opf {
	t.Helper()
	var doc opf
	require.NoError(t, xml.Unmarshal([]byte(files["OEBPS/content.opf"]), &doc))
	return doc
}

func embeddedImages(files map[string]string) (names []string) {
	for name := range files {
		if strings.HasPrefix(name, "OEBPS/images/") {
			names = append(names, name)
		}
	}
	return names
}

func testImage(w, h int) *image.RGBA {
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	for i := range img.Pix {
		img.Pix[i] = 0xff
	}
	return img
}

func encodePNG(t *testing.T, img image.Image) []byte {
	t.Helper()
	var buf bytes.Buffer
	require.NoError(t, png.Encode(&buf, img))
	return buf.Bytes()
}

// serve starts a server for the given path → body map.
func serve(t *testing.T, files map[string][]byte) *httptest.Server {
	t.Helper()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, ok := files[r.URL.Path]
		if !ok {
			http.NotFound(w, r)
			return
		}
		_, _ = w.Write(body)
	}))
	t.Cleanup(srv.Close)
	return srv
}

func TestBuild_Metadata(t *testing.T) {
	files := build(t, testContent(`<p>Hello</p>`))

	doc := metadata(t, files)
	assert.Equal(t, "urn:uuid:5a1c0f0e-8d1b-4c55-9d62-0f5c3a7d1e21", doc.Identifier)
	assert.Equal(t, `Fish & "Chips" <review>`, doc.Title)
	assert.Equal(t, "Ann & Bob <editors>", doc.Creator)
	assert.Equal(t, "2026-03-04T05:06:07Z", doc.Date)
	assert.Equal(t, "https://example.com/post?a=1&b=2", doc.Source)
	assert.Equal(t, "und", doc.Language)

	article := files["OEBPS/article.xhtml"]
	assert.Contains(t, article, `<h1>Fish &amp; &#34;Chips&#34; &lt;review&gt;</h1>`)
	assert.Contains(t, article, `4 March 2026`)
	assert.Contains(t, article, `<p>Hello</p>`)
	assert.Empty(t, embeddedImages(files))
}

func TestBuild_IsDeterministic(t *testing.T) {
	first, err := Build(context.Background(), testContent(`<p>Hello</p>`))
	require.NoError(t, err)
	second, err := Build(context.Background(), testContent(`<p>Hello</p>`))
	require.NoError(t, err)
	assert.Equal(t, first, second)
}

func TestBuild_NoCleanedHTML(t *testing.T) {
	files := build(t, testContent(""))
	assert.Contains(t, files["OEBPS/article.xhtml"], `<h1>Fish &amp;`)
	assert.Contains(t, files["OEBPS/article.xhtml"], `<a href="https://example.com/post?a=1&amp;b=2">Original article</a>`)
}

func TestBuild_MissingMetadata(t *testing.T) {
	files := build(t, &models.Content{ID: uuid.New(), OriginalURL: "email://" + uuid.NewString(), CleanedHTML: "<p>Hi</p>"})
	doc := metadata(t, files)
	assert.Equal(t, "Untitled", doc.Title)
	assert.NotContains(t, files["OEBPS/content.opf"], "dc:creator")
	assert.NotContains(t, files["OEBPS/content.opf"], "dc:date")
	assert.NotContains(t, files["OEBPS/content.opf"], "dc:source")
	assert.NotContains(t, files["OEBPS/article.xhtml"], "Original article")
}

func TestBuild_MalformedHTML(t *testing.T) {
	// open checks that the result is well-formed XML.
	for name, html := range map[string]string{
		"unclosed and misnested": `<p>one<p>two <b>bold <i>both</b> italic</i><ul><li>a<li>b</ul><table><td>cell`,
		"stray end tags":         `</div></p>text</article>`,
		"bare specials":          `<p>AT&T < 3 > 2 &nbsp;&copy;&bogus; "q"</p>`,
		"control characters":     "<p title=\"a\x01b\">x\x00\x08\x0b&#1;&#xFFFF;y\xff</p>",
		"duplicate attributes":   `<a href="https://a.example/" href="https://b.example/">x</a>`,
		"void elements":          `a<br>b<hr>c<table><colgroup><col></colgroup><tr><td>d</td></tr></table>`,
		"script and comment":     `<script>if (a < b && c) {}</script><style>a>b{}</style><!-- a -- b --><p>kept</p>`,
		"truncated tag":          `<p>text <a href="https://example.com/`,
	} {
		t.Run(name, func(t *testing.T) {
			article := build(t, testContent(html))["OEBPS/article.xhtml"]
			assert.NotContains(t, article, "script")
			assert.NotContains(t, article, "<!--")
		})
	}
}

func TestBuild_AudioAndVideoBecomeLinks(t *testing.T) {
	files := build(t, testContent(`<audio controls src="https://example.com/a.mp3"></audio><video><source src="/v.mp4"></video><video></video>`))
	article := files["OEBPS/article.xhtml"]
	assert.Contains(t, article, `<a href="https://example.com/a.mp3">Audio</a>`)
	assert.Contains(t, article, `<a href="https://example.com/v.mp4">Video</a>`)
	assert.NotContains(t, article, "<video")
}

func TestBuild_EmbedsImages(t *testing.T) {
	picture := encodePNG(t, testImage(30, 20))
	srv := serve(t, map[string][]byte{"/a.png": picture})
	content := testContent(`<p><img src="` + srv.URL + `/a.png" alt="A &quot;b&quot;" width="30"></p><p><img src="` + srv.URL + `/a.png"></p>`)

	files := build(t, content)

	// The same URL twice is one file, embedded unchanged.
	require.Equal(t, []string{"OEBPS/images/0.png"}, embeddedImages(files))
	assert.Equal(t, string(picture), files["OEBPS/images/0.png"])
	article := files["OEBPS/article.xhtml"]
	assert.Contains(t, article, `<img alt="A &#34;b&#34;" src="images/0.png"/>`)
	assert.Contains(t, article, `<img alt="" src="images/0.png"/>`)
}

// The sanitizer drops a lazy-loading placeholder's data: URI, which leaves the
// real image only in <source srcset>, relative if readability failed.
func TestBuild_PictureWithoutImgSrc(t *testing.T) {
	srv := serve(t, map[string][]byte{"/w_800,c_limit/b.png": encodePNG(t, testImage(30, 20))})
	content := testContent(`<picture>
		<source type="image/avif" srcset="/a.avif 800w">
		<source srcset="/w_400,c_limit/b.png 400w, /w_800,c_limit/b.png 800w">
		<img src="data:image/gif;base64,R0lGODlhAQABAAAAACw=" alt="pic"></picture>`)
	content.OriginalURL = srv.URL + "/post/1"

	files := build(t, content)

	require.Len(t, embeddedImages(files), 1)
	assert.NotContains(t, files["OEBPS/article.xhtml"], "<picture")
}

func TestBestCandidate(t *testing.T) {
	for srcset, want := range map[string]string{
		"":                                   "",
		"/a.jpg":                             "/a.jpg",
		"/a.jpg 1x, /b.jpg 2x":               "/b.jpg",
		"/a.jpg 400w, /b.jpg 800w":           "/b.jpg",
		"/c.jpg 3000w,\n/b.jpg 1500w, /a 9w": "/b.jpg",
		"/w_1,h_2/a.jpg 400w, /b.jpg 300w":   "/w_1,h_2/a.jpg",
		"/a.jpg, /b.jpg 2x":                  "/b.jpg",
	} {
		assert.Equal(t, want, bestCandidate(srcset), srcset)
	}
}

func TestBuild_FailedImageKeepsAltText(t *testing.T) {
	good := encodePNG(t, testImage(30, 20))
	srv := serve(t, map[string][]byte{
		"/good.png":      good,
		"/truncated.png": good[:len(good)-20],
		"/page.html":     []byte("<html>not an image</html>"),
		"/drawing.svg":   []byte(`<svg xmlns="http://www.w3.org/2000/svg"/>`),
		"/huge.png":      append(bytes.Clone(good), make([]byte, maxDownloadSize)...),
		"/bomb.png":      hugeDimensionsPNG(good, 50_000, 50_000),
	})
	for _, src := range []string{
		srv.URL + "/missing.png", srv.URL + "/truncated.png", srv.URL + "/page.html",
		srv.URL + "/drawing.svg", srv.URL + "/huge.png", srv.URL + "/bomb.png",
		"data:image/png;base64,AAAA", "http://%zz/",
	} {
		t.Run(src, func(t *testing.T) {
			files := build(t, testContent(`<p>Text <img src="`+src+`" alt="a chart"> <img src="`+srv.URL+`/good.png"></p>`))
			assert.Contains(t, files["OEBPS/article.xhtml"], `Text [a chart] <img alt="" src="images/`)
			assert.Len(t, embeddedImages(files), 1)
		})
	}
}

// hugeDimensionsPNG rewrites the dimensions a PNG's header declares.
func hugeDimensionsPNG(data []byte, w, h uint32) []byte {
	data = bytes.Clone(data)
	const ihdr = 8 + 4 // signature, chunk length
	binary.BigEndian.PutUint32(data[ihdr+4:], w)
	binary.BigEndian.PutUint32(data[ihdr+8:], h)
	binary.BigEndian.PutUint32(data[ihdr+17:], crc32.ChecksumIEEE(data[ihdr:ihdr+17]))
	return data
}

// The production context has no loopback exemption, so a local server stands
// in for any private address, directly or behind a redirect.
func TestBuild_RefusesPrivateAddresses(t *testing.T) {
	var private atomic.Int32
	internal := httptest.NewServer(http.HandlerFunc(func(http.ResponseWriter, *http.Request) { private.Add(1) }))
	defer internal.Close()

	for _, src := range []string{internal.URL + "/a.png", "http://169.254.169.254/a.png", "http://10.0.0.1/a.png", "http://[::1]/a.png"} {
		data, err := Build(context.Background(), testContent(`<p><img src="`+src+`" alt="secret"></p>`))
		require.NoError(t, err)
		files := open(t, data)
		assert.Contains(t, files["OEBPS/article.xhtml"], "[secret]")
		assert.Empty(t, embeddedImages(files))
	}
	assert.Zero(t, private.Load(), "a private address was contacted")

	redirect := httptest.NewServer(http.RedirectHandler("http://169.254.169.254/a.png", http.StatusFound))
	defer redirect.Close()
	_, _, err := fetchImage(fetchtest.AllowLoopback(context.Background()), redirect.URL)
	require.ErrorContains(t, err, "blocked address")
}

func TestBuild_DropsTrackingPixels(t *testing.T) {
	var requests atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		requests.Add(1)
		_ = png.Encode(w, testImage(1, 1))
	}))
	defer srv.Close()

	files := build(t, testContent(`<p>a<img src="`+srv.URL+`/declared" width="1" height="1" alt="x">b<img src="`+srv.URL+`/undeclared" alt="x">c</p>`))

	assert.Contains(t, files["OEBPS/article.xhtml"], "<p>abc</p>")
	assert.EqualValues(t, 1, requests.Load(), "a declared tracking pixel shouldn't be requested")
}

func TestBuild_LimitsNumberOfImages(t *testing.T) {
	picture := encodePNG(t, testImage(2, 2))
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { _, _ = w.Write(picture) }))
	defer srv.Close()
	var html strings.Builder
	for i := range maxImages + 5 {
		fmt.Fprintf(&html, `<img src="%s/%d" alt="n%d">`, srv.URL, i, i)
	}

	files := build(t, testContent(html.String()))

	assert.Len(t, embeddedImages(files), maxImages)
	assert.Contains(t, files["OEBPS/article.xhtml"], fmt.Sprintf("[n%d]", maxImages))
}

func TestBuild_LimitsTotalSize(t *testing.T) {
	// Random pixels don't compress: a little under maxOriginalSize each.
	noise := image.NewNRGBA(image.Rect(0, 0, 500, 500))
	_, _ = rand.New(rand.NewSource(1)).Read(noise.Pix)
	picture := encodePNG(t, noise)
	require.Less(t, len(picture), maxOriginalSize)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { _, _ = w.Write(picture) }))
	defer srv.Close()
	var html strings.Builder
	for i := range 30 {
		fmt.Fprintf(&html, `<img src="%s/%d">`, srv.URL, i)
	}

	files := build(t, testContent(html.String()))

	assert.Len(t, embeddedImages(files), maxTotalSize/len(picture))
}

func TestBuild_StopsWhenCallerCancels(t *testing.T) {
	ctx, cancel := context.WithCancel(fetchtest.AllowLoopback(context.Background()))
	srv := httptest.NewServer(http.HandlerFunc(func(_ http.ResponseWriter, r *http.Request) {
		cancel()
		<-r.Context().Done()
	}))
	defer srv.Close()

	_, err := Build(ctx, testContent(`<img src="`+srv.URL+`/a.png">`))
	require.ErrorIs(t, err, context.Canceled)
}

func TestConvertImage(t *testing.T) {
	encodeJPEG := func(img image.Image) []byte {
		var buf bytes.Buffer
		require.NoError(t, jpeg.Encode(&buf, img, nil))
		return buf.Bytes()
	}

	t.Run("wide image is shrunk", func(t *testing.T) {
		data, mediaType, err := convertImage(encodeJPEG(testImage(4000, 3000)))
		require.NoError(t, err)
		assert.Equal(t, "image/jpeg", mediaType)
		config, format, err := image.DecodeConfig(bytes.NewReader(data))
		require.NoError(t, err)
		assert.Equal(t, "jpeg", format)
		assert.Equal(t, []int{1404, 1053}, []int{config.Width, config.Height})
	})

	t.Run("fine detail is averaged, not skipped", func(t *testing.T) {
		lines := testImage(8*maxWidth, 16)
		for y := range 16 {
			for x := 0; x < 8*maxWidth; x += 2 {
				lines.Set(x, y, color.Black)
			}
		}
		r, _, _, _ := toScreen(lines).At(700, 1).RGBA()
		assert.InDelta(t, 0x7fff, r, 0x200)
	})

	t.Run("gif becomes jpeg", func(t *testing.T) {
		var buf bytes.Buffer
		require.NoError(t, gif.Encode(&buf, testImage(20, 20), nil))
		_, mediaType, err := convertImage(buf.Bytes())
		require.NoError(t, err)
		assert.Equal(t, "image/jpeg", mediaType)
	})

	t.Run("webp becomes jpeg", func(t *testing.T) {
		webp, err := base64.StdEncoding.DecodeString("UklGRh4AAABXRUJQVlA4TBEAAAAvD8ADAAdQjyLXo/+BiOh/AAA=") // 16x16
		require.NoError(t, err)
		_, mediaType, err := convertImage(webp)
		require.NoError(t, err)
		assert.Equal(t, "image/jpeg", mediaType)
	})

	t.Run("transparency becomes white", func(t *testing.T) {
		data, _, err := convertImage(encodePNG(t, image.NewNRGBA(image.Rect(0, 0, 2000, 100))))
		require.NoError(t, err)
		img, err := jpeg.Decode(bytes.NewReader(data))
		require.NoError(t, err)
		r, g, b, _ := img.At(50, 50).RGBA()
		assert.Equal(t, []uint32{0xffff, 0xffff, 0xffff}, []uint32{r, g, b})
	})
}
