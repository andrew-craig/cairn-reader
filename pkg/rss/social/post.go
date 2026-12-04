package social

import (
	"html"
	"regexp"
	"strings"
	"unicode"

	"github.com/andrew-craig/cairn-reader/pkg/rss/parse"
	xhtml "golang.org/x/net/html"
)

// maxTitleRunes bounds a title made from a post's text.
const maxTitleRunes = 80

var htmlTag = regexp.MustCompile(`<[A-Za-z/!]`)

// PostHTML is the article body for a social post: the post itself (plain-text
// posts are escaped, keeping their line breaks) followed by its attached
// images. Social feeds carry the whole post, and the post's own page is a
// JavaScript app, so this is the content delivered.
func PostHTML(body string, images []parse.Image) string {
	var b strings.Builder
	if htmlTag.MatchString(body) {
		b.WriteString(body)
	} else if text := strings.TrimSpace(body); text != "" {
		b.WriteString("<p>")
		b.WriteString(strings.ReplaceAll(html.EscapeString(text), "\n", "<br>"))
		b.WriteString("</p>")
	}

	for _, img := range images {
		if strings.Contains(body, img.URL) {
			continue
		}
		b.WriteString(`<p><img src="`)
		b.WriteString(html.EscapeString(img.URL))
		b.WriteString(`" alt="`)
		b.WriteString(html.EscapeString(img.Alt))
		b.WriteString(`"></p>`)
	}
	return b.String()
}

// PostTitle makes a title for a social post, which has none of its own: the
// start of its text, cut at a word boundary. A post without text (e.g. a lone
// image) is titled "Post by <handle>".
func PostTitle(body, handle string) string {
	text := []rune(postText(body))
	if len(text) == 0 {
		if handle == "" {
			return "Post"
		}
		return "Post by " + handle
	}
	if len(text) <= maxTitleRunes {
		return string(text)
	}

	cut := maxTitleRunes
	for i := maxTitleRunes; i > maxTitleRunes/2; i-- {
		if unicode.IsSpace(text[i]) {
			cut = i
			break
		}
	}
	return strings.TrimRightFunc(string(text[:cut]), unicode.IsSpace) + "…"
}

// postText is the post's visible text with whitespace collapsed. Block
// elements and line breaks separate words.
func postText(body string) string {
	if !htmlTag.MatchString(body) {
		return strings.Join(strings.Fields(body), " ")
	}

	var b strings.Builder
	z := xhtml.NewTokenizer(strings.NewReader(body))
	for {
		switch z.Next() {
		case xhtml.ErrorToken:
			return strings.Join(strings.Fields(b.String()), " ")
		case xhtml.TextToken:
			b.Write(z.Text())
		case xhtml.StartTagToken, xhtml.EndTagToken, xhtml.SelfClosingTagToken:
			switch name, _ := z.TagName(); string(name) {
			case "p", "br", "div", "li", "blockquote":
				b.WriteByte(' ')
			}
		}
	}
}
