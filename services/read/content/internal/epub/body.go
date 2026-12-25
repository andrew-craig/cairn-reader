package epub

import (
	"context"
	"fmt"
	"net/url"
	"regexp"
	"slices"
	"strconv"
	"strings"

	"github.com/andrew-craig/cairn-reader/pkg/rss/sanitize"
	"golang.org/x/net/html"
	"golang.org/x/net/html/atom"
)

// keptAttrs are the attributes that mean something in the EPUB. The rest of
// what the sanitizer lets through is dropped: class and id have nothing
// pointing at them (the sanitizer removes in-page links), and the reader sizes
// images to its own screen.
var keptAttrs = []string{"href", "title", "colspan", "rowspan", "scope"}

// srcsetDescriptor matches the width or density after a srcset URL.
var srcsetDescriptor = regexp.MustCompile(`^([0-9.]+)[wx],?$`)

// renderBody turns cleaned_html into the XHTML inside <body> and fetches the
// images it refers to. baseURL resolves relative image URLs.
func renderBody(ctx context.Context, cleanedHTML, baseURL string) (string, []*bookImage, error) {
	base, err := url.Parse(baseURL)
	if err != nil {
		base = &url.URL{}
	}

	// Sanitizing again costs little and means the output is only ever made of
	// elements in the current policy, whenever the article was stored. Notably
	// that rules out script and style, whose content HTML doesn't escape.
	root := &html.Node{Type: html.ElementNode, Data: "body", DataAtom: atom.Body}
	nodes, err := html.ParseFragment(strings.NewReader(sanitize.Sanitize(cleanedHTML)), root)
	if err != nil {
		return "", nil, fmt.Errorf("epub: parse cleaned_html: %w", err)
	}
	for _, n := range nodes {
		root.AppendChild(n)
	}

	c := &cleaner{base: base, byURL: map[string]*bookImage{}}
	c.clean(root)

	if err := fetchImages(ctx, c.images); err != nil {
		return "", nil, err
	}
	var embedded []*bookImage
	for _, image := range c.images {
		if image.data != nil {
			embedded = append(embedded, image)
		}
		for _, n := range image.nodes {
			image.place(n)
		}
	}

	var out strings.Builder
	for n := root.FirstChild; n != nil; n = n.NextSibling {
		if err := html.Render(&out, n); err != nil {
			return "", nil, fmt.Errorf("epub: render body: %w", err)
		}
	}
	return out.String(), embedded, nil
}

// cleaner rewrites a parsed article in place into what an EPUB can hold, and
// collects its images.
type cleaner struct {
	base   *url.URL
	images []*bookImage // in document order, one per URL
	byURL  map[string]*bookImage
}

func (c *cleaner) clean(parent *html.Node) {
	for n := parent.FirstChild; n != nil; {
		next := n.NextSibling
		switch {
		case n.Type == html.CommentNode:
			parent.RemoveChild(n)
		case n.Type != html.ElementNode:
		case n.DataAtom == atom.Img:
			c.image(n, attr(n, "src"))
		case n.DataAtom == atom.Picture:
			c.picture(n)
		case n.DataAtom == atom.Audio, n.DataAtom == atom.Video:
			c.media(n)
		default:
			cleanAttrs(n)
			c.clean(n)
		}
		n = next
	}
}

// cleanAttrs keeps the first of each useful attribute: HTML tolerates
// duplicates, XML doesn't.
func cleanAttrs(n *html.Node) {
	var kept []html.Attribute
	for _, a := range n.Attr {
		if !slices.Contains(keptAttrs, a.Key) || slices.ContainsFunc(kept, func(k html.Attribute) bool { return k.Key == a.Key }) {
			continue
		}
		if a.Key == "href" {
			u, err := url.Parse(a.Val)
			if err != nil {
				continue
			}
			a.Val = u.String()
		}
		kept = append(kept, a)
	}
	n.Attr = kept
}

