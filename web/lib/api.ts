import { accessToken } from './auth';

export type ItemKind = 'BOOK' | 'JOURNAL';
export type Page<T> = { content: T[]; page: { number: number; totalPages: number } };
export type BookSummary = { id: string; title: string; author: string };
export type BookDetails = BookSummary & { description: string };
export type JournalSummary = { id: string; title: string; publisher: string };
export type ArticleSummary = { id: string; title: string; authors: string; summary: string; startPage: number };
export type JournalDetails = JournalSummary & { description: string; articles: ArticleSummary[] };
export type Availability = { totalLicences: number; availableLicences: number };
export type Loan = { id: string; itemId: string; kind: ItemKind; itemTitle: string; dueAt: string };
/** One article of a journal on loan, with its number of pages. */
export type ReadingArticle = { id: string; title: string; authors: string; totalPages: number };
/** What there is to read on a loan. A book has an author and a page count; a journal has articles. No file is ever named. */
export type ReadingMetadata = {
  loanId: string;
  itemId: string;
  kind: ItemKind;
  title: string;
  author?: string;
  totalPages?: number;
  dueAt: string;
  articles?: ReadingArticle[];
};

/**
 * The server answered, with this status and, for the API's own errors, a stable code (for example LOAN_NOT_ACTIVE).
 * A 429 also says how many seconds to wait. A network failure is not an ApiError: the outcome is then unknown.
 */
export class ApiError extends Error {
  constructor(message: string, readonly status: number, readonly code?: string, readonly retryAfter?: number) {
    super(message);
  }
}

/** The Authorization header, refreshing the token if it is about to expire. Fails as an ApiError if the session is over. */
async function authorization(): Promise<Record<string, string>> {
  try {
    const token = await accessToken();
    return token ? { Authorization: `Bearer ${token}` } : {};
  } catch {
    throw new ApiError('Your session has expired. Sign in again.', 401, 'SESSION_EXPIRED');
  }
}

export async function api<T>(path: string, init: RequestInit = {}): Promise<T> {
  const response = await fetch(`/api/v1${path}`, {
    ...init,
    headers: {
      ...init.headers,
      ...(init.body ? { 'Content-Type': 'application/json' } : {}),
      ...(await authorization()),
    },
  });
  if (!response.ok) throw await problem(response);
  return response.json();
}

/** The backend answers errors with RFC 9457 problem details; this turns one into an ApiError. */
async function problem(response: Response): Promise<ApiError> {
  const body = await response.json().catch(() => null);
  const wait = Number(response.headers.get('Retry-After'));
  return new ApiError(body?.detail ?? `Request failed (${response.status})`, response.status, body?.code,
    Number.isFinite(wait) && wait > 0 ? wait : undefined);
}

/**
 * Fetches one page image the reader is allowed to read, with the user's token. A plain image URL would not carry the
 * Authorization header, so the page is fetched here and handed to the viewer as a Blob. The response is never cached
 * (`no-store`), and the caller can abort it, so a page that is no longer wanted does not arrive late.
 */
export async function fetchImage(path: string, signal: AbortSignal): Promise<Blob> {
  const response = await fetch(`/api/v1${path}`, { headers: await authorization(), cache: 'no-store', signal });
  if (!response.ok) throw await problem(response);
  const blob = await response.blob();
  if (signal.aborted) throw new DOMException('Aborted', 'AbortError');
  if (!blob.type.startsWith('image/')) throw new ApiError('The server did not send an image.', 502, 'NOT_AN_IMAGE');
  return blob;
}

/** Licences belong to lending, so the catalogue lists do not carry them; ask for the visible ids at once. */
export function fetchAvailability(ids: string[]): Promise<Record<string, Availability>> {
  return ids.length === 0 ? Promise.resolve({}) : api(`/availability?itemIds=${ids.join(',')}`);
}

/** The caller owns the key, so a retry after an unknown outcome can send the same one. See useBorrow. */
export function borrow(itemId: string, idempotencyKey: string): Promise<Loan> {
  return api('/loans', {
    method: 'POST',
    headers: { 'Idempotency-Key': idempotencyKey },
    body: JSON.stringify({ itemId }),
  });
}
