import type { UnifiedSubscription } from '../types';

// Mirrors pkg/rss/social: @user@host (or user@host) for ActivityPub servers,
// @name.bsky.social (a single @ and a domain) for Bluesky.
const FEDIVERSE_HANDLE = /^@?[A-Za-z0-9_.-]+@[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)+$/;
const BLUESKY_HANDLE = /^@[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)+$/;

/**
 * Whether the input is a social handle rather than a URL. A handle is sent to
 * detection as typed (never prefixed with https://); detection resolves it to
 * the account's feed.
 */
export function isSocialHandle(input: string): boolean {
  const trimmed = input.trim();
  return FEDIVERSE_HANDLE.test(trimmed) || BLUESKY_HANDLE.test(trimmed);
}

/** A social account's feed: listed under Social on the You page. */
export function isSocialSubscription(s: UnifiedSubscription): boolean {
  return s.type === 'rss' && !!s.rss_data?.social;
}

/** An ordinary RSS/Atom feed: listed under RSS on the You page. */
export function isRssSubscription(s: UnifiedSubscription): boolean {
  return s.type === 'rss' && !s.rss_data?.social;
}
