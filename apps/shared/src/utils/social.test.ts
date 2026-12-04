import { describe, expect, it } from 'vitest';
import type { UnifiedSubscription } from '../types';
import { isRssSubscription, isSocialHandle, isSocialSubscription } from './social';

describe('isSocialHandle', () => {
  it.each([
    ['@alice@mastodon.social', true],
    ['alice@mastodon.social', true],
    [' @alice.bsky.social ', true],
    ['@alice.com', true],
    ['https://mastodon.social/@alice', false],
    ['example.com/feed', false],
    ['@alice', false],
    ['@alice@localhost', false],
  ])('%s → %s', (input, expected) => {
    expect(isSocialHandle(input)).toBe(expected);
  });
});

describe('subscription kinds', () => {
  const base = { id: '1', title: 't', subscribed_at: '', list: 'reads' as const };
  const rss: UnifiedSubscription = { ...base, type: 'rss', rss_data: { feed_id: 'f', feed_url: 'u' } };
  const social: UnifiedSubscription = {
    ...base,
    type: 'rss',
    rss_data: { feed_id: 'f', feed_url: 'u', social: { platform: 'mastodon', handle: '@a@b.c' } },
  };
  const email: UnifiedSubscription = { ...base, type: 'email' };

  it('splits RSS feeds from social feeds and leaves email out of both', () => {
    expect([rss, social, email].map(isRssSubscription)).toEqual([true, false, false]);
    expect([rss, social, email].map(isSocialSubscription)).toEqual([false, true, false]);
  });
});
