'use client';

import { Alert, Badge, Button, Card, Group, Loader, Stack, Text, Title } from '@mantine/core';
import { useCallback, useEffect, useState } from 'react';

import { api, type Loan, type Page } from '@/lib/api';
import { useAuth } from '@/lib/auth';

import { LoanReader } from '../loan-reader';

export default function LoansPage() {
  const { ready, username, login } = useAuth();
  const [loans, setLoans] = useState<Loan[]>();
  const [reading, setReading] = useState<Loan>();
  const [error, setError] = useState<string>();

  const load = useCallback(
    // A user holds at most 5 active loans, so one page of 50 is everything.
    () => api<Page<Loan>>('/loans?size=50').then((result) => setLoans(result.content)).catch((e: Error) => setError(e.message)),
    [],
  );

  useEffect(() => {
    if (username) load();
  }, [username, load]);

  async function giveBack(loan: Loan) {
    setError(undefined);
    try {
      await api(`/loans/${loan.id}/return`, { method: 'POST' });
    } catch (e) {
      setError((e as Error).message);
    }
    await load();
  }

  if (!ready) return <Loader />;
  if (!username) return <Button onClick={login}>Sign in to see your loans</Button>;

  return (
    <Stack>
      <Title order={2}>My loans</Title>
      {error && <Alert color="red">{error}</Alert>}
      {!loans && !error && <Loader />}
      {loans?.length === 0 && <Text c="dimmed">You have nothing on loan.</Text>}
      {loans?.map((loan) => (
        <Card withBorder key={loan.id}>
          <Group justify="space-between">
            <div>
              <Group gap="xs">
                <Text fw={600}>{loan.itemTitle}</Text>
                {loan.kind === 'JOURNAL' && <Badge variant="outline">Journal</Badge>}
              </Group>
              <Text size="sm" c="dimmed">Due {new Date(loan.dueAt).toLocaleDateString()}</Text>
            </div>
            <Group>
              <Button onClick={() => setReading(loan)}>Read</Button>
              <Button variant="default" onClick={() => giveBack(loan)}>Return</Button>
            </Group>
          </Group>
        </Card>
      ))}
      <LoanReader loan={reading} onClose={() => setReading(undefined)} onLoanEnded={load} />
    </Stack>
  );
}
