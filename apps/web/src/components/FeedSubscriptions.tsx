import { useCallback, useEffect, useState } from 'react';
import { isRssSubscription, isSocialSubscription, type UnifiedSubscription } from '@cairn/shared';
import { ReadService } from '../services/read';
import SourceListToggle from './SourceListToggle';
import { decodeEntities } from '../utils/decodeEntities';
import '../routes/Read.css';
import '../routes/Newsletters.css';

// The two kinds of feed subscription, each listed on its own You page.
const KINDS = {
  rss: {
    heading: 'RSS',
    filter: isRssSubscription,
    subtitle: (s: UnifiedSubscription) => s.rss_data?.feed_url,
    loading: 'Loading RSS feeds…',
    loadError: 'Failed to load RSS feeds.',
    empty: 'No RSS subscriptions yet. Add a feed URL from Reads to get started.',
  },
  social: {
    heading: 'Social',
    filter: isSocialSubscription,
    subtitle: (s: UnifiedSubscription) => s.rss_data?.social?.handle || s.rss_data?.feed_url,
    loading: 'Loading social accounts…',
    loadError: 'Failed to load social accounts.',
    empty: 'No social accounts yet. Add a handle like @name@mastodon.social or @name.bsky.social from Reads.',
  },
} as const;

// A You page of feed subscriptions (/you/rss, /you/social). Mirrors mobile's
// RssScreen/SocialScreen + SubscriptionListScreen — shows title and subtitle,
// a Feed/Reads toggle, and per-row unsubscribe (optimistic removal).
export default function FeedSubscriptions({ kind }: { kind: keyof typeof KINDS }) {
  const config = KINDS[kind];
  const [subscriptions, setSubscriptions] = useState<UnifiedSubscription[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  // Track per-row unsubscribe in-progress to prevent double-clicks.
  const [unsubscribing, setUnsubscribing] = useState<Set<string>>(new Set());

  const load = useCallback(async () => {
    setError(null);
    try {
      const response = await ReadService.listAllSubscriptions();
      setSubscriptions(response.subscriptions.filter(config.filter));
    } catch (e) {
      setError(e instanceof Error ? e.message : config.loadError);
    }
  }, [config]);

  useEffect(() => {
    setLoading(true);
    load().finally(() => setLoading(false));
  }, [load]);

  const handleUnsubscribe = useCallback(async (sub: UnifiedSubscription) => {
    if (!sub.rss_data?.feed_id) return;
    if (!window.confirm(`Unsubscribe from ${decodeEntities(sub.title)}?`)) return;
    const feedId = sub.rss_data.feed_id;

    // Optimistic: remove immediately, restore on error.
    let index = -1;
    setSubscriptions((prev) => {
      index = prev.findIndex((s) => s.id === sub.id);
      return prev.filter((s) => s.id !== sub.id);
    });
    setUnsubscribing((prev) => new Set(prev).add(sub.id));
    try {
      await ReadService.unsubscribeFromRSSFeed(feedId);
    } catch {
      // Restore the removed item in its original position.
      setSubscriptions((prev) => {
        const next = [...prev];
        next.splice(index < 0 ? next.length : Math.min(index, next.length), 0, sub);
        return next;
      });
    } finally {
      setUnsubscribing((prev) => {
        const next = new Set(prev);
        next.delete(sub.id);
        return next;
      });
    }
  }, []);

  return (
    <div className="read">
      <header className="read__header">
        <h1 className="sr-only">{config.heading}</h1>
      </header>

      {loading ? (
        <p className="read__status">{config.loading}</p>
      ) : error ? (
        <div className="read__status">
          <p className="read__error">{error}</p>
          <button
            type="button"
            className="read__refresh"
            onClick={() => {
              setLoading(true);
              load().finally(() => setLoading(false));
            }}
          >
            Try again
          </button>
        </div>
      ) : subscriptions.length === 0 ? (
        <p className="read__status">{config.empty}</p>
      ) : (
        <ul className="read__list feeds__list">
          {subscriptions.map((sub) => (
            <li key={sub.id} className="feeds__item">
              <div className="feeds__info">
                <span className="feeds__title">{decodeEntities(sub.title)}</span>
                {config.subtitle(sub) && <span className="feeds__url">{config.subtitle(sub)}</span>}
              </div>
              {sub.rss_data?.feed_id && (
                <SourceListToggle
                  type="rss"
                  sourceKey={sub.rss_data.feed_id}
                  list={sub.list}
                  label={decodeEntities(sub.title)}
                />
              )}
              <button
                type="button"
                className="feeds__unsubscribe"
                onClick={() => handleUnsubscribe(sub)}
                disabled={unsubscribing.has(sub.id) || !sub.rss_data?.feed_id}
              >
                {unsubscribing.has(sub.id) ? 'Removing…' : 'Unsubscribe'}
              </button>
            </li>
          ))}
        </ul>
      )}
      {subscriptions.length > 0 && (
        <p className="read__status">Feed or Reads applies to new items only.</p>
      )}
    </div>
  );
}
