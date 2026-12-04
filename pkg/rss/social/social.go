// Package social recognises social accounts (ActivityPub servers such as
// Mastodon, and Bluesky) and the RSS/Atom feeds they publish. It turns handles
// and profile URLs into candidate feeds and classifies a feed URL as belonging
// to a social account.
package social

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"slices"
	"strings"

	"github.com/andrew-craig/cairn-reader/pkg/rss/fetch"
)

// PlatformBluesky is the platform name for Bluesky accounts. ActivityPub
// accounts use their server software's NodeInfo name (e.g. "mastodon").
const PlatformBluesky = "bluesky"

const blueskyHost = "bsky.app"

// maxJSONBody bounds WebFinger and NodeInfo responses.
const maxJSONBody = 1 << 20 // 1MB

// Identity names the social account a feed belongs to.
type Identity struct {
	Platform string `json:"platform"`
	// Handle is "@user@host" for ActivityPub and "@handle" for Bluesky. It is
	// empty for a Bluesky feed addressed by DID.
	Handle string `json:"handle"`
}

var (
	// @user@host or user@host.
	fediverseHandle = regexp.MustCompile(`^@?([A-Za-z0-9_.-]+)@([A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+)$`)
	// @name.bsky.social or a custom-domain handle such as @alice.com.
	blueskyHandle = regexp.MustCompile(`^@([A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+)$`)

	// Per-account feed paths: Mastodon and Misskey (/@user.rss), GoToSocial
	// (/@user/feed.rss), Pixelfed (/users/user.atom), Pleroma/Akkoma
	// (/users/user/feed.atom).
	fediverseFeedPath    = regexp.MustCompile(`^/(?:@|users/)([A-Za-z0-9_.-]+?)(?:\.(?:rss|atom)|/feed\.(?:rss|atom))$`)
	fediverseProfilePath = regexp.MustCompile(`^/(?:@|users/)[A-Za-z0-9_.-]+/?$`)
	blueskyFeedPath      = regexp.MustCompile(`^/profile/([^/]+)/rss$`)
	blueskyProfilePath   = regexp.MustCompile(`^/profile/([^/]+)/?$`)
)

// FediverseHandle parses "@user@host" (or "user@host").
func FediverseHandle(s string) (user, host string, ok bool) {
	m := fediverseHandle.FindStringSubmatch(strings.TrimSpace(s))
	if m == nil {
		return "", "", false
	}
	return m[1], strings.ToLower(m[2]), true
}

// BlueskyHandle parses "@name.bsky.social" and returns the handle without "@".
func BlueskyHandle(s string) (string, bool) {
	m := blueskyHandle.FindStringSubmatch(strings.TrimSpace(s))
	if m == nil {
		return "", false
	}
	return strings.ToLower(m[1]), true
}

// IsHandle reports whether s is a social handle rather than a URL.
func IsHandle(s string) bool {
	_, _, fedi := FediverseHandle(s)
	_, bsky := BlueskyHandle(s)
	return fedi || bsky
}

// BlueskyFeedURL is the RSS feed of a Bluesky account.
func BlueskyFeedURL(handle string) string {
	return "https://" + blueskyHost + "/profile/" + url.PathEscape(handle) + "/rss"
}

// BlueskyProfile returns the handle (or DID) of a bsky.app profile URL.
func BlueskyProfile(u *url.URL) (string, bool) {
	if strings.ToLower(u.Hostname()) != blueskyHost {
		return "", false
	}
	m := blueskyProfilePath.FindStringSubmatch(u.Path)
	if m == nil {
		return "", false
	}
	return m[1], true
}

// IsFediverseProfile reports whether u has the shape of an ActivityPub profile
// page (https://host/@user or https://host/users/user). The host is not checked.
func IsFediverseProfile(u *url.URL) bool {
	return (u.Scheme == "https" || u.Scheme == "http") && fediverseProfilePath.MatchString(u.Path)
}

