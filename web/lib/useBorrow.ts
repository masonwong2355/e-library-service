'use client';

import { useRouter } from 'next/navigation';
import { useEffect, useRef, useState } from 'react';

import { ApiError, borrow } from './api';
import { useAuth } from './auth';
import { clearBorrowKey, loadBorrowKey, saveBorrowKey } from './borrowKey';

/**
 * One Idempotency-Key per borrow attempt, kept for as long as the outcome of the attempt could still be a success. The
 * key is also kept in sessionStorage (see borrowKey.ts), per user and item, so a reload, a remount or a sign-in redirect
 * does not lose it: after one, the page opens in the "unsure" state and Borrow retries with the same key.
 *
 * - Success, or a definite business rejection (the item is gone, the limit is reached, bad input): the server has
 *   decided, so the key is dropped and the next click is a new attempt.
 * - The network dropped, the request timed out, or the server failed (5xx): the borrow may have gone through, so the
 *   key is kept and the next click returns that loan instead of repeating it. `unsure` is true.
 * - 401 (the session ended): the server did not look at this request, so it says nothing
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
const RESTORED_MESSAGE = 'An earlier attempt to borrow this may have gone through. Press Borrow to check: it is safe to retry.';

/** What a failed borrow means for the key: see the comment on useBorrow. */
function classify(e: unknown): { keepKey: boolean; unsure: boolean; needsLogin: boolean; message: string } {
  if (!(e instanceof ApiError)) return { keepKey: true, unsure: true, needsLogin: false, message: UNSURE_MESSAGE };
  if (e.status === 401) {
    return { keepKey: true, unsure: false, needsLogin: true, message: 'Your session has ended. Sign in again, then press Borrow.' };
  }
  if (e.status >= 500 || e.status === 408) return { keepKey: true, unsure: true, needsLogin: false, message: UNSURE_MESSAGE };
  return { keepKey: false, unsure: false, needsLogin: false, message: e.message };
}

export function useBorrow(itemId: string, onFailure?: () => void) {
  const router = useRouter();
  const { subject } = useAuth();
  const key = useRef<string | undefined>(undefined);
  const [borrowing, setBorrowing] = useState(false);
  const [error, setError] = useState<string>();
  const [unsure, setUnsure] = useState(false);
  const [needsLogin, setNeedsLogin] = useState(false);

  // A key left by an earlier attempt of this user at this item (before a reload or a sign-in): reuse it.
  useEffect(() => {
    const kept = subject ? loadBorrowKey(subject, itemId) : undefined;
    key.current = kept;
    setUnsure(kept !== undefined);
    setError(kept ? RESTORED_MESSAGE : undefined);
  }, [subject, itemId]);

  async function run() {
    setBorrowing(true);
    setError(undefined);
    setNeedsLogin(false);
    const attempt = (key.current ??= crypto.randomUUID());
    if (subject) saveBorrowKey(subject, itemId, attempt);       // before sending: the reply may never come
    try {
      await borrow(itemId, attempt);
      key.current = undefined;
      if (subject) clearBorrowKey(subject, itemId);
      setUnsure(false);
      router.push('/loans');
    } catch (e) {
      const failure = classify(e);
      if (failure.keepKey) {
        if (failure.unsure) setUnsure(true);
      } else {
        key.current = undefined;
        if (subject) clearBorrowKey(subject, itemId);
        setUnsure(false);
      }
      setNeedsLogin(failure.needsLogin);
      setError(failure.message);
      setBorrowing(false);
      onFailure?.();
    }
  }

  return { borrowing, error, unsure, needsLogin, run };
}
