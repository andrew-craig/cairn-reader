package dto

import "github.com/andrew-craig/cairn-reader/pkg/rss/social"

// SubscriptionType represents the type of subscription
type SubscriptionType string

const (
	SubscriptionTypeRSS   SubscriptionType = "rss"
	SubscriptionTypeEmail SubscriptionType = "email" // Future
)

// UnifiedSubscription represents a subscription from any source (RSS or email)
type UnifiedSubscription struct {
	ID           string           `json:"id"`
	Type         SubscriptionType `json:"type"`
	Title        string           `json:"title"`
	Description  string           `json:"description,omitempty"`
	SubscribedAt string           `json:"subscribed_at"`
	List         string           `json:"list"` // "feed" or "reads": where this source's new items land

	// Type-specific data (only one will be populated based on Type)
	RSSData   *RSSSubscriptionData   `json:"rss_data,omitempty"`
	EmailData *EmailSubscriptionData `json:"email_data,omitempty"` // Future
}

// RSSSubscriptionData contains RSS-specific subscription information
type RSSSubscriptionData struct {
	FeedID        string `json:"feed_id"`
	FeedURL       string `json:"feed_url"`
	SiteURL       string `json:"site_url,omitempty"`
	PollingTier   string `json:"polling_tier,omitempty"`
	LastFetchedAt string `json:"last_fetched_at,omitempty"`
	// Social is set when the feed is published by a social account (shown
	// under Social rather than RSS).
	Social *social.Identity `json:"social,omitempty"`
}

// EmailSubscriptionData contains email-specific subscription information
// Future implementation
type EmailSubscriptionData struct {
	EmailAddress string `json:"email_address"`
	FilterRules  string `json:"filter_rules,omitempty"`
}

// ListSubscriptionsResponse represents the response for listing all subscriptions
type ListSubscriptionsResponse struct {
	Subscriptions []UnifiedSubscription `json:"subscriptions"`
	TotalCount    int                   `json:"total_count"`
	// FailedSources lists the sources that could not be loaded; their subscriptions are
	// missing from Subscriptions and TotalCount. Empty when every source answered.
	FailedSources []SubscriptionType `json:"failed_sources"`
}
