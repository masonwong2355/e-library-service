/**
 * The Idempotency-Key of a borrow whose outcome is not known yet, kept in sessionStorage so that it survives a reload,
 * the page being remounted, or a sign-in redirect (all the same tab). It is scoped to the signed-in user and the item, so
 * another user, or another item, never reuses it, and it expires when the backend forgets keys (24 hours).
 *
 * sessionStorage is per tab and cleared when the tab closes, and the key is only a random value that means nothing
 * without a valid token. If storage is unavailable (for example some private modes), the key simply is not kept.
 */
const RETENTION_MS = 24 * 60 * 60 * 1000; // what the backend keeps a key for

type Stored = { key: string; at: number };

const slot = (subject: string, itemId: string) => `elibrary:borrow-key:${subject}:${itemId}`;

export function loadBorrowKey(subject: string, itemId: string, now = Date.now()): string | undefined {
  try {
    const raw = sessionStorage.getItem(slot(subject, itemId));
    if (!raw) return undefined;
    const stored = JSON.parse(raw) as Stored;
    if (typeof stored.key === 'string' && now - stored.at < RETENTION_MS) return stored.key;
    sessionStorage.removeItem(slot(subject, itemId));
  } catch {
    // unreadable or unavailable: treat as no key
  }
  return undefined;
}

export function saveBorrowKey(subject: string, itemId: string, key: string, now = Date.now()) {
  try {
    const existing = loadBorrowKey(subject, itemId, now);
    // Keep the original timestamp when the same key is saved again, so a key never outlives its 24 hours.
    const at = existing === key ? (JSON.parse(sessionStorage.getItem(slot(subject, itemId)) ?? '{}') as Stored).at ?? now : now;
    sessionStorage.setItem(slot(subject, itemId), JSON.stringify({ key, at } satisfies Stored));
  } catch {
    // storage unavailable: the key stays in memory only
  }
}

export function clearBorrowKey(subject: string, itemId: string) {
  try {
    sessionStorage.removeItem(slot(subject, itemId));
  } catch {
    // nothing to clear
  }
}
