import { createContext, useContext, useSyncExternalStore } from 'react';

import type { AuthStore } from './auth-store';

export const AuthContext = createContext<AuthStore | null>(null);

export function useAuth() {
  const store = useContext(AuthContext);
  if (!store) throw new Error('Authentication provider is missing.');
  const state = useSyncExternalStore(store.subscribe, store.snapshot);
  return { state, store };
}
