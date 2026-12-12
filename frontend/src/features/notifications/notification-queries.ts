import {
  useIsMutating,
  useMutation,
  useQuery,
  useQueryClient,
} from '@tanstack/react-query';
import { useEffect, useState } from 'react';

import { useAuth } from '@/features/auth/auth-context';
import { ApiError } from '@/shared/api/problem-details';
import * as api from './notification-api';

const pollMs = 30_000;
const maxTimerMs = 2_147_483_647;
const viewerKey = (viewer?: string) => ['notifications', viewer] as const;
const inboxKey = (viewer?: string) => [...viewerKey(viewer), 'inbox'] as const;
const preferencesKey = (viewer?: string) =>
  [...viewerKey(viewer), 'preferences'] as const;

function useViewer() {
  const { state, store } = useAuth();
  return {
    viewer: state.status === 'authenticated' ? state.user.id : undefined,
    store,
  };
}

export function retryUntil(error: unknown, from: number) {
  if (!(error instanceof ApiError)) return 0;
  const header = error.retryAfter ?? '';
  if (/^\d+$/.test(header)) {
    const seconds = Number(header);
    return (
      from +
      Math.min(
        Number.isFinite(seconds) ? seconds * 1000 : maxTimerMs,
        maxTimerMs,
      )
    );
  }
  const date = Date.parse(header);
  if (Number.isFinite(date)) return Math.max(date, from);
  return error.status === 429 ? from + pollMs : 0;
}

type TimingState = { state: { error: unknown; errorUpdatedAt: number } };

function remaining({ state }: TimingState) {
  return Math.max(
    0,
    retryUntil(state.error, state.errorUpdatedAt) - Date.now(),
  );
}

function readTiming(poll: boolean) {
  return {
    gcTime: 0,
    retry: false,
    refetchIntervalInBackground: false,
    refetchOnWindowFocus: (query: TimingState) => remaining(query) === 0,
    refetchOnReconnect: (query: TimingState) => remaining(query) === 0,
    retryOnMount: false,
    refetchInterval: (query: TimingState) => {
      const delay = remaining(query);
      if (delay) return Math.min(maxTimerMs, Math.max(pollMs, delay));
      return poll ? (query.state.error ? pollMs * 2 : pollMs) : false;
    },
  };
}

export function useNotificationCount() {
  const { viewer, store } = useViewer();
  return useQuery({
    ...readTiming(true),
    queryKey: [...inboxKey(viewer), 'count'],
    enabled: Boolean(viewer),
    queryFn: ({ signal }) =>
      store.authorized((token) => api.unreadCount(token, signal)),
  });
}

export function useNotifications(
  filter: api.NotificationFilter,
  enabled = true,
) {
  const { viewer, store } = useViewer();
  return useQuery({
    ...readTiming(true),
    queryKey: [...inboxKey(viewer), 'page', filter],
    enabled: Boolean(viewer) && enabled,
    queryFn: ({ signal }) =>
      store.authorized((token) => api.listNotifications(filter, token, signal)),
  });
}

export function useNotificationPreferences() {
  const { viewer, store } = useViewer();
  return useQuery({
    ...readTiming(false),
    queryKey: preferencesKey(viewer),
    enabled: Boolean(viewer),
    queryFn: ({ signal }) =>
      store.authorized((token) => api.readPreferences(token, signal)),
  });
}

export function notificationError(error: unknown) {
  if (error instanceof ApiError) {
    if (error.status === 429)
      return 'Too many notification requests. Wait before trying again.';
    if (error.status === 404)
      return 'This notification is no longer available.';
    if (error.status === 401 || error.status === 403)
      return 'Please check your session and try again.';
  }
  return 'Notifications could not be updated. Try again.';
}

type NotificationWrite =
  | api.NotificationReadAction
  | { kind: 'preferences'; changes: api.NotificationPreference[] };

export function useNotificationWrites() {
  const { viewer, store } = useViewer();
  const client = useQueryClient();
  const mutationKey = [...viewerKey(viewer), 'write'];
  const busy = useIsMutating({ mutationKey, exact: true });
  const [until, setUntil] = useState(0);
  const [error, setError] = useState('');

  useEffect(() => {
    if (!until) return;
    const timer = window.setTimeout(
      () => setUntil(0),
      Math.min(maxTimerMs, Math.max(0, until - Date.now())),
    );
    return () => window.clearTimeout(timer);
  }, [until]);

  const mutation = useMutation({
    mutationKey,
    gcTime: 0,
    retry: false,
    mutationFn: (command: NotificationWrite) =>
      store.authorized((token) =>
        command.kind === 'preferences'
          ? api.savePreferences(command.changes, token)
          : api.changeReadState(command, token).then(() => undefined),
      ),
  });

  function isCurrentViewer() {
    const current = store.snapshot();
    return current.status === 'authenticated' && current.user.id === viewer;
  }

  async function run(command: NotificationWrite) {
    if (
      !viewer ||
      !isCurrentViewer() ||
      until > Date.now() ||
      client.isMutating({ mutationKey, exact: true })
    )
      return false;
    setError('');
    try {
      const result = await mutation.mutateAsync(command);
      if (!isCurrentViewer()) return false;
      if (command.kind === 'preferences' && result) {
        await client.cancelQueries({
          queryKey: preferencesKey(viewer),
          exact: true,
        });
        if (!isCurrentViewer()) return false;
        client.setQueryData(preferencesKey(viewer), result);
      } else {
        await client.invalidateQueries({
          queryKey: inboxKey(viewer),
          refetchType: 'none',
        });
        if (!isCurrentViewer()) return false;
        await client.refetchQueries({
          queryKey: inboxKey(viewer),
          type: 'active',
          predicate: (query) => remaining(query) === 0,
        });
      }
      return isCurrentViewer();
    } catch (failure) {
      if (isCurrentViewer()) {
        setError(notificationError(failure));
        setUntil(retryUntil(failure, Date.now()));
        if (failure instanceof ApiError && failure.status === 404) {
          await client.invalidateQueries({ queryKey: inboxKey(viewer) });
        }
      }
      return false;
    }
  }

  return { run, disabled: busy > 0 || until > 0, error };
}
