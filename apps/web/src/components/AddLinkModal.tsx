import { useEffect, useRef, useState } from 'react';
import { isSocialHandle, type ContentList, type DetectURLResponse, type DiscoverFeedResponse } from '@cairn/shared';
import { ReadService } from '../services/read';
import { useFocusTrap } from '../hooks/useFocusTrap';
import { decodeEntities } from '../utils/decodeEntities';
import './AddLinkModal.css';

interface AddLinkModalProps {
  onClose: () => void;
  onSuccess?: () => void;
  closing?: boolean;
}

function isValidUrl(urlString: string): boolean {
  const trimmed = urlString.trim();
  if (!trimmed) return false;
  const urlToTest = /^https?:\/\//.test(trimmed) ? trimmed : `https://${trimmed}`;
  try {
    const parsed = new URL(urlToTest);
    // Reject single-label hosts (e.g. "not-a-url", "asdf") that have no TLD —
    // they pass URL parsing but will never resolve publicly.
    return parsed.hostname.includes('.');
  } catch {
    return false;
  }
}

function normalizeUrl(urlString: string): string {
  const trimmed = urlString.trim();
  return /^https?:\/\//.test(trimmed) ? trimmed : `https://${trimmed}`;
}

export default function AddLinkModal({ onClose, onSuccess, closing = false }: AddLinkModalProps) {
  const [url, setUrl] = useState('');
  const [loading, setLoading] = useState(false);
  const [detecting, setDetecting] = useState(false);
  const [discovering, setDiscovering] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [detectionResult, setDetectionResult] = useState<DetectURLResponse | null>(null);
  // Where a subscribed feed's new items land. Defaults to Reads, matching the
  // backend default, and to Feed for a social account (short posts to skim).
  const [feedList, setFeedList] = useState<ContentList>('reads');
  // Multiple feeds discovered: show inline picker
  const [feedChoices, setFeedChoices] = useState<DiscoverFeedResponse['feeds']>([]);
  const inputRef = useRef<HTMLInputElement>(null);
  const modalRef = useRef<HTMLDivElement>(null);
  // Capture the element that had focus when the modal opened so we can restore
  // it on close — required by ARIA modal best practices.
  const triggerRef = useRef<HTMLElement | null>(null);
  // Handle to the in-flight detection (debounce timer + cancel flag) so a
  // dismiss can abandon it. Detection is not user-initiated — it fires on every
  // URL change — so it must never block closing the modal.
  const detectRunRef = useRef<{ cancelled: boolean; timer: ReturnType<typeof setTimeout> } | null>(
    null,
  );
  // Handle to the in-flight Find-feed request so a dismiss can abandon it —
  // same rationale as detectRunRef: a hung network request must never trap
  // the user, and a late response must not setState (or, on mobile, alert).
  const discoverRunRef = useRef<{ cancelled: boolean } | null>(null);

  useFocusTrap(modalRef);

  // Focus the input on mount; restore focus to the trigger on unmount.
  useEffect(() => {
    if (document.activeElement instanceof HTMLElement) {
      triggerRef.current = document.activeElement;
    }
    inputRef.current?.focus();
    return () => {
      triggerRef.current?.focus();
    };
  }, []);

  // Debounced URL detection when the URL changes
  useEffect(() => {
    // Drop the previous URL's result and choice immediately so a stale feed
    // detection can't route (or label) a different URL while this one is pending.
    setDetectionResult(null);
    setFeedList('reads');
    const handle = isSocialHandle(url);
    if (!url.trim() || !(handle || isValidUrl(url))) {
      setDetecting(false);
      return;
    }
    // A handle goes to detection as typed; detection resolves it to a feed.
    const target = handle ? url.trim() : normalizeUrl(url);
    // Detecting from the edit on, not from when the debounce fires: until then
    // there is no result, so Add (and Enter) must wait rather than act on none.
    setDetecting(true);

    const runDetect = async () => {
      try {
        const result = await ReadService.detectURL(target);
        if (!run.cancelled) {
          setDetectionResult(result);
          if (result.social) setFeedList('feed');
        }
      } catch {
        if (!run.cancelled) setDetectionResult({ url: target, type: 'unknown', title: null });
      } finally {
        if (!run.cancelled) setDetecting(false);
      }
    };

    // Small debounce so rapid keystrokes don't fire many requests
    const run = { cancelled: false, timer: setTimeout(runDetect, 400) };
    detectRunRef.current = run;
    return () => {
      run.cancelled = true;
      clearTimeout(run.timer);
    };
  }, [url]);

  const handleUrlChange = (value: string) => {
    setUrl(value);
    if (error) setError(null);
    setFeedChoices([]);
  };

  const handleSubmit = async () => {
    // A handle can only be added once detection has resolved it to an account's feed.
    if (isSocialHandle(url)) {
      if (!detectionResult?.social) {
        setError("Couldn't find that account");
        return;
      }
    } else if (!isValidUrl(url)) {
      setError('Please enter a valid URL');
      return;
    }
    setError(null);
    setLoading(true);
    try {
      // A social account (handle or profile URL) is added by its resolved feed URL.
      const submitUrl = detectionResult?.social ? detectionResult.url : normalizeUrl(url);
      await ReadService.addURL({
        url: submitUrl,
        type: detectionResult?.type,
        title: detectionResult?.title ?? undefined,
        list: detectionResult?.type === 'feed' ? feedList : undefined,
      });
      // Close and refresh
      onClose();
      if (onSuccess) onSuccess();
    } catch (err) {
      const msg = err instanceof Error ? err.message : '';
      if (msg.includes('already subscribed')) {
        setError('Already subscribed to this feed');
      } else if (msg.includes('Failed to subscribe')) {
        setError('Failed to subscribe to feed');
      } else if (msg.includes('Failed to add')) {
        setError('Failed to add article');
      } else {
        // Don't surface raw backend errors (e.g. Go dial/DNS messages) to the user.
        console.error('Add link failed:', err);
        setError("Couldn't add that link — check the URL and try again.");
      }
    } finally {
      setLoading(false);
    }
  };

  const handleFindFeed = async () => {
    if (!isValidUrl(url)) {
      setError('Please enter a valid URL');
      return;
    }
    setError(null);
    setFeedChoices([]);
    setDiscovering(true);
    const run = { cancelled: false };
    discoverRunRef.current = run;
    try {
      const normalizedUrl = normalizeUrl(url);
      const { feeds } = await ReadService.discoverFeed(normalizedUrl);
      if (run.cancelled) return;
      if (feeds.length === 0) {
        setError('No RSS feed found for this site');
        return;
      }
      if (feeds.length === 1) {
        // Single feed: fill input; detection effect will re-run as 'feed'
        setUrl(feeds[0].url);
        return;
      }
      // Multiple feeds: show inline picker
      setFeedChoices(feeds);
    } catch (err) {
      if (!run.cancelled) setError(err instanceof Error ? err.message : 'Unknown error');
    } finally {
      if (!run.cancelled) setDiscovering(false);
    }
  };

  const handlePickFeed = (feedUrl: string) => {
    setUrl(feedUrl);
    setFeedChoices([]);
  };

  const handleClose = () => {
    // Only a real submit in flight blocks dismissal. `detecting` / `discovering`
    // are advisory background work and must not trap the user.
    if (loading) return;

    // Abandon any pending / in-flight detection so a late response can't call
    // setState after the modal unmounts.
    if (detectRunRef.current) {
      detectRunRef.current.cancelled = true;
      clearTimeout(detectRunRef.current.timer);
    }
    // Same for an in-flight Find-feed request.
    if (discoverRunRef.current) discoverRunRef.current.cancelled = true;
    setDetecting(false);
    setDiscovering(false);
    setUrl('');
    setError(null);
    setDetectionResult(null);
    setFeedChoices([]);
    onClose();
  };

  const handleKeyDown = (e: React.KeyboardEvent) => {
    if (e.key === 'Escape') handleClose();
    // Gated like the Add button: submitting mid-detection would skip the Feed/Reads choice.
    if (e.key === 'Enter' && !isBusy) handleSubmit();
  };

  const getSubmitLabel = () => {
    if (loading) return 'Adding…';
    if (detecting) return 'Detecting…';
    if (detectionResult?.type === 'feed') return 'Add Feed';
    return 'Add';
  };

  const isBusy = loading || detecting || discovering;

  return (
    // Overlay backdrop
    <div className={`add-link-overlay${closing ? ' add-link-overlay--closing' : ''}`} role="dialog" aria-modal="true" aria-label="Add link">
      <div className="add-link-modal" ref={modalRef} onKeyDown={handleKeyDown}>
        <div className="add-link-modal__body">
          <input
            ref={inputRef}
            type="url"
            className={`add-link-modal__input${error ? ' add-link-modal__input--error' : ''}`}
            placeholder="Add link or @handle"
            aria-label="URL to add"
            value={url}
            onChange={(e) => handleUrlChange(e.target.value)}
            disabled={loading}
            autoCapitalize="off"
            autoCorrect="off"
            spellCheck={false}
          />
          {error && <p className="add-link-modal__error">{error}</p>}

          {detectionResult?.type === 'feed' && (
            <fieldset className="add-link-modal__list-choice" disabled={loading}>
              <legend>New items go to</legend>
              {(['reads', 'feed'] as const).map((choice) => (
                <label key={choice}>
                  <input
                    type="radio"
                    name="feed-list"
                    value={choice}
                    checked={feedList === choice}
                    onChange={() => setFeedList(choice)}
                  />
                  {choice === 'feed' ? 'Feed' : 'Reads'}
                </label>
              ))}
            </fieldset>
          )}

          {feedChoices.length > 0 && (
            <ul className="add-link-modal__feed-list">
              {feedChoices.map((feed) => (
                <li key={feed.url}>
                  <button
                    type="button"
                    className="add-link-modal__feed-item"
                    onClick={() => handlePickFeed(feed.url)}
                  >
                    {feed.title ? decodeEntities(feed.title) : feed.url}
                  </button>
                </li>
              ))}
            </ul>
          )}

          <div className="add-link-modal__actions">
            <button
              type="button"
              className="add-link-modal__btn add-link-modal__btn--primary"
              onClick={handleSubmit}
              disabled={isBusy || !url.trim()}
            >
              {getSubmitLabel()}
            </button>

            {detectionResult?.type !== 'feed' && !isSocialHandle(url) && (
              <button
                type="button"
                className="add-link-modal__btn add-link-modal__btn--secondary"
                onClick={handleFindFeed}
                disabled={isBusy || !url.trim()}
              >
                {discovering ? 'Finding…' : 'Find feed'}
              </button>
            )}

            <button
              type="button"
              className="add-link-modal__btn add-link-modal__btn--cancel"
              onClick={handleClose}
              disabled={loading}
            >
              Cancel
            </button>
          </div>
        </div>
      </div>
      {/* Click outside to close */}
      <div className="add-link-overlay__backdrop" onClick={handleClose} aria-hidden="true" />
    </div>
  );
}
