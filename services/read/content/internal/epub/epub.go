// Package epub renders a stored article as a single-chapter EPUB 3 file with
// its images embedded, for reading offline on e-readers.
package epub

import (
	"archive/zip"
	"bytes"
	"context"
	"fmt"
	"net/url"
	"strings"
	"text/template"
	"time"

	"github.com/andrew-craig/cairn-reader/services/read/content/internal/models"
)

const containerXML = `<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>
`

// The html template function escapes all five XML special characters.
var templates = template.Must(template.New("").Parse(`
{{- define "content.opf"}}<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="id">urn:uuid:{{.ID}}</dc:identifier>
    <dc:title>{{html .Title}}</dc:title>
    <dc:language>und</dc:language>
{{- if .Author}}
    <dc:creator>{{html .Author}}</dc:creator>
{{- end}}
{{- if .PublishedAt}}
    <dc:date>{{.PublishedAt.UTC.Format "2006-01-02T15:04:05Z"}}</dc:date>
{{- end}}
{{- if .SourceURL}}
    <dc:source>{{html .SourceURL}}</dc:source>
{{- end}}
    <meta property="dcterms:modified">{{.UpdatedAt.UTC.Format "2006-01-02T15:04:05Z"}}</meta>
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="article" href="article.xhtml" media-type="application/xhtml+xml"/>
{{- range $i, $image := .Images}}
    <item id="image{{$i}}" href="{{$image.Name}}" media-type="{{$image.MediaType}}"/>
{{- end}}
  </manifest>
  <spine>
    <itemref idref="article"/>
  </spine>
</package>
{{end}}

{{- define "nav.xhtml"}}<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
<head><title>{{html .Title}}</title></head>
<body>
<nav epub:type="toc"><ol><li><a href="article.xhtml">{{html .Title}}</a></li></ol></nav>
</body>
</html>
{{end}}

{{- define "article.xhtml"}}<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml">
<head><title>{{html .Title}}</title></head>
<body>
<h1>{{html .Title}}</h1>
{{- if .Byline}}
<p>{{html .Byline}}</p>
{{- end}}
{{- if .SourceURL}}
<p><a href="{{html .SourceURL}}">Original article</a></p>
{{- end}}
<hr/>
{{.Body}}
</body>
</html>
{{end}}`))

// book is the data the templates render.
type book struct {
	ID          string
	Title       string
	Author      string
	Byline      string
	SourceURL   string // empty when the article has no web page (emails)
	PublishedAt *time.Time
	UpdatedAt   time.Time
	Body        string // XHTML
	Images      []*bookImage
}

// Build renders content as an EPUB. Images that can't be fetched or decoded
// are left out; the only errors are a cancelled ctx or a failure to write the
// archive.
func Build(ctx context.Context, content *models.Content) ([]byte, error) {
	body, images, err := renderBody(ctx, content.CleanedHTML, content.OriginalURL)
	if err != nil {
		return nil, err
	}

	b := book{
		ID:          content.ID.String(),
		Title:       strings.TrimSpace(content.Title),
		SourceURL:   webURL(content.OriginalURL),
		PublishedAt: content.PublishedAt,
		UpdatedAt:   content.UpdatedAt,
		Body:        body,
		Images:      images,
	}
	if b.Title == "" {
		b.Title = "Untitled"
	}
	var byline []string
	if content.Author != nil {
		b.Author = strings.TrimSpace(*content.Author)
	}
	if b.Author != "" {
		byline = append(byline, b.Author)
	}
	if b.PublishedAt != nil {
		byline = append(byline, b.PublishedAt.UTC().Format("2 January 2006"))
	}
	b.Byline = strings.Join(byline, " · ")

	return pack(&b)
}

// pack writes the EPUB container. The mimetype entry has to come first and be
// stored uncompressed.
func pack(b *book) ([]byte, error) {
	var buf bytes.Buffer
	zw := zip.NewWriter(&buf)
	add := func(name string, method uint16, data []byte) error {
		w, err := zw.CreateHeader(&zip.FileHeader{Name: name, Method: method})
		if err != nil {
			return err
		}
		_, err = w.Write(data)
		return err
	}

	if err := add("mimetype", zip.Store, []byte("application/epub+zip")); err != nil {
		return nil, fmt.Errorf("epub: write mimetype: %w", err)
	}
	if err := add("META-INF/container.xml", zip.Deflate, []byte(containerXML)); err != nil {
		return nil, fmt.Errorf("epub: write container.xml: %w", err)
	}
	for _, name := range []string{"content.opf", "nav.xhtml", "article.xhtml"} {
		var doc strings.Builder
		if err := templates.ExecuteTemplate(&doc, name, b); err != nil {
			return nil, fmt.Errorf("epub: render %s: %w", name, err)
		}
		if err := add("OEBPS/"+name, zip.Deflate, []byte(strings.Map(xmlRune, doc.String()))); err != nil {
			return nil, fmt.Errorf("epub: write %s: %w", name, err)
		}
	}
	for _, image := range b.Images {
		if err := add("OEBPS/"+image.Name, zip.Store, image.data); err != nil {
			return nil, fmt.Errorf("epub: write %s: %w", image.Name, err)
		}
	}
	if err := zw.Close(); err != nil {
		return nil, fmt.Errorf("epub: close archive: %w", err)
	}
	return buf.Bytes(), nil
}

// xmlRune drops characters XML 1.0 can't represent, even escaped.
func xmlRune(r rune) rune {
	if (r < 0x20 && r != '\t' && r != '\n' && r != '\r') || r == 0xFFFE || r == 0xFFFF {
		return -1
	}
	return r
}

// webURL returns raw re-encoded as a valid http(s) URL, or "" when it isn't one.
func webURL(raw string) string {
	u, err := url.Parse(strings.TrimSpace(raw))
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" {
		return ""
	}
	return u.String()
}
