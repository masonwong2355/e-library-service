'use client';

import { Alert, Button, Card, Group, Loader, Stack, Text, Title } from '@mantine/core';
import { use, useCallback, useEffect, useState } from 'react';

import { api, fetchAvailability, type Availability, type JournalDetails } from '@/lib/api';
import { useAuth } from '@/lib/auth';
import { useBorrow } from '@/lib/useBorrow';

import { AvailabilityBadge } from '../../availability';

/** Each issue of a journal is its own journal, with the issue in the title. */
export default function JournalPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = use(params);
  const { username, login } = useAuth();
  const [journal, setJournal] = useState<JournalDetails>();
  const [availability, setAvailability] = useState<Availability>();
  const [availabilityUnknown, setAvailabilityUnknown] = useState(false);
  const [error, setError] = useState<string>();

  const refreshAvailability = useCallback(
    () => fetchAvailability([id])
      .then((found) => { setAvailability(found[id]); setAvailabilityUnknown(false); })
      .catch(() => setAvailabilityUnknown(true)),
    [id],
  );
  const { borrowing, error: borrowError, unsure, needsLogin, run: borrowJournal } = useBorrow(id, refreshAvailability);

  useEffect(() => {
    api<JournalDetails>(`/journals/${encodeURIComponent(id)}`).then(setJournal).catch((e: Error) => setError(e.message));
    refreshAvailability();
  }, [id, refreshAvailability]);

  if (!journal) return error ? <Alert color="red">{error}</Alert> : <Loader />;

  return (
    <Stack>
      <div>
        <Title order={2}>{journal.title}</Title>
        <Text c="dimmed">{journal.publisher}</Text>
      </div>
      <Text>{journal.description}</Text>
      <Group><AvailabilityBadge availability={availability} unknown={availabilityUnknown} /></Group>
      {(borrowError ?? error) && <Alert color="red">{borrowError ?? error}</Alert>}
      <Group>
        {username ? (
          <>
            <Button onClick={borrowJournal} loading={borrowing} disabled={availability?.availableLicences === 0 && !unsure}>
              Borrow for 14 days
            </Button>
            {needsLogin && <Button variant="default" onClick={login}>Sign in again</Button>}
          </>
        ) : (
          <Button onClick={login}>Sign in to borrow</Button>
        )}
      </Group>
      <Title order={3}>Articles</Title>
      {journal.articles.map((article) => (
        <Card withBorder key={article.id}>
          <Text fw={600}>{article.title}</Text>
          <Text size="sm" c="dimmed">{article.authors} · from page {article.startPage}</Text>
          <Text size="sm">{article.summary}</Text>
        </Card>
      ))}
    </Stack>
  );
}