// WebFingerProfile looks up "acct:user@host" and returns the account's profile
// page URL, falling back to its ActivityPub actor URL.
func WebFingerProfile(ctx context.Context, client *http.Client, user, host string) (string, error) {
	q := url.Values{"resource": {"acct:" + user + "@" + host}}
	var doc struct {
		Links []struct {
			Rel  string `json:"rel"`
			Type string `json:"type"`
			Href string `json:"href"`
		} `json:"links"`
	}
	if err := getJSON(ctx, client, "https://"+host+"/.well-known/webfinger?"+q.Encode(), &doc); err != nil {
		return "", fmt.Errorf("webfinger %s@%s: %w", user, host, err)
	}

	var actor string
	for _, l := range doc.Links {
		switch {
		case l.Rel == "http://webfinger.net/rel/profile-page" && l.Href != "":
			return l.Href, nil
		case l.Rel == "self" && l.Href != "" && actor == "":
			actor = l.Href
		}
	}
	if actor == "" {
		return "", fmt.Errorf("webfinger %s@%s: no profile link", user, host)
	}
	return actor, nil
}

// Classify reports which social account feedURL belongs to, or nil when it is
// not a social feed. Bluesky feeds are recognised by URL; an ActivityPub feed
// must have a per-account feed path on a server whose NodeInfo lists the
// activitypub protocol. Network failures classify as nil.
func Classify(ctx context.Context, client *http.Client, feedURL string) *Identity {
	u, err := url.Parse(feedURL)
	if err != nil || u.Host == "" {
		return nil
	}
	host := strings.ToLower(u.Hostname())

	if host == blueskyHost {
		m := blueskyFeedPath.FindStringSubmatch(u.Path)
		if m == nil {
			return nil
		}
		id := &Identity{Platform: PlatformBluesky}
		if !strings.HasPrefix(m[1], "did:") {
			id.Handle = "@" + strings.ToLower(m[1])
		}
		return id
	}

	m := fediverseFeedPath.FindStringSubmatch(u.Path)
	if m == nil {
		return nil
	}
	software := activityPubSoftware(ctx, client, u.Scheme+"://"+u.Host)
	if software == "" {
		return nil
	}
	return &Identity{Platform: software, Handle: "@" + m[1] + "@" + host}
}

// activityPubSoftware returns the lowercased NodeInfo software name of the
// server at base, or "" when it doesn't speak ActivityPub or can't be read.
func activityPubSoftware(ctx context.Context, client *http.Client, base string) string {
	var index struct {
		Links []struct {
			Rel  string `json:"rel"`
			Href string `json:"href"`
		} `json:"links"`
	}
	if err := getJSON(ctx, client, base+"/.well-known/nodeinfo", &index); err != nil {
		return ""
	}
	for _, l := range index.Links {
		// Schema 2.x lists protocols as an array of strings.
		if !strings.HasPrefix(l.Rel, "http://nodeinfo.diaspora.software/ns/schema/2.") {
			continue
		}
		var info struct {
			Software struct {
				Name string `json:"name"`
			} `json:"software"`
			Protocols []string `json:"protocols"`
		}
		if err := getJSON(ctx, client, l.Href, &info); err != nil {
			return ""
		}
		if !slices.Contains(info.Protocols, "activitypub") {
			return ""
		}
		return strings.ToLower(strings.TrimSpace(info.Software.Name))
	}
	return ""
}

func getJSON(ctx context.Context, client *http.Client, rawURL string, v any) error {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, rawURL, nil)
	if err != nil {
		return err
	}
	req.Header.Set("Accept", "application/json")
	req.Header.Set("User-Agent", fetch.UserAgent)

	resp, err := client.Do(req)
	if err != nil {
		return err
	}
	defer func() { _ = resp.Body.Close() }()

	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("unexpected status %d", resp.StatusCode)
	}
	return json.NewDecoder(io.LimitReader(resp.Body, maxJSONBody)).Decode(v)
}
