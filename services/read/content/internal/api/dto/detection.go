package dto

import (
	"github.com/andrew-craig/cairn-reader/pkg/rss/social"
	validation "github.com/go-ozzo/ozzo-validation/v4"
	"github.com/go-ozzo/ozzo-validation/v4/is"
)

// DetectURLRequest represents the request body for URL detection. URL may
// also be a social handle (@user@host or @name.bsky.social).
type DetectURLRequest struct {
	URL string `json:"url"`
}

// Validate validates the DetectURLRequest
func (d DetectURLRequest) Validate() error {
	return validation.ValidateStruct(&d,
		validation.Field(&d.URL,
			validation.Required.Error("URL is required"),
			validation.When(!social.IsHandle(d.URL),
				is.URL.Error("URL must be a valid URL or social handle"),
			),
		),
	)
}

// DetectURLResponse represents the response for URL detection
type DetectURLResponse struct {
	URL   string  `json:"url"`
	Type  string  `json:"type"`
	Title *string `json:"title"`
	// Social is set when URL is a social account's feed.
	Social *social.Identity `json:"social,omitempty"`
}

// DiscoverFeedRequest represents the request body for feed discovery
type DiscoverFeedRequest struct {
	URL string `json:"url"`
}

// Validate validates the DiscoverFeedRequest
func (d DiscoverFeedRequest) Validate() error {
	return validation.ValidateStruct(&d,
		validation.Field(&d.URL,
			validation.Required.Error("URL is required"),
			is.URL.Error("URL must be a valid URL"),
		),
	)
}

// DiscoveredFeedDTO represents a single discovered feed in the response
type DiscoveredFeedDTO struct {
	URL   string `json:"url"`
	Title string `json:"title"`
}

// DiscoverFeedResponse represents the response for feed discovery
type DiscoverFeedResponse struct {
	Feeds []DiscoveredFeedDTO `json:"feeds"`
}
