package social_test

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"

	"github.com/andrew-craig/cairn-reader/pkg/rss/parse"
	"github.com/andrew-craig/cairn-reader/pkg/rss/social"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestFediverseHandle(t *testing.T) {
	tests := []struct {
		in         string
		user, host string
		ok         bool
	}{
		{"@alice@Mastodon.Social", "alice", "mastodon.social", true},
		{"alice@mastodon.social", "alice", "mastodon.social", true},
		{"  @a.b_c@sub.example.org ", "a.b_c", "sub.example.org", true},
		{"@alice.bsky.social", "", "", false},
		{"https://mastodon.social/@alice", "", "", false},
		{"@alice@localhost", "", "", false},
		{"@alice@host/path", "", "", false},
	}
	for _, tt := range tests {
		t.Run(tt.in, func(t *testing.T) {
			user, host, ok := social.FediverseHandle(tt.in)
			assert.Equal(t, tt.ok, ok)
			assert.Equal(t, tt.user, user)
			assert.Equal(t, tt.host, host)
		})
	}
}

func TestBlueskyHandle(t *testing.T) {
	tests := []struct {
		in, handle string
		ok         bool
	}{
		{"@Alice.bsky.social", "alice.bsky.social", true},
		{"@alice.com", "alice.com", true},
		{"alice.bsky.social", "", false},
		{"@alice@mastodon.social", "", false},
		{"@alice", "", false},
	}
	for _, tt := range tests {
		t.Run(tt.in, func(t *testing.T) {
			handle, ok := social.BlueskyHandle(tt.in)
			assert.Equal(t, tt.ok, ok)
			assert.Equal(t, tt.handle, handle)
		})
	}
}

func TestIsHandle(t *testing.T) {
	assert.True(t, social.IsHandle("@alice@mastodon.social"))
	assert.True(t, social.IsHandle("@alice.bsky.social"))
	assert.False(t, social.IsHandle("https://example.com/feed"))
	assert.False(t, social.IsHandle("example.com"))
}

func TestBlueskyProfileAndFeedURL(t *testing.T) {
	u, _ := url.Parse("https://bsky.app/profile/alice.bsky.social")
	handle, ok := social.BlueskyProfile(u)
	assert.True(t, ok)
	assert.Equal(t, "alice.bsky.social", handle)
	assert.Equal(t, "https://bsky.app/profile/alice.bsky.social/rss", social.BlueskyFeedURL(handle))

	u, _ = url.Parse("https://bsky.app/profile/alice.bsky.social/post/123")
	_, ok = social.BlueskyProfile(u)
	assert.False(t, ok)
}

func TestIsFediverseProfile(t *testing.T) {
	for in, want := range map[string]bool{
		"https://mastodon.social/@alice":       true,
		"https://pleroma.example/users/alice/": true,
		"https://mastodon.social/@alice/12345": false,
		"https://example.com/blog":             false,
		"ftp://mastodon.social/@alice":         false,
	} {
		u, _ := url.Parse(in)
		assert.Equal(t, want, social.IsFediverseProfile(u), in)
	}
}

// fediServer fakes an ActivityPub server's WebFinger and NodeInfo endpoints.
func fediServer(t *testing.T, software string, protocols string, webfinger string) *httptest.Server {
	t.Helper()
	var srv *httptest.Server
	srv = httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/.well-known/nodeinfo":
			fmt.Fprintf(w, `{"links":[{"rel":"http://nodeinfo.diaspora.software/ns/schema/2.0","href":"%s/nodeinfo/2.0"}]}`, srv.URL)
		case "/nodeinfo/2.0":
			fmt.Fprintf(w, `{"software":{"name":%q},"protocols":%s}`, software, protocols)
		case "/.well-known/webfinger":
			if r.URL.Query().Get("resource") != "acct:alice@"+r.Host {
				http.NotFound(w, r)
				return
			}
			fmt.Fprint(w, strings.ReplaceAll(webfinger, "BASE", srv.URL))
		default:
			http.NotFound(w, r)
		}
	}))
	t.Cleanup(srv.Close)
	return srv
}

