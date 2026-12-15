'use client';

import { Alert, Button, Group, Loader, NumberInput, Progress, Stack, Text } from '@mantine/core';
import { useCallback, useEffect, useRef, useState } from 'react';

import { ApiError, fetchImage } from '@/lib/api';
import { useAuth } from '@/lib/auth';

/** What to tell the reader for each way a request for a page can fail. */
export function explain(error: unknown): { message: string; signIn?: boolean; ended?: boolean; wait?: number } {
  if (!(error instanceof ApiError)) {
    return { message: 'We could not reach the server. Check your connection and try again.' };
  }
  switch (error.code) {
    case 'LOAN_NOT_ACTIVE':
      return { message: 'Your reading access has ended: this loan was returned or has expired. Borrow it again to keep reading.', ended: true };
    case 'LOAN_NOT_FOUND':
      return { message: 'This loan could not be found.', ended: true };
    case 'PAGE_NOT_FOUND':
      return { message: 'That page does not exist.' };
    case 'ARTICLE_NOT_FOUND':
      return { message: 'That article is not part of this loan.' };
    case 'CONTENT_UNAVAILABLE':
      return { message: 'This page is not available right now. Please try again later.' };
    case 'RATE_LIMITED':
      return { message: `You are turning pages very quickly. Wait ${error.retryAfter ?? 'a few'} seconds and try again.`, wait: error.retryAfter };
    case 'SESSION_EXPIRED':
      return { message: 'Your session has expired.', signIn: true };
    default:
      return error.status === 401 ? { message: 'Your session has expired.', signIn: true } : { message: error.message };
  }
}

type Failure = { message: string; signIn?: boolean; ended?: boolean };

/**
 * Reads one document a page at a time. It is used for a book and, unchanged, for each article of a journal.
 *
 * Only the page on screen is held: it is fetched with the user's token when it is wanted, shown from an object URL, and
 * released as soon as another page replaces it, or the reader is closed, unmounted, or the user signs out. Nothing is
 * kept in localStorage, IndexedDB or any other persistent cache, and the next page is not fetched ahead of time. If the
 * reader turns pages quickly, the request for a page that is no longer wanted is aborted.
 *
 * Whether the reader may see a page is decided by the server on every request. If the loan has ended, the next page
 * is refused, and the reader says so and stops showing the page.
 */
