import FeedSubscriptions from '../components/FeedSubscriptions';

// RSS screen (/you/rss): the user's ordinary RSS/Atom feed subscriptions.
export default function Rss() {
  return <FeedSubscriptions kind="rss" />;
}
