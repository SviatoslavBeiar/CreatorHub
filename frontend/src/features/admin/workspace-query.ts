import { useQuery } from '@tanstack/react-query';

import { useAuth } from '@/features/auth/auth-context';
import {
  canAccessWorkspace,
  type Workspace,
} from '@/features/auth/workspace-access';
import { ApiError } from '@/shared/api/problem-details';

export function workspaceKey(userId: string | null, workspace: Workspace) {
  return ['workspace-data', userId, workspace] as const;
}

export function useWorkspaceQuery<T>(
  workspace: Workspace,
  key: readonly unknown[],
  load: (token: string, signal: AbortSignal) => Promise<T>,
) {
  const { state, store } = useAuth();
  const userId = state.status === 'authenticated' ? state.user.id : null;
  return useQuery({
    queryKey: [...workspaceKey(userId, workspace), ...key],
    enabled: canAccessWorkspace(state, workspace),
    queryFn: async ({ signal }) => {
      try {
        return await store.authorized((token) => load(token, signal));
      } catch (error) {
        if (
          error instanceof ApiError &&
          error.status === 403 &&
          !signal.aborted
        ) {
          store.denyWorkspace(workspace);
          void store.reconcile().catch(() => undefined);
        }
        throw error;
      }
    },
  });
}
