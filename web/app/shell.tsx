'use client';

import { Anchor, Button, Container, Group, MantineProvider, Text } from '@mantine/core';
import Link from 'next/link';
import type { ReactNode } from 'react';

import { AuthProvider, useAuth } from '@/lib/auth';

function Header() {
  const { ready, username, login, logout } = useAuth();
  return (
    <Group justify="space-between" py="md">
      <Group>
        <Anchor component={Link} href="/" fw={700}>E-Library</Anchor>
        {username && <Anchor component={Link} href="/loans">My loans</Anchor>}
      </Group>
      {ready && (
        <Group>
          {username && <Text size="sm">{username}</Text>}
          <Button variant="light" onClick={username ? logout : login}>{username ? 'Sign out' : 'Sign in'}</Button>
        </Group>
      )}
    </Group>
  );
}

export function Shell({ children }: { children: ReactNode }) {
  return (
    <MantineProvider defaultColorScheme="auto">
      <AuthProvider>
        <Container size="md" pb="xl">
          <Header />
          <main>{children}</main>
        </Container>
      </AuthProvider>
    </MantineProvider>
  );
}
