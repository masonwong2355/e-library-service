'use client';

import { Alert, Button, Card, Group, Loader, Modal, Stack, Text } from '@mantine/core';
import { useMediaQuery } from '@mantine/hooks';
import { useCallback, useEffect, useState } from 'react';

import { api, type Loan, type ReadingArticle, type ReadingMetadata } from '@/lib/api';
import { useAuth } from '@/lib/auth';

import { explain, PageReader } from './page-reader';

/** The articles of a journal on loan. Choosing one opens it in the same reader that a book uses. */
function ArticleList({ articles, onPick }: { articles: ReadingArticle[]; onPick: (article: ReadingArticle) => void }) {
  if (articles.length === 0) return <Text c="dimmed">This journal has no articles ready to read yet.</Text>;
  return (
    <Stack>
      <Text size="sm" c="dimmed">Choose an article to read.</Text>
      {articles.map((article) => (
        <Card withBorder key={article.id}>
          <Group justify="space-between" wrap="nowrap">
            <div>
              <Text fw={600}>{article.title}</Text>
              <Text size="sm" c="dimmed">{article.authors} · {article.totalPages} pages</Text>
            </div>
            <Button onClick={() => onPick(article)}>Read</Button>
          </Group>
        </Card>
      ))}
    </Stack>
  );
}

/**
 * Opens a loan for reading. It asks the server what there is to read: a book opens straight into the page reader, and
 * a journal first lists its articles, and the one the user picks opens in the same reader. The reader asks for pages by
 * loan (and article) and page number, and never by file.
 */
export function LoanReader({ loan, onClose, onLoanEnded }: { loan: Loan | undefined; onClose: () => void; onLoanEnded: () => void }) {
  const { username } = useAuth();
  const small = useMediaQuery('(max-width: 48em)');
  const [reading, setReading] = useState<ReadingMetadata>();
  const [problem, setProblem] = useState<{ message: string; ended?: boolean }>();
  const [article, setArticle] = useState<ReadingArticle>();

  const loanId = loan?.id;
  useEffect(() => {
    setReading(undefined);
    setProblem(undefined);
    setArticle(undefined);
    if (!loanId) return;
    let stale = false;
    api<ReadingMetadata>(`/loans/${loanId}/content`)
      .then((result) => { if (!stale) setReading(result); })
      .catch((error: unknown) => {
        if (stale) return;
        const { message, ended } = explain(error);
        setProblem({ message, ended });
        if (ended) onLoanEnded();
      });
    return () => { stale = true; };
  }, [loanId, onLoanEnded]);

  // Signing out closes the reader.
  useEffect(() => {
    if (!username && loan) onClose();
  }, [username, loan, onClose]);

  const back = useCallback(() => setArticle(undefined), []);
  const title = article && reading ? `${reading.title}: ${article.title}` : reading?.title ?? loan?.itemTitle;

  return (
    <Modal opened={!!loan} onClose={onClose} title={title} size="xl" fullScreen={!!small} padding={small ? 'sm' : 'md'}>
      {loan && (
        <Stack>
          {problem && <Alert color={problem.ended ? 'orange' : 'red'}>{problem.message}</Alert>}
          {!reading && !problem && <Group justify="center" p="xl"><Loader aria-label="Opening" /></Group>}
          {reading?.kind === 'BOOK' && reading.totalPages && (
            <PageReader
              key={reading.loanId}
              title={reading.title}
              byline={reading.author}
              dueAt={reading.dueAt}
              totalPages={reading.totalPages}
              pagesPath={`/loans/${reading.loanId}/pages`}
              onEnded={onLoanEnded}
              onClose={onClose}
            />
          )}
          {reading?.kind === 'JOURNAL' && !article && (
            <>
              <Text size="sm" c="dimmed">{reading.title} · Due {new Date(reading.dueAt).toLocaleDateString()}</Text>
              <ArticleList articles={reading.articles ?? []} onPick={setArticle} />
            </>
          )}
          {reading?.kind === 'JOURNAL' && article && (
            <>
              <Group><Button variant="subtle" size="xs" onClick={back}>Back to articles</Button></Group>
              <PageReader
                key={article.id}
                title={article.title}
                byline={article.authors}
                dueAt={reading.dueAt}
                totalPages={article.totalPages}
                pagesPath={`/loans/${reading.loanId}/articles/${article.id}/pages`}
                onEnded={onLoanEnded}
                onClose={onClose}
              />
            </>
          )}
        </Stack>
      )}
    </Modal>
  );
}
