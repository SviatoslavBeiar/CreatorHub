import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';

import { messageFor } from '@/features/auth/auth-fields';
import { useAuth } from '@/features/auth/auth-context';
import { ApiError } from '@/shared/api/problem-details';

import * as api from './monetization-api';

type Action =
  | { kind: 'connect'; country: string }
  | { kind: 'refresh'; returnVisit?: string }
  | { kind: api.LinkAction };

export function monetizationError(error: unknown): string {
  if (error instanceof api.UnsafeStripeLink) {
    return 'Stripe returned an unexpected link. Try creating a new link.';
  }
  if (error instanceof ApiError) {
    switch (error.problem?.code) {
      case 'stripe_not_configured':
      case 'stripe_platform_mismatch':
        return 'Stripe Sandbox is unavailable in this environment.';
      case 'stripe_unsupported_country':
        return 'Select a supported country for this Stripe account.';
      case 'stripe_country_locked':
        return 'This Stripe account already has a country. Refresh the settings to continue.';
      case 'stripe_creation_uncertain':
        return 'CreatorHub could not confirm the existing connection. Contact the platform operator before trying again.';
      case 'stripe_dashboard_unavailable':
        return 'Stripe Dashboard access is unavailable for this account.';
      case 'stripe_account_unavailable':
        return 'This Stripe account is unavailable.';
    }
    switch (error.status) {
      case 400:
        return 'Check the Stripe account country and try again.';
      case 404:
        return 'This Stripe account is unavailable.';
      case 409:
        return 'Stripe cannot complete that action in the current account state.';
      case 502:
      case 503:
      case 504:
        return 'We could not confirm the Stripe account status. Wait a moment and try again.';
    }
  }
  return messageFor(error);
}

export function useMonetization() {
  const { state, store } = useAuth();
  const userId =
    state.status === 'authenticated' && state.user.roles.includes('CREATOR')
      ? state.user.id
      : undefined;
  const key = ['monetization', 'workspace', userId] as const;
  const client = useQueryClient();
  const query = useQuery({
    queryKey: key,
    enabled: Boolean(userId),
    gcTime: 0,
    retry: false,
    queryFn: ({ signal }) =>
      store.authorized((token) => api.readMonetization(token, signal)),
  });
  const [pending, setPending] = useState<Action['kind']>();
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [refreshed, setRefreshed] = useState(false);
  const [retryAt, setRetryAt] = useState(0);
  const running = useRef(false);
  const mounted = useRef(false);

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
    const identity = store.snapshot();
    return (
      mounted.current &&
      identity.status === 'authenticated' &&
      identity.user.id === userId &&
      identity.user.roles.includes('CREATOR')
    );
  }

  async function run(action: Action) {
    if (
      running.current ||
      !userId ||
      (action.kind === 'refresh' && retryAt > Date.now())
    )
      return;
    running.current = true;
    setPending(action.kind);
    setError('');
    setNotice('');
    setRefreshed(false);
    try {
      if (action.kind === 'connect' || action.kind === 'refresh') {
        const synchronize = () =>
          store.authorized((token) =>
            action.kind === 'connect'
              ? api.connect(token, action.country)
              : api.refresh(token),
          );
        const returnVisit =
          action.kind === 'refresh' ? action.returnVisit : undefined;
        const result = returnVisit
          ? await client.fetchQuery({
              queryKey: ['monetization-return', userId, returnVisit],
              staleTime: Infinity,
              gcTime: 60_000,
              retry: false,
              queryFn: async () => {
                try {
                  return { updated: await synchronize() } as const;
                } catch (failure) {
                  return { failure } as const;
                }
              },
            })
          : { updated: await synchronize() };
        if ('failure' in result) throw result.failure;
        const updated = result.updated;
        if (!isCurrent()) return;
        await client.cancelQueries({ queryKey: key, exact: true });
        if (!isCurrent()) return;
        client.setQueryData(key, updated);
        if (action.kind === 'refresh') {
          setRefreshed(updated.fresh);
        } else if (updated.actions.onboarding) {
          const link = await store.authorized((token) =>
            api.stripeLink(token, 'onboarding'),
          );
          if (isCurrent()) api.visitStripe(link);
        }
      } else {
        const link = await store.authorized((token) =>
          api.stripeLink(token, action.kind),
        );
        if (isCurrent()) api.visitStripe(link);
      }
    } catch (failure) {
      if (isCurrent()) {
        if (
          action.kind === 'refresh' &&
          failure instanceof ApiError &&
          failure.status === 429
        ) {
          const now = Date.now();
          const delay =
            failure.retryAfter && /^\d+$/.test(failure.retryAfter)
              ? Number(failure.retryAfter) * 1000
              : Date.parse(failure.retryAfter ?? '') - now;
          if (Number.isFinite(delay) && delay > 0) setRetryAt(now + delay);
          const current = await query.refetch();
          if (!isCurrent()) return;
          if (
            action.returnVisit &&
            current.isSuccess &&
            current.data.fresh &&
            current.data.status === 'READY'
          ) {
            setRefreshed(true);
          } else {
            setNotice(
              'Stripe status was checked recently. You can refresh again shortly.',
            );
          }
          return;
        }
        setError(monetizationError(failure));
        if (action.kind === 'connect' || action.kind === 'refresh') {
          void client.invalidateQueries({ queryKey: key, exact: true });
        }
      }
    } finally {
      running.current = false;
      if (isCurrent()) setPending(undefined);
    }
  }

  return {
    query,
    pending,
    error,
    notice,
    refreshed,
    refreshCoolingDown: retryAt > 0,
    run,
  };
}
