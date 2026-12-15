'use client';

import { Alert, Anchor, Card, Group, Loader, Pagination, SegmentedControl, Stack, Text, TextInput, Title } from '@mantine/core';
import { useDebouncedValue } from '@mantine/hooks';
import Link from 'next/link';
import { useEffect, useState } from 'react';

import { api, fetchAvailability, type Availability, type BookSummary, type JournalSummary, type Page } from '@/lib/api';

import { AvailabilityBadge } from './availability';

type Kind = 'books' | 'journals';
type Entry = (BookSummary | JournalSummary) & { id: string };

export default function BrowsePage() {
  const [kind, setKind] = useState<Kind>('books');
  const [query, setQuery] = useState('');
  const [page, setPage] = useState(1);
  const [search] = useDebouncedValue(query, 300);
  const [results, setResults] = useState<Page<Entry>>();
  const [availability, setAvailability] = useState<Record<string, Availability>>({});
  const [availabilityUnknown, setAvailabilityUnknown] = useState(false);
  const [error, setError] = useState<string>();

  useEffect(() => {
    // Ignore answers that arrive after the user has typed something else.
    let stale = false;
    const params = new URLSearchParams({ q: search, page: String(page - 1), size: '8' });
    api<Page<Entry>>(`/${kind}?${params}`)
      .then((result) => {
        if (stale) return;
        // The list is shown as soon as the catalog answers. Availability comes from lending and is fetched
        // separately: if it fails, the list stays and each item says "Availability unknown" (Borrow is still decided
        // by the backend).
        setResults(result);
        setAvailability({});
        setAvailabilityUnknown(false);
        setError(undefined);
        fetchAvailability(result.content.map((entry) => entry.id))
          .then((free) => { if (!stale) setAvailability(free); })
          .catch(() => { if (!stale) setAvailabilityUnknown(true); });
      })
      .catch((e: Error) => { if (!stale) setError(e.message); });
    return () => { stale = true; };
  }, [kind, search, page]);

  return (
    <Stack>
      <Title order={2}>Browse</Title>
      <Group align="end">
        <TextInput
          flex={1}
          label={kind === 'books' ? 'Search by title or author' : 'Search by title or publisher'}
          maxLength={100}
          value={query}
          onChange={(e) => { setQuery(e.currentTarget.value); setPage(1); }}
        />
        <SegmentedControl
          aria-label="Type"
          value={kind}
          onChange={(value) => { setKind(value as Kind); setResults(undefined); setPage(1); }}
          data={[{ value: 'books', label: 'Books' }, { value: 'journals', label: 'Journals' }]}
        />
      </Group>
      {error && <Alert color="red">{error}</Alert>}
      {!results && !error && <Loader />}
      {results?.content.length === 0 && <Text c="dimmed">Nothing matches your search.</Text>}
      {results?.content.map((entry) => (
        <Card withBorder key={entry.id}>
          <Group justify="space-between">
            <div>
              <Anchor component={Link} href={`/${kind}/${entry.id}`} fw={600}>{entry.title}</Anchor>
              <Text size="sm" c="dimmed">{'author' in entry ? entry.author : entry.publisher}</Text>
            </div>
            <AvailabilityBadge availability={availability[entry.id]} unknown={availabilityUnknown} />
          </Group>
        </Card>
      ))}
      {results && results.page.totalPages > 1 && (
        <Pagination total={results.page.totalPages} value={page} onChange={setPage} />
      )}
    </Stack>
  );
}
