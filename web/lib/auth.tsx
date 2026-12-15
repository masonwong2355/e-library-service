'use client';

import Keycloak from 'keycloak-js';
import { createContext, useContext, useEffect, useState, type ReactNode } from 'react';

const keycloak =
  typeof window === 'undefined'
    ? null
    : new Keycloak({
        url: process.env.NEXT_PUBLIC_KEYCLOAK_URL ?? 'http://localhost:8081',
        realm: 'elibrary',
        clientId: 'elibrary-web',
      });

// init() may only run once per page load, and React runs effects twice in development.
let initialised: Promise<boolean> | undefined;

type Auth = { ready: boolean; username?: string; subject?: string; login: () => void; logout: () => void };

const AuthContext = createContext<Auth>({ ready: false, login: () => {}, logout: () => {} });

export function AuthProvider({ children }: { children: ReactNode }) {
  const [state, setState] = useState<{ ready: boolean; username?: string; subject?: string }>({ ready: false });

  useEffect(() => {
    initialised ??= keycloak!.init({ onLoad: 'check-sso', pkceMethod: 'S256', checkLoginIframe: false });
    initialised
      .then(() => setState({ ready: true, username: keycloak!.tokenParsed?.preferred_username, subject: keycloak!.tokenParsed?.sub }))
      // Browsing still works when Keycloak is down.
      .catch(() => setState({ ready: true }));
  }, []);

  const auth: Auth = {
    ...state,
    login: () => keycloak?.login(),
    logout: () => keycloak?.logout({ redirectUri: window.location.origin + '/' }),
  };
  return <AuthContext.Provider value={auth}>{children}</AuthContext.Provider>;
}

export const useAuth = () => useContext(AuthContext);

/** A token with at least 30 seconds left, or undefined when signed out. */
export async function accessToken() {
  if (!keycloak?.authenticated) return undefined;
  await keycloak.updateToken(30);
  return keycloak.token;
}
