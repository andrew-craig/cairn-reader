import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { UnifiedSubscription } from '@cairn/shared';
import Rss from './Rss';
import Social from './Social';
import Newsletters from './Newsletters';
import { ReadService } from '../services/read';

const rssSub: UnifiedSubscription = {
  id: 'sub-rss',
  type: 'rss',
  title: 'Hacker News',
  subscribed_at: '2026-01-01T00:00:00Z',
  list: 'feed',
  rss_data: { feed_id: 'feed-1', feed_url: 'https://news.example/rss' } as UnifiedSubscription['rss_data'],
};

const socialSub: UnifiedSubscription = {
  id: 'sub-social',
  type: 'rss',
  title: 'Alice',
  subscribed_at: '2026-01-01T00:00:00Z',
  list: 'feed',
  rss_data: {
    feed_id: 'feed-2',
    feed_url: 'https://mastodon.social/@alice.rss',
    social: { platform: 'mastodon', handle: '@alice@mastodon.social' },
  },
};

const emailSub: UnifiedSubscription = {
  id: 'sender-1',
  type: 'email',
  title: 'Weekly Letter',
  subscribed_at: '2026-01-01T00:00:00Z',
  list: 'reads',
  email_data: { email_address: 'letter@example.com' } as UnifiedSubscription['email_data'],
};

describe('subscription screens', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.spyOn(ReadService, 'listAllSubscriptions').mockResolvedValue({
      subscriptions: [rssSub, socialSub, emailSub],
      total_count: 3,
      failed_sources: [],
    });
    vi.spyOn(ReadService, 'getOrCreateEmailAddress').mockResolvedValue('me@cairn.test');
  });

  it('RSS lists only feeds, each with a Feed/Reads toggle and the new-items note', async () => {
    render(<Rss />);

    await screen.findByText('Hacker News');
    expect(screen.queryByText('Weekly Letter')).toBeNull();
    expect(screen.queryByText('Alice')).toBeNull();
    expect(screen.getByRole('group', { name: 'Destination for Hacker News' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Feed' }).getAttribute('aria-pressed')).toBe('true');
    expect(screen.getByText(/applies to new items only/i)).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Unsubscribe' })).toBeTruthy();
  });

  it('Social lists only social accounts, by handle, with a toggle and unsubscribe', async () => {
    render(<Social />);

    await screen.findByText('Alice');
    expect(screen.getByText('@alice@mastodon.social')).toBeTruthy();
    expect(screen.queryByText('Hacker News')).toBeNull();
    expect(screen.queryByText('Weekly Letter')).toBeNull();
    expect(screen.getByRole('group', { name: 'Destination for Alice' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Unsubscribe' })).toBeTruthy();
  });

  it('puts a feed back where it was when unsubscribing fails', async () => {
    const second: UnifiedSubscription = {
      ...rssSub,
      id: 'sub-rss-2',
      title: 'Lobsters',
      rss_data: { feed_id: 'feed-9', feed_url: 'https://lobste.rs/rss' },
    };
    vi.mocked(ReadService.listAllSubscriptions).mockResolvedValue({
      subscriptions: [rssSub, second],
      total_count: 2,
      failed_sources: [],
    });
    vi.spyOn(window, 'confirm').mockReturnValue(true);
    vi.spyOn(ReadService, 'unsubscribeFromRSSFeed').mockRejectedValue(new Error('boom'));
    render(<Rss />);
    await screen.findByText('Hacker News');

    await userEvent.click(screen.getAllByRole('button', { name: 'Unsubscribe' })[0]);

    await waitFor(() => expect(screen.getAllByRole('button', { name: 'Unsubscribe' })).toHaveLength(2));
    const titles = Array.from(document.querySelectorAll('.feeds__title')).map((el) => el.textContent);
    expect(titles).toEqual(['Hacker News', 'Lobsters']);
  });

  it('Newsletters lists only senders, each with a toggle and no unsubscribe', async () => {
    render(<Newsletters />);

    await screen.findByText('Weekly Letter');
    expect(screen.queryByText('Hacker News')).toBeNull();
    expect(screen.queryByText('Alice')).toBeNull();
    expect(screen.getByRole('group', { name: 'Destination for Weekly Letter' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Reads' }).getAttribute('aria-pressed')).toBe('true');
    expect(screen.queryByRole('button', { name: 'Unsubscribe' })).toBeNull();
  });
});
