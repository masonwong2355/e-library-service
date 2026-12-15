'use client';

import { Alert, Button, Group, Loader, Stack, Text, Title } from '@mantine/core';
import { use, useCallback, useEffect, useState } from 'react';

import { api, fetchAvailability, type Availability, type BookDetails } from '@/lib/api';
import { useAuth } from '@/lib/auth';
import { useBorrow } from '@/lib/useBorrow';

import { AvailabilityBadge } from '../../availability';

export default function BookPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = use(params);
  const { username, login } = useAuth();
  const [book, setBook] = useState<BookDetails>();
  const [availability, setAvailability] = useState<Availability>();
  const [availabilityUnknown, setAvailabilityUnknown] = useState(false);
  const [error, setError] = useState<string>();

  const refreshAvailability = useCallback(
    () => fetchAvailability([id])
      .then((found) => { setAvailability(found[id]); setAvailabilityUnknown(false); })
      .catch(() => setAvailabilityUnknown(true)),
    [id],
  );
  const { borrowing, error: borrowError, unsure, needsLogin, run: borrowBook } = useBorrow(id, refreshAvailability);

  useEffect(() => {
    api<BookDetails>(`/books/${encodeURIComponent(id)}`).then(setBook).catch((e: Error) => setError(e.message));
    refreshAvailability();
  }, [id, refreshAvailability]);

  if (!book) return error ? <Alert color="red">{error}</Alert> : <Loader />;

  return (
    <Stack>
      <div>
        <Title order={2}>{book.title}</Title>
        <Text c="dimmed">{book.author}</Text>
      </div>
      <Text>{book.description}</Text>
      <Group><AvailabilityBadge availability={availability} unknown={availabilityUnknown} /></Group>
      {(borrowError ?? error) && <Alert color="red">{borrowError ?? error}</Alert>}
      <Group>
        {username ? (
          <>
            <Button onClick={borrowBook} loading={borrowing} disabled={availability?.availableLicences === 0 && !unsure}>
              Borrow for 14 days
            </Button>
            {needsLogin && <Button variant="default" onClick={login}>Sign in again</Button>}
          </>
        ) : (
          <Button onClick={login}>Sign in to borrow</Button>
        )}
      </Group>
    </Stack>
  );
}