// image registers an <img> for fetching. One without a usable src fails to
// fetch like any other, which leaves its alt text.
func (c *cleaner) image(n *html.Node, src string) {
	if tiny(attr(n, "width")) || tiny(attr(n, "height")) {
		n.Parent.RemoveChild(n) // tracking pixel: don't even request it
		return
	}
	n.Attr = []html.Attribute{{Key: "alt", Val: attr(n, "alt")}}

	var target string
	if ref, err := url.Parse(strings.TrimSpace(src)); err == nil && src != "" {
		target = c.base.ResolveReference(ref).String()
	}
	image := c.byURL[target]
	if image == nil {
		image = &bookImage{url: target}
		c.byURL[target] = image
		c.images = append(c.images, image)
	}
	image.nodes = append(image.nodes, n)
}

// picture replaces a <picture> with its <img>. Lazy-loading pages leave that
// <img> without a src, because the placeholder was a data: URI the sanitizer
// removed; the real image is then only in a <source>.
func (c *cleaner) picture(n *html.Node) {
	var img *html.Node
	var fallback string
	for d := range n.Descendants() {
		switch d.DataAtom {
		case atom.Img:
			img = d
		case atom.Source:
			if fallback == "" && decodable(attr(d, "type")) {
				fallback = bestCandidate(attr(d, "srcset"))
			}
		}
	}
	if img == nil {
		n.Parent.RemoveChild(n)
		return
	}
	img.Parent.RemoveChild(img)
	n.Parent.InsertBefore(img, n)
	n.Parent.RemoveChild(n)

	src := attr(img, "src")
	if src == "" {
		src = fallback
	}
	c.image(img, src)
}

// media replaces <audio> and <video> with a link, as e-readers can't play them.
func (c *cleaner) media(n *html.Node) {
	src := attr(n, "src")
	for d := range n.Descendants() {
		if src == "" && d.DataAtom == atom.Source {
			src = attr(d, "src")
		}
	}
	if ref, err := url.Parse(src); err == nil {
		src = webURL(c.base.ResolveReference(ref).String())
	}
	if src != "" {
		label := "Audio"
		if n.DataAtom == atom.Video {
			label = "Video"
		}
		link := &html.Node{Type: html.ElementNode, Data: "a", DataAtom: atom.A, Attr: []html.Attribute{{Key: "href", Val: src}}}
		link.AppendChild(&html.Node{Type: html.TextNode, Data: label})
		n.Parent.InsertBefore(link, n)
	}
	n.Parent.RemoveChild(n)
}

// decodable reports whether a <source type> is a format we can decode.
func decodable(mediaType string) bool {
	switch strings.ToLower(strings.TrimSpace(mediaType)) {
	case "", "image/jpeg", "image/png", "image/gif", "image/webp":
		return true
	}
	return false
}

// bestCandidate picks the smallest srcset URL that fills the screen, or the
// largest there is.
func bestCandidate(srcset string) string {
	var best string
	var bestSize float64
	fields := strings.Fields(srcset)
	for i := 0; i < len(fields); i++ {
		candidate, size := strings.Trim(fields[i], ","), 0.0
		if !strings.HasSuffix(fields[i], ",") && i+1 < len(fields) {
			if m := srcsetDescriptor.FindStringSubmatch(fields[i+1]); m != nil {
				size, _ = strconv.ParseFloat(m[1], 64)
				i++
			}
		}
		if best == "" || (bestSize < maxWidth && size > bestSize) || (size >= maxWidth && size < bestSize) {
			best, bestSize = candidate, size
		}
	}
	return best
}

// tiny reports whether a width or height attribute is that of a tracking pixel.
func tiny(size string) bool {
	return size == "0" || size == "1"
}

func attr(n *html.Node, key string) string {
	for _, a := range n.Attr {
		if a.Key == key {
			return a.Val
		}
	}
	return ""
}
