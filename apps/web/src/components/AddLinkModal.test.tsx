import { describe, expect, it, vi, beforeEach } from 'vitest';
import { act, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import AddLinkModal from './AddLinkModal';
import { ReadService } from '../services/read';

// Gating dismissal on `detecting` traps the user — detection is not
// user-initiated (fires on a 400ms debounce on every URL change). Escape, the
// Cancel button and the backdrop must all dismiss while a detection is pending.

describe('AddLinkModal dismissal during URL detection', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    // Detection never resolves -> the modal stays in the `detecting` state.
    vi.spyOn(ReadService, 'detectURL').mockReturnValue(new Promise(() => {}));
  });

  async function openAndStartDetecting() {
    const onClose = vi.fn();
    render(<AddLinkModal onClose={onClose} />);
    const input = screen.getByLabelText('URL to add');
    await userEvent.type(input, 'https://example.com');
    await waitFor(() => expect(ReadService.detectURL).toHaveBeenCalled());
    await screen.findByText('Detecting…');
    return onClose;
  }

  it('Escape dismisses while detecting', async () => {
    const onClose = await openAndStartDetecting();
    await userEvent.keyboard('{Escape}');
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('the Cancel button stays enabled and dismisses while detecting', async () => {
    const onClose = await openAndStartDetecting();
    const cancel = screen.getByRole('button', { name: 'Cancel' });
    expect((cancel as HTMLButtonElement).disabled).toBe(false);
    await userEvent.click(cancel);
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('the backdrop dismisses while detecting', async () => {
    const onClose = await openAndStartDetecting();
    const backdrop = document.querySelector('.add-link-overlay__backdrop') as HTMLElement;
    await userEvent.click(backdrop);
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('a real submit in flight still blocks dismissal', async () => {
    vi.spyOn(ReadService, 'detectURL').mockResolvedValue({ url: 'https://example.com', type: 'page', title: null });
    vi.spyOn(ReadService, 'addURL').mockReturnValue(new Promise(() => {}));
    const onClose = vi.fn();
    render(<AddLinkModal onClose={onClose} />);
    await userEvent.type(screen.getByLabelText('URL to add'), 'https://example.com');
    await userEvent.click(await screen.findByRole('button', { name: 'Add' }));
    await screen.findByText('Adding…');
    await userEvent.keyboard('{Escape}');
    expect(onClose).not.toHaveBeenCalled();
  });
});

// Follow-up: dismissal must not be gated on `discovering` either, and
// a late discoverFeed resolution after close must not setState (single-feed
// success calls setUrl, which would re-trigger the detection effect on a
// closing modal).

describe('AddLinkModal dismissal during Find-feed', () => {
  let resolveDiscover: (value: { feeds: { url: string; title: string }[] }) => void;

  beforeEach(() => {
    vi.restoreAllMocks();
    vi.spyOn(ReadService, 'detectURL').mockResolvedValue({
      url: 'https://example.com',
      type: 'page',
      title: null,
    });
    vi.spyOn(ReadService, 'discoverFeed').mockReturnValue(
      new Promise((resolve) => {
        resolveDiscover = resolve;
      }),
    );
  });

  async function openAndStartDiscovering() {
    const onClose = vi.fn();
    render(<AddLinkModal onClose={onClose} />);
    await userEvent.type(screen.getByLabelText('URL to add'), 'https://example.com');
    // Find feed is offered once the URL has been detected.
    await screen.findByRole('button', { name: 'Add' });
    await userEvent.click(screen.getByRole('button', { name: 'Find feed' }));
    await screen.findByText('Finding…');
    return onClose;
  }

  it('the Cancel button dismisses while a feed discovery is pending', async () => {
    const onClose = await openAndStartDiscovering();
    await userEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('a late discoverFeed resolution after close does not mutate state or warn', async () => {
    const errorSpy = vi.spyOn(console, 'error').mockImplementation(() => {});
    const onClose = await openAndStartDiscovering();
    await userEvent.click(screen.getByRole('button', { name: 'Cancel' }));

    await act(async () => {
      resolveDiscover({ feeds: [{ url: 'https://example.com/feed', title: 'Feed' }] });
      await Promise.resolve();
    });

    expect(onClose).toHaveBeenCalledTimes(1);
    // handleClose already cleared the input; a late single-feed success
    // calling setUrl would refill it and re-trigger the detection effect.
    expect((screen.getByLabelText('URL to add') as HTMLInputElement).value).toBe('');
    expect(errorSpy).not.toHaveBeenCalled();
  });
});

// A detected feed asks where new items should land; pages never send a list.
describe('AddLinkModal Feed/Reads choice', () => {
  const feedDetection = { url: 'https://example.com/rss', type: 'feed' as const, title: 'Example' };

  beforeEach(() => {
    vi.restoreAllMocks();
  });

  async function typeUrl(value: string) {
    await userEvent.type(screen.getByLabelText('URL to add'), value);
  }

  it('defaults a detected feed to Reads and sends the chosen list', async () => {
    vi.spyOn(ReadService, 'detectURL').mockResolvedValue(feedDetection);
    const addSpy = vi.spyOn(ReadService, 'addURL').mockResolvedValue({ type: 'feed' } as never);
    render(<AddLinkModal onClose={vi.fn()} />);
    await typeUrl('https://example.com/rss');

    const reads = (await screen.findByLabelText('Reads')) as HTMLInputElement;
    expect(reads.checked).toBe(true);
    await userEvent.click(screen.getByLabelText('Feed'));
    await userEvent.click(screen.getByRole('button', { name: 'Add Feed' }));

    await waitFor(() =>
      expect(addSpy).toHaveBeenCalledWith(expect.objectContaining({ type: 'feed', list: 'feed' })),
    );
  });

  it('does not offer the choice or send a list for a page', async () => {
    vi.spyOn(ReadService, 'detectURL').mockResolvedValue({
      url: 'https://example.com/post',
      type: 'page',
      title: null,
    });
    const addSpy = vi.spyOn(ReadService, 'addURL').mockResolvedValue({ type: 'page' } as never);
    render(<AddLinkModal onClose={vi.fn()} />);
    await typeUrl('https://example.com/post');

    await screen.findByRole('button', { name: 'Add' });
    expect(screen.queryByLabelText('Feed')).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Add' }));

    await waitFor(() => expect(addSpy).toHaveBeenCalled());
    expect(addSpy.mock.calls[0][0].list).toBeUndefined();
  });

  it('drops the feed choice when the URL changes to a page', async () => {
    vi.spyOn(ReadService, 'detectURL').mockImplementation(async (u) =>
      u.endsWith('/rss') ? feedDetection : { url: u, type: 'page', title: null },
    );
    const addSpy = vi.spyOn(ReadService, 'addURL').mockResolvedValue({ type: 'page' } as never);
    render(<AddLinkModal onClose={vi.fn()} />);
    await typeUrl('https://example.com/rss');
    await userEvent.click(await screen.findByLabelText('Feed'));

    await userEvent.type(screen.getByLabelText('URL to add'), '2');
    await waitFor(() => expect(screen.queryByLabelText('Feed')).toBeNull());
    await userEvent.click(await screen.findByRole('button', { name: 'Add' }));

    await waitFor(() => expect(addSpy).toHaveBeenCalled());
    expect(addSpy.mock.calls[0][0].list).toBeUndefined();
  });
});

describe('AddLinkModal Enter key', () => {
  it('does not submit while detection is pending', async () => {
    vi.restoreAllMocks();
    vi.spyOn(ReadService, 'detectURL').mockReturnValue(new Promise(() => {}));
    const addSpy = vi.spyOn(ReadService, 'addURL').mockResolvedValue({ type: 'feed' } as never);
    render(<AddLinkModal onClose={vi.fn()} />);
    await userEvent.type(screen.getByLabelText('URL to add'), 'https://example.com/rss');
    await screen.findByText('Detecting…');

    await userEvent.keyboard('{Enter}');

    expect(addSpy).not.toHaveBeenCalled();
  });
});

describe('AddLinkModal social handles', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('detects a handle as typed, defaults to Feed, and adds the resolved feed URL', async () => {
    const detect = vi.spyOn(ReadService, 'detectURL').mockResolvedValue({
      url: 'https://mastodon.social/@alice.rss',
      type: 'feed',
      title: 'Alice',
      social: { platform: 'mastodon', handle: '@alice@mastodon.social' },
    });
    const add = vi.spyOn(ReadService, 'addURL').mockResolvedValue({ type: 'feed' } as never);
    render(<AddLinkModal onClose={vi.fn()} />);

    await userEvent.type(screen.getByLabelText('URL to add'), '@alice@mastodon.social');
    const addFeed = await screen.findByRole('button', { name: 'Add Feed' });

    expect(detect).toHaveBeenLastCalledWith('@alice@mastodon.social');
    expect((screen.getByRole('radio', { name: 'Feed' }) as HTMLInputElement).checked).toBe(true);
    expect(screen.queryByRole('button', { name: 'Find feed' })).toBeNull();

    await userEvent.click(addFeed);
    expect(add).toHaveBeenCalledWith({
      url: 'https://mastodon.social/@alice.rss',
      type: 'feed',
      title: 'Alice',
      list: 'feed',
    });
  });

  it('refuses a handle that does not resolve to an account', async () => {
    vi.spyOn(ReadService, 'detectURL').mockResolvedValue({ url: '@nobody@example.com', type: 'unknown', title: null });
    const add = vi.spyOn(ReadService, 'addURL');
    render(<AddLinkModal onClose={vi.fn()} />);

    await userEvent.type(screen.getByLabelText('URL to add'), '@nobody@example.com');
    await waitFor(() => expect(ReadService.detectURL).toHaveBeenCalled());
    await userEvent.click(await screen.findByRole('button', { name: 'Add' }));

    expect(await screen.findByText("Couldn't find that account")).toBeTruthy();
    expect(add).not.toHaveBeenCalled();
  });

  it('keeps the Reads default for an ordinary feed', async () => {
    vi.spyOn(ReadService, 'detectURL').mockResolvedValue({ url: 'https://example.com/rss', type: 'feed', title: 'Blog' });
    render(<AddLinkModal onClose={vi.fn()} />);

    await userEvent.type(screen.getByLabelText('URL to add'), 'https://example.com/rss');
    await screen.findByRole('button', { name: 'Add Feed' });

    expect((screen.getByRole('radio', { name: 'Reads' }) as HTMLInputElement).checked).toBe(true);
  });
});

describe('AddLinkModal before the detection debounce fires', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('waits for detection instead of refusing a handle pressed straight away', async () => {
    vi.spyOn(ReadService, 'detectURL').mockResolvedValue({
      url: 'https://mastodon.social/@alice.rss',
      type: 'feed',
      title: 'Alice',
      social: { platform: 'mastodon', handle: '@alice@mastodon.social' },
    });
    render(<AddLinkModal onClose={vi.fn()} />);

    const input = screen.getByLabelText('URL to add');
    await userEvent.type(input, '@alice@mastodon.social{Enter}');

    // Enter during the debounce does nothing: Add reads Detecting… until the result lands.
    expect(screen.queryByText("Couldn't find that account")).toBeNull();
    expect(await screen.findByRole('button', { name: 'Add Feed' })).toBeTruthy();
    expect(screen.queryByText("Couldn't find that account")).toBeNull();
  });
});
