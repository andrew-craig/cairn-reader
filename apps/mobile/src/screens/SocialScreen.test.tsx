import React from 'react';
import { render, screen } from '@testing-library/react-native';
import type { UnifiedSubscription } from '@cairn/shared';
import { RssScreen } from './RssScreen';
import { SocialScreen } from './SocialScreen';
import { ReadService } from '../services/read';

jest.mock('../services/read', () => ({
  ReadService: {
    listAllSubscriptions: jest.fn(),
    detectURL: jest.fn(),
    addURL: jest.fn(),
  },
}));

jest.mock('@react-navigation/native', () => ({
  useNavigation: () => ({ canGoBack: () => true, goBack: jest.fn() }),
  // eslint-disable-next-line @typescript-eslint/no-require-imports
  useFocusEffect: (cb: () => void) => require('react').useEffect(() => cb(), [cb]),
}));

const mockedReadService = ReadService as jest.Mocked<typeof ReadService>;

const goBlog: UnifiedSubscription = {
  id: 'sub-rss',
  type: 'rss',
  title: 'Go Blog',
  subscribed_at: '2025-01-01T00:00:00Z',
  list: 'reads',
  rss_data: { feed_id: 'feed-1', feed_url: 'https://go.dev/feed' },
};

const alice: UnifiedSubscription = {
  id: 'sub-social',
  type: 'rss',
  title: 'Alice',
  subscribed_at: '2025-01-01T00:00:00Z',
  list: 'feed',
  rss_data: {
    feed_id: 'feed-2',
    feed_url: 'https://mastodon.social/@alice.rss',
    social: { platform: 'mastodon', handle: '@alice@mastodon.social' },
  },
};

describe('Social and RSS screens', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockedReadService.listAllSubscriptions.mockResolvedValue({
      subscriptions: [goBlog, alice],
      total_count: 2,
      failed_sources: [],
    });
  });

  it('Social lists only social accounts, by handle', async () => {
    render(<SocialScreen />);

    await screen.findByText('Alice');
    expect(screen.getByText('@alice@mastodon.social')).toBeTruthy();
    expect(screen.queryByText('Go Blog')).toBeNull();
  });

  it('RSS leaves social accounts out', async () => {
    render(<RssScreen />);

    await screen.findByText('Go Blog');
    expect(screen.queryByText('Alice')).toBeNull();
  });
});