func TestWebFingerProfile(t *testing.T) {
	ctx := context.Background()

	t.Run("prefers the profile page", func(t *testing.T) {
		srv := fediServer(t, "Mastodon", `["activitypub"]`, `{"links":[
			{"rel":"self","type":"application/activity+json","href":"BASE/users/alice"},
			{"rel":"http://webfinger.net/rel/profile-page","type":"text/html","href":"BASE/@alice"}]}`)
		profile, err := social.WebFingerProfile(ctx, srv.Client(), "alice", srv.Listener.Addr().String())
		require.NoError(t, err)
		assert.Equal(t, srv.URL+"/@alice", profile)
	})

	t.Run("falls back to the actor", func(t *testing.T) {
		srv := fediServer(t, "pleroma", `["activitypub"]`, `{"links":[{"rel":"self","href":"BASE/users/alice"}]}`)
		profile, err := social.WebFingerProfile(ctx, srv.Client(), "alice", srv.Listener.Addr().String())
		require.NoError(t, err)
		assert.Equal(t, srv.URL+"/users/alice", profile)
	})

	t.Run("unknown account", func(t *testing.T) {
		srv := fediServer(t, "mastodon", `["activitypub"]`, `{"links":[]}`)
		_, err := social.WebFingerProfile(ctx, srv.Client(), "bob", srv.Listener.Addr().String())
		assert.Error(t, err)
	})

	t.Run("no links", func(t *testing.T) {
		srv := fediServer(t, "mastodon", `["activitypub"]`, `{"links":[]}`)
		_, err := social.WebFingerProfile(ctx, srv.Client(), "alice", srv.Listener.Addr().String())
		assert.Error(t, err)
	})
}

func TestClassify(t *testing.T) {
	ctx := context.Background()
	masto := fediServer(t, "Mastodon", `["activitypub"]`, `{}`)
	notAP := fediServer(t, "writefreely", `["diaspora"]`, `{}`)
	hostname := strings.Split(masto.Listener.Addr().String(), ":")[0]

	tests := []struct {
		name   string
		client *http.Client
		feed   string
		want   *social.Identity
	}{
		{"mastodon feed", masto.Client(), masto.URL + "/@alice.rss", &social.Identity{Platform: "mastodon", Handle: "@alice@" + hostname}},
		{"gotosocial feed path", masto.Client(), masto.URL + "/@alice/feed.rss", &social.Identity{Platform: "mastodon", Handle: "@alice@" + hostname}},
		{"pleroma feed path", masto.Client(), masto.URL + "/users/alice/feed.atom", &social.Identity{Platform: "mastodon", Handle: "@alice@" + hostname}},
		{"blog feed on an ActivityPub host", masto.Client(), masto.URL + "/feed.xml", nil},
		{"server without activitypub", notAP.Client(), notAP.URL + "/@alice.rss", nil},
		{"no nodeinfo", http.DefaultClient, "https://127.0.0.1:1/@alice.rss", nil},
		{"bluesky handle", nil, "https://bsky.app/profile/Alice.bsky.social/rss", &social.Identity{Platform: "bluesky", Handle: "@alice.bsky.social"}},
		{"bluesky DID", nil, "https://bsky.app/profile/did:plc:abc123/rss", &social.Identity{Platform: "bluesky"}},
		{"bluesky non-feed", nil, "https://bsky.app/profile/alice.bsky.social", nil},
		{"not a URL", nil, "::", nil},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			assert.Equal(t, tt.want, social.Classify(ctx, tt.client, tt.feed))
		})
	}
}

func TestPostHTML(t *testing.T) {
	images := []parse.Image{
		{URL: "https://files.example/a.jpg", Alt: `A "cat"`},
		{URL: "https://files.example/inline.jpg"},
	}
	body := `<p>Hello</p><img src="https://files.example/inline.jpg">`
	assert.Equal(t,
		body+`<p><img src="https://files.example/a.jpg" alt="A &#34;cat&#34;"></p>`,
		social.PostHTML(body, images),
		"images already in the body are not repeated")

	assert.Equal(t, "<p>Line one<br>a &lt; b &amp; c</p>", social.PostHTML("Line one\na < b & c", nil),
		"plain-text posts are escaped and keep line breaks")

	assert.Equal(t, `<p><img src="https://files.example/a.jpg" alt=""></p>`,
		social.PostHTML("", []parse.Image{{URL: "https://files.example/a.jpg"}}))
}

func TestPostTitle(t *testing.T) {
	assert.Equal(t, "Hello world. Second paragraph",
		social.PostTitle(`<p>Hello <a href="#">world</a>.</p><p>Second<br>paragraph</p>`, "@a@b.c"))

	long := strings.Repeat("word ", 30)
	title := social.PostTitle(long, "@a@b.c")
	assert.True(t, strings.HasSuffix(title, "…"))
	assert.LessOrEqual(t, len([]rune(title)), 81)
	assert.NotContains(t, title, " …", "cut at a word boundary without trailing space")

	assert.Equal(t, "Post by @alice@mastodon.social", social.PostTitle(`<p> </p>`, "@alice@mastodon.social"))
	assert.Equal(t, "Post", social.PostTitle("", ""))
	assert.Equal(t, "plain text post", social.PostTitle("plain\ntext   post", ""))
}
