'use client';

import { useRouter } from 'next/navigation';
import { useRef, useState } from 'react';

import { ApiError, borrow } from './api';

/**
 * One Idempotency-Key per borrow attempt, kept for as long as the outcome of the attempt could still be a success.
 *
 * - Success, or a definite business rejection (the item is gone, the limit is reached, bad input): the server has
 *   decided, so the key is dropped and the next click is a new attempt.
 * - The network dropped, the request timed out, or the server failed (5xx): the borrow may have gone through, so the
 *   key is kept and the next click returns that loan instead of repeating it. `unsure` is true.
 * - 429 (rate limited) and 401 (the session ended): the server did not look at this request, so they say nothing
 *   about an earlier attempt whose reply was lost. The key is kept, `unsure` stays as it was, and the message says what
 *   to wait for. Dropping the key here is what would turn a borrow that did go through into "already borrowed".
 *
 * After any failure, onFailure runs so the page can refresh what it showed (for example how many are available): the
 * answer on screen may have been out of date, and a retry is better judged on fresh numbers.
 *
 * While the outcome is unknown the page must still let the user press Borrow: the borrow may well have gone through,
 * which would show as "none available", and the retry returns the loan that was made.
 */
const UNSURE_MESSAGE = 'We could not confirm whether this went through. Press Borrow again: it is safe to retry.';

/** What a failed borrow means for the key: see the comment on useBorrow. Exported for its test. */
export function classify(e: unknown): { keepKey: boolean; unsure: boolean; message: string } {
  if (!(e instanceof ApiError)) return { keepKey: true, unsure: true, message: UNSURE_MESSAGE };
  if (e.status === 429) {
    const wait = e.retryAfter ? ` in ${e.retryAfter} seconds` : ' in a moment';
    return { keepKey: true, unsure: false, message: `Too many requests. Press Borrow again${wait}.` };
  }
  if (e.status === 401) {
    return { keepKey: true, unsure: false, message: 'Your session has ended. Sign in and press Borrow again.' };
  }
  if (e.status >= 500 || e.status === 408) return { keepKey: true, unsure: true, message: UNSURE_MESSAGE };
  return { keepKey: false, unsure: false, message: e.message };
}

export function useBorrow(itemId: string, onFailure?: () => void) {
  const router = useRouter();
  const key = useRef<string | undefined>(undefined);
  const [borrowing, setBorrowing] = useState(false);
  const [error, setError] = useState<string>();
  const [unsure, setUnsure] = useState(false);

  async function run() {
    setBorrowing(true);
    setError(undefined);
    key.current ??= crypto.randomUUID();
    try {
      await borrow(itemId, key.current);
      key.current = undefined;
      setUnsure(false);
      router.push('/loans');
    } catch (e) {
      const failure = classify(e);
      if (failure.keepKey) {
        if (failure.unsure) setUnsure(true);
        setError(failure.message);
      } else {
        key.current = undefined;
        setUnsure(false);
        setError(failure.message);
      }
      setBorrowing(false);
      onFailure?.();
    }
  }

  return { borrowing, error, unsure, run };
}
