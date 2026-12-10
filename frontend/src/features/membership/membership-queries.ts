import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';

import { useAuth } from '@/features/auth/auth-context';
import { ApiError } from '@/shared/api/problem-details';
import * as api from './membership-api';

export const publicMembershipKey = ['membership', 'public'] as const;
const privateKey = (userId?: string) =>
  ['membership', 'workspace', userId] as const;

function useWorkspaceIdentity() {
  const { state, store } = useAuth();
  return {
    store,
    userId:
      state.status === 'authenticated' && state.user.roles.includes('CREATOR')
        ? state.user.id
        : undefined,
  };
}

function useWorkspaceQuery<T>(
  key: readonly string[],
  operation: (token: string, signal: AbortSignal) => Promise<T>,
) {
  const { store, userId } = useWorkspaceIdentity();
  return useQuery({
    queryKey: [...privateKey(userId), ...key],
    enabled: Boolean(userId),
    gcTime: 0,
    queryFn: ({ signal }) =>
      store.authorized((token) => operation(token, signal)),
  });
}

export function useMembershipWorkspace() {
  return useWorkspaceQuery(['list'], api.list);
}

export function useMembershipTier(tierId: string) {
  return useWorkspaceQuery(['tier', tierId], (token, signal) =>
    api.tier(token, tierId, signal),
  );
}

export function useMembershipPrices(tierId: string) {
  return useWorkspaceQuery(['prices', tierId], (token, signal) =>
    api.prices(token, tierId, signal),
  );
}

export function usePublicMemberships(slug: string, enabled = true) {
  return useQuery({
    queryKey: [...publicMembershipKey, slug],
    enabled: Boolean(slug) && enabled,
    gcTime: 0,
    queryFn: ({ signal }) => api.publicTiers(slug, signal),
  });
}

export function useMembershipWrite<Input, Output>(
  operation: (token: string, input: Input) => Promise<Output>,
) {
  const { userId, store } = useWorkspaceIdentity();
  const client = useQueryClient();
  async function refresh() {
    const current = store.snapshot();
    if (
      current.status === 'authenticated' &&
      current.user.id === userId &&
      current.user.roles.includes('CREATOR')
    ) {
      await Promise.all([
        client.invalidateQueries({ queryKey: privateKey(userId) }),
        client.invalidateQueries({ queryKey: publicMembershipKey }),
      ]);
    }
  }

  return useMutation({
    mutationFn: (input: Input) =>
      store.authorized((token) => operation(token, input)),
    onSuccess: refresh,
    onError: (error) =>
      error instanceof ApiError && error.status === 409 ? refresh() : undefined,
  });
}