export function PageReader({ title, byline, dueAt, totalPages, pagesPath, onEnded, onClose }: {
  title: string;
  byline?: string;
  dueAt: string;
  totalPages: number;
  /** The path of the pages, without the page number: the number is added to it. */
  pagesPath: string;
  onEnded: () => void;
  onClose: () => void;
}) {
  const { username, login } = useAuth();
  const [page, setPage] = useState(1);
  const [jump, setJump] = useState<string | number>(1);
  const [imageUrl, setImageUrl] = useState<string>();
  const [loading, setLoading] = useState(true);
  const [failure, setFailure] = useState<Failure>();
  const [attempt, setAttempt] = useState(0);
  const shown = useRef<string | undefined>(undefined);

  /** Shows an image and releases the one it replaces. Passing nothing just releases. */
  const show = useCallback((url?: string) => {
    if (shown.current) URL.revokeObjectURL(shown.current);
    shown.current = url;
    setImageUrl(url);
  }, []);

  // The page on screen follows the page number. A request that is no longer wanted is aborted.
  useEffect(() => {
    const controller = new AbortController();
    setLoading(true);
    setFailure(undefined);
    fetchImage(`${pagesPath}/${page}`, controller.signal)
      .then((blob) => {
        if (controller.signal.aborted) return;
        show(URL.createObjectURL(blob));
        setLoading(false);
      })
      .catch((error: unknown) => {
        if (controller.signal.aborted) return;
        const failed = explain(error);
        setLoading(false);
        setFailure(failed);
        if (failed.ended || failed.signIn) show(undefined);       // do not keep showing a page the reader may no longer see
        if (failed.ended) onEnded();
      });
    return () => controller.abort();
  }, [pagesPath, page, attempt, show, onEnded]);

  // Whatever is on screen is released when the reader goes away, and when the user signs out.
  useEffect(() => () => show(undefined), [show]);
  useEffect(() => {
    if (!username) show(undefined);
  }, [username, show]);

  const goTo = useCallback((requested: number) => {
    const next = Math.min(Math.max(Math.trunc(requested), 1), totalPages);
    setPage(next);
    setJump(next);
  }, [totalPages]);

  // Left and right arrows turn the page, unless the reader is typing a page number. Escape is the modal's own.
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      const target = event.target as HTMLElement | null;
      if (target && ['INPUT', 'TEXTAREA', 'SELECT'].includes(target.tagName)) return;
      if (event.altKey || event.ctrlKey || event.metaKey) return;
      if (event.key === 'ArrowLeft') goTo(page - 1);
      if (event.key === 'ArrowRight') goTo(page + 1);
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [goTo, page]);

  const submitJump = () => {
    const requested = Number(jump);
    if (Number.isFinite(requested) && requested >= 1) goTo(requested);
    else setJump(page);
  };

  return (
    <Stack gap="sm">
      <div>
        <Text fw={600}>{title}</Text>
        <Group gap="xs">
          {byline && <Text size="sm" c="dimmed">{byline}</Text>}
          <Text size="sm" c="dimmed">· Due {new Date(dueAt).toLocaleDateString()}</Text>
        </Group>
      </div>

      <Group justify="space-between" wrap="wrap" gap="xs">
        <Group gap="xs" wrap="nowrap">
          <Button variant="default" onClick={() => goTo(page - 1)} disabled={page <= 1} aria-label="Previous page">Previous</Button>
          <Button variant="default" onClick={() => goTo(page + 1)} disabled={page >= totalPages} aria-label="Next page">Next</Button>
        </Group>
        <Group gap="xs" wrap="nowrap">
          <Text size="sm" aria-live="polite">Page {page} of {totalPages}</Text>
          <NumberInput
            aria-label="Go to page"
            w={76}
            size="xs"
            min={1}
            max={totalPages}
            hideControls
            clampBehavior="strict"
            value={jump}
            onChange={setJump}
            onBlur={submitJump}
            onKeyDown={(event) => { if (event.key === 'Enter') event.currentTarget.blur(); }}   // blur submits, and frees the arrow keys
          />
        </Group>
        <Button variant="subtle" onClick={onClose}>Close</Button>
      </Group>

      <Progress value={(page / totalPages) * 100} size="sm" aria-label={`Reading progress: page ${page} of ${totalPages}`} />

      {failure && (
        <Alert color={failure.ended ? 'orange' : 'red'}>
          <Stack gap="xs">
            <Text size="sm">{failure.message}</Text>
            <Group>
              {failure.signIn && <Button size="xs" onClick={login}>Sign in</Button>}
              {!failure.signIn && !failure.ended && <Button size="xs" variant="default" onClick={() => setAttempt((n) => n + 1)}>Try again</Button>}
              {failure.ended && <Button size="xs" variant="default" onClick={onClose}>Close the reader</Button>}
            </Group>
          </Stack>
        </Alert>
      )}

      <div style={{ position: 'relative', minHeight: '55vh', display: 'flex', alignItems: 'center', justifyContent: 'center',
                    background: 'var(--mantine-color-gray-0)', borderRadius: 8, border: '1px solid var(--mantine-color-gray-3)' }}>
        {imageUrl && (
          // eslint-disable-next-line @next/next/no-img-element -- a Blob object URL, not something next/image can optimise
          <img
            src={imageUrl}
            alt={`Page ${page} of ${totalPages} of ${title}`}
            style={{ display: 'block', maxWidth: '100%', maxHeight: '78vh', width: 'auto', height: 'auto', opacity: loading ? 0.45 : 1 }}
          />
        )}
        {loading && <Loader style={{ position: 'absolute' }} aria-label="Loading page" />}
      </div>
    </Stack>
  );
}
