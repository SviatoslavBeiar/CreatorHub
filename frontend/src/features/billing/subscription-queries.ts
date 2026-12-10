import { useQuery } from '@tanstack/react-query';
import { useAuth } from '@/features/auth/auth-context';
import { billingHistoryKey } from './billing-queries';
import {
  readInvoices,
  readMembership,
  readMemberships,
} from './subscription-api';

export function membershipListKey(userId?: string) {
  return [...billingHistoryKey(userId), 'memberships'] as const;
}

export function membershipKey(userId?: string, membershipId?: string) {
  return [...billingHistoryKey(userId), 'membership', membershipId] as const;
}

export function membershipInvoicesKey(userId?: string, membershipId?: string) {
  return [...membershipKey(userId, membershipId), 'invoices'] as const;
}

function useSubscriber() {
  const { state, store } = useAuth();
  return {
    store,
    userId: state.status === 'authenticated' ? state.user.id : undefined,
  };
}

export function useMemberships(
  page: number,
  creatorSlug?: string,
  enabled = true,
) {
  const { store, userId } = useSubscriber();
  return useQuery({
    queryKey: [...membershipListKey(userId), creatorSlug, page],
    enabled: Boolean(userId) && enabled,
    queryFn: ({ signal }) =>
      store.authorized((token) =>
        readMemberships(token, page, signal, creatorSlug),
      ),
    retry: false,
    gcTime: 0,
    refetchOnWindowFocus: false,
  });
}

export function useMembership(id: string) {
  const { store, userId } = useSubscriber();
  return useQuery({
    queryKey: membershipKey(userId, id),
    enabled: Boolean(userId),
    queryFn: ({ signal }) =>
      store.authorized((token) => readMembership(token, id, signal)),
    retry: false,
    gcTime: 0,
    refetchOnWindowFocus: false,
  });
}

export function useInvoices(id: string, page: number) {
  const { store, userId } = useSubscriber();
  return useQuery({
    queryKey: [...membershipInvoicesKey(userId, id), page],
    enabled: Boolean(userId),
    queryFn: ({ signal }) =>
      store.authorized((token) => readInvoices(token, id, page, signal)),
    retry: false,
    gcTime: 0,
    refetchOnWindowFocus: false,
  });
}
