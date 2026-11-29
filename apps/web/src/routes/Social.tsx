import FeedSubscriptions from '../components/FeedSubscriptions';

// Social screen (/you/social): feeds of followed social accounts (Mastodon and
// other fediverse servers, Bluesky).
export default function Social() {
  return <FeedSubscriptions kind="social" />;
}
