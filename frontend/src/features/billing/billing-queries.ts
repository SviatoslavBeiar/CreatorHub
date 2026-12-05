import { useQuery } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';

import { useAuth } from '@/features/auth/auth-context';
import { ApiError } from '@/shared/api/problem-details';
import {
  readCheckout,
  readPurchaseHistory,
  type CheckoutStatus,
  type HistoryKind,
} from './billing-api';
import { retryDelay } from './billing-errors';

const pollMs = 2_500;
const pollingBudgetMs = 45_000;

function canPoll(status: CheckoutStatus | undefined) {
  return status === 'CREATING' || status === 'OPEN' || status === 'PROCESSING';
}

export function billingHistoryKey(userId?: string) {
  return ['billing', 'history', userId] as const;
}

export function billingCheckoutKey(userId?: string, checkoutId?: string) {
  return ['billing', 'checkout', userId, checkoutId] as const;
}

export function useCheckout(id: string | undefined) {
  const { state, store } = useAuth();
  const userId = state.status === 'authenticated' ? state.user.id : undefined;
  const [deadline] = useState(() => Date.now() + pollingBudgetMs);
  return useQuery({
    queryKey: billingCheckoutKey(userId, id),
    enabled: Boolean(userId && id),
    queryFn: ({ signal }) =>
      store.authorized((token) => readCheckout(token, id ?? '', signal)),
    retry: false,
    gcTime: 0,
    refetchOnWindowFocus: false,
    refetchOnReconnect: false,
    refetchInterval: (query) => {
      const { error, errorUpdatedAt, data } = query.state;
      if (Date.now() >= deadline) return false;
      if (error instanceof ApiError && error.status === 429) {
        const delay = Math.max(
          pollMs,
          errorUpdatedAt + retryDelay(error, errorUpdatedAt) - Date.now(),
        );
        return Date.now() + delay < deadline ? delay : false;
      }
      return !error && canPoll(data?.status) && Date.now() + pollMs < deadline
        ? pollMs
        : false;
    },
  });
}

export function usePurchaseHistory(
  kind: HistoryKind,
  page: number,
  enabled = true,
) {
  const { state, store } = useAuth();
  const userId = state.status === 'authenticated' ? state.user.id : undefined;
  return useQuery({
    queryKey: [...billingHistoryKey(userId), kind, page],
    enabled: Boolean(userId) && enabled,
    queryFn: ({ signal }) =>
      store.authorized((token) =>
        readPurchaseHistory(token, kind, page, signal),
      ),
    retry: false,
    gcTime: 0,
  });
}

export function useCheckoutAction() {
  const { state, store } = useAuth();
  const userId = state.status === 'authenticated' ? state.user.id : undefined;
  const running = useRef(false);
  const mounted = useRef(false);
  const [busy, setBusy] = useState(false);
  const [retryAt, setRetryAt] = useState(0);

  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  useEffect(() => {
    if (!retryAt) return;
    const timer = window.setTimeout(
      () => setRetryAt(0),
      Math.max(0, retryAt - Date.now()),
    );
    return () => window.clearTimeout(timer);
  }, [retryAt]);

  function isCurrent() {
    const current = store.snapshot();
    return (
      mounted.current &&
      current.status === 'authenticated' &&
      current.user.id === userId
    );
  }

  async function run<T>(
    operation: (token: string) => Promise<T>,
    accept: (result: T) => void | Promise<void>,
  ) {
    if (running.current || !userId || retryAt > Date.now()) return;
    running.current = true;
    setBusy(true);
    try {
      const result = await store.authorized(operation);
      if (isCurrent()) await accept(result);
    } catch (error) {
      if (isCurrent()) {
        const delay = retryDelay(error);
        if (delay) setRetryAt(Date.now() + delay);
        throw error;
      }
    } finally {
      running.current = false;
      if (isCurrent()) setBusy(false);
    }
  }

  return { run, isCurrent, userId, busy, coolingDown: retryAt > 0 };
}
