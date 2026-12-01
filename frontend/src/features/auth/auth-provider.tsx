import { useEffect, type ReactNode } from 'react';

import { AuthContext } from './auth-context';
import type { AuthStore } from './auth-store';

export function AuthProvider({
  store,
  children,
}: {
  store: AuthStore;
  children: ReactNode;
}) {
  useEffect(() => store.initialize(), [store]);
  return <AuthContext value={store}>{children}</AuthContext>;
}
