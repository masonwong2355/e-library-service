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

/**
 * The server answered, with this status and, for the API's own errors, a stable code (for example LOAN_NOT_ACTIVE).
 * A network failure is not an ApiError: the outcome is then unknown.
 */
export class ApiError extends Error {
  constructor(message: string, readonly status: number, readonly code?: string) {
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
  return new ApiError(body?.detail ?? `Request failed (${response.status})`, response.status, body?.code);
}

/**
 * Fetches a PDF the reader is allowed to read, with the user's token. A plain link or iframe to a protected endpoint
 * would not carry the Authorization header, so the file is fetched here and handed to the viewer as a Blob.
 * The whole file is held in browser memory while it is shown, so this does not use HTTP range requests to load
 * a large file a piece at a time; the backend does support them.
 */
export async function fetchPdf(path: string): Promise<Blob> {
  const response = await fetch(`/api/v1${path}`, { headers: await authorization() });
  if (!response.ok) throw await problem(response);
  const blob = await response.blob();
  if (blob.type !== 'application/pdf') throw new ApiError('The server did not send a PDF.', 502, 'NOT_A_PDF');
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
