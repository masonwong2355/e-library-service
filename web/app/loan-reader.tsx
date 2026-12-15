'use client';

import { Alert, Button, Card, Group, Loader, Modal, Stack, Text } from '@mantine/core';
import { useCallback, useEffect, useState } from 'react';

import { api, ApiError, fetchPdf, type JournalDetails, type Loan } from '@/lib/api';
import { useAuth } from '@/lib/auth';

/** What to tell the reader for each way a request for a document can fail. */
function explain(error: unknown): { message: string; signIn?: boolean; ended?: boolean } {
  if (!(error instanceof ApiError)) {
    return { message: 'We could not reach the server. Check your connection and try again.' };
  }
  switch (error.code) {
    case 'LOAN_NOT_ACTIVE':
      return { message: 'This loan has ended. Borrow it again to keep reading.', ended: true };
    case 'LOAN_NOT_FOUND':
      return { message: 'This loan could not be found.', ended: true };
    case 'ARTICLE_NOT_FOUND':
      return { message: 'That article is not part of this loan.' };
    case 'CONTENT_UNAVAILABLE':
      return { message: 'This document is not available right now. Please try again later.' };
    case 'SESSION_EXPIRED':
      return { message: 'Your session has expired.', signIn: true };
    default:
      return error.status === 401
        ? { message: 'Your session has expired.', signIn: true }
        : { message: error.message };
  }
}

type View =
  | { status: 'loading' }
  | { status: 'ready'; url: string }
  | { status: 'error'; message: string; signIn?: boolean };

/**
 * Shows one PDF. The file is fetched with the user's token and shown from an object URL. The URL is released when the
 * document is replaced, when the reader is closed or unmounted, and when the user signs out, so it does not leak.
 */
function PdfPane({ title, load, onEnded }: { title: string; load: () => Promise<Blob>; onEnded: () => void }) {
  const { username, login } = useAuth();
  const [view, setView] = useState<View>({ status: 'loading' });
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let cancelled = false;
    let objectUrl: string | undefined;
    setView({ status: 'loading' });
    load()
      .then((blob) => {
        if (cancelled) return;
        objectUrl = URL.createObjectURL(blob);
        setView({ status: 'ready', url: objectUrl });
      })
      .catch((error: unknown) => {
        if (cancelled) return;
        const { message, signIn, ended } = explain(error);
        setView({ status: 'error', message, signIn });
        if (ended) onEnded();
      });
    return () => {
      cancelled = true;
      if (objectUrl) URL.revokeObjectURL(objectUrl);
    };
  }, [load, attempt, onEnded]);

  // Signing out ends the session: drop the document at once.
  useEffect(() => {
    if (!username) setView({ status: 'loading' });
  }, [username]);

  if (view.status === 'loading') return <Group justify="center" p="xl"><Loader /></Group>;
  if (view.status === 'error') {
    return (
      <Stack>
        <Alert color="red">{view.message}</Alert>
        <Group>
          {view.signIn ? <Button onClick={login}>Sign in</Button> : <Button variant="default" onClick={() => setAttempt((n) => n + 1)}>Try again</Button>}
        </Group>
      </Stack>
    );
  }
  return <iframe src={view.url} title={title} style={{ width: '100%', height: '75vh', border: 0 }} />;
}

/** The articles of a journal on loan. They are public metadata, so this is the ordinary journal endpoint. */
function ArticleList({ journalId, onPick }: { journalId: string; onPick: (article: JournalDetails['articles'][number]) => void }) {
  const [articles, setArticles] = useState<JournalDetails['articles']>();
  const [error, setError] = useState<string>();

  useEffect(() => {
    api<JournalDetails>(`/journals/${encodeURIComponent(journalId)}`)
      .then((journal) => setArticles(journal.articles))
      .catch((e: Error) => setError(e.message));
  }, [journalId]);

  if (error) return <Alert color="red">{error}</Alert>;
  if (!articles) return <Group justify="center" p="xl"><Loader /></Group>;
  return (
    <Stack>
      <Text size="sm" c="dimmed">Choose an article to read.</Text>
      {articles.map((article) => (
        <Card withBorder key={article.id}>
          <Group justify="space-between" wrap="nowrap">
            <div>
              <Text fw={600}>{article.title}</Text>
              <Text size="sm" c="dimmed">{article.authors} · from page {article.startPage}</Text>
            </div>
            <Button onClick={() => onPick(article)}>Read</Button>
          </Group>
        </Card>
      ))}
    </Stack>
  );
}

/**
 * Opens a loan for reading. A book opens straight into the reader. A journal first lists its articles, and the one
 * the user picks opens in the reader. The reader asks for a document by loan (and article) and never by file.
 */
export function LoanReader({ loan, onClose, onLoanEnded }: { loan: Loan | undefined; onClose: () => void; onLoanEnded: () => void }) {
  const [article, setArticle] = useState<JournalDetails['articles'][number]>();

  // A different loan starts from its own beginning.
  useEffect(() => setArticle(undefined), [loan?.id]);

  const loanId = loan?.id;
  const loadBook = useCallback(() => fetchPdf(`/loans/${loanId}/content`), [loanId]);
  const loadArticle = useCallback(
    () => fetchPdf(`/loans/${loanId}/articles/${article?.id}/content`),
    [loanId, article?.id],
  );

  const title = article ? `${loan?.itemTitle}: ${article.title}` : loan?.itemTitle;
  const subtitle = loan ? `Due ${new Date(loan.dueAt).toLocaleDateString()}` : '';

  return (
    <Modal opened={!!loan} onClose={onClose} title={title} size="xl">
      {loan && (
        <Stack>
          <Group justify="space-between">
            <Text size="sm" c="dimmed">{subtitle}</Text>
            {article && <Button variant="subtle" size="xs" onClick={() => setArticle(undefined)}>Back to articles</Button>}
          </Group>
          {loan.kind === 'BOOK' && <PdfPane title={title ?? 'Book'} load={loadBook} onEnded={onLoanEnded} />}
          {loan.kind === 'JOURNAL' && !article && <ArticleList journalId={loan.itemId} onPick={setArticle} />}
          {loan.kind === 'JOURNAL' && article && <PdfPane title={title ?? 'Article'} load={loadArticle} onEnded={onLoanEnded} />}
        </Stack>
      )}
    </Modal>
  );
}
