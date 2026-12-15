'use client';

import { useRouter } from 'next/navigation';
import { useRef, useState } from 'react';

import { ApiError, borrow } from './api';

/**
 * One Idempotency-Key per borrow attempt. If the outcome is unknown (the network dropped, or the server failed),
 * the next click reuses the key, so a borrow that did go through is returned, not repeated. Once the server
 * has given a definite answer, the key is dropped and the next click starts a new attempt.
 *
 * After any failure, onFailure runs so the page can refresh what it showed (for example how many are available):
 * the answer on screen may have been out of date, and a retry is better judged on fresh numbers.
 *
 * While the outcome is unknown, `unsure` is true. The borrow may well have gone through, which would show as "none
 * available", so the page must still let the user press Borrow: the retry returns the loan that was made.
 */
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
      if (e instanceof ApiError && e.status < 500) {
        key.current = undefined;
        setUnsure(false);
        setError(e.message);
      } else {
        setUnsure(true);
        setError('We could not confirm whether this went through. Press Borrow again: it is safe to retry.');
      }
      setBorrowing(false);
      onFailure?.();
    }
  }

  return { borrowing, error, unsure, run };
}
