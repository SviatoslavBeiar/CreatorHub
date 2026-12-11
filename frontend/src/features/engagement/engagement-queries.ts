import {
  useMutation,
  useQuery,
  useQueryClient,
  type QueryClient,
  type QueryFilters,
  type QueryKey,
} from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';

import { useAuth } from '@/features/auth/auth-context';
import { postReadKey } from '@/features/post/post-queries';
import { ApiError } from '@/shared/api/problem-details';
import * as api from './engagement-api';

const engagementKey = [...postReadKey, 'engagement'] as const;
const summaryKey = (viewer?: string) =>
  [...engagementKey, viewer, 'summary'] as const;
const discussionKey = (viewer: string | undefined, postId: string) =>
  [...engagementKey, viewer, 'discussion', postId] as const;
const bookmarksKey = (viewer?: string) =>
  [...engagementKey, viewer, 'bookmarks'] as const;

function useIdentity() {
  const { state, store } = useAuth();
  return {
    viewer: state.status === 'authenticated' ? state.user.id : undefined,
    state,
    store,
  };
}

export function useEngagement(postIds: string[]) {
  const { viewer, state, store } = useIdentity();
  const ids = [...new Set(postIds)].sort();
  return useQuery({
    queryKey: [...summaryKey(viewer), ids],
    enabled: state.status !== 'loading' && ids.length > 0,
    gcTime: 0,
    retry: false,
    refetchOnWindowFocus: 'always',
    queryFn: ({ signal }) =>
      Promise.all(
        Array.from({ length: Math.ceil(ids.length / 50) }, (_, index) => {
          const batch = ids.slice(index * 50, (index + 1) * 50);
          return viewer
            ? store.authorized((token) =>
                api.readEngagement(batch, signal, token),
              )
            : api.readEngagement(batch, signal);
        }),
      ).then((pages) => pages.flat()),
  });
}

export function useDiscussion(
  postId: string,
  page: number,
  sort: api.Sort,
  parentId?: string,
) {
  const { viewer, state, store } = useIdentity();
  return useQuery({
    queryKey: [...discussionKey(viewer, postId), parentId, sort, page],
    enabled: state.status !== 'loading',
    gcTime: 0,
    retry: false,
    refetchOnWindowFocus: 'always',
    refetchOnReconnect: 'always',
    refetchInterval: viewer ? 30_000 : false,
    queryFn: ({ signal }) =>
      viewer
        ? store.authorized((token) =>
            api.discussion(postId, page, sort, signal, token, parentId),
          )
        : api.discussion(postId, page, sort, signal, undefined, parentId),
  });
}

export function useBookmarks(page: number) {
  const { viewer, store } = useIdentity();
  return useQuery({
    queryKey: [...bookmarksKey(viewer), page],
    enabled: Boolean(viewer),
    gcTime: 0,
    retry: false,
    refetchOnWindowFocus: 'always',
    refetchOnReconnect: 'always',
    refetchInterval: 30_000,
    queryFn: ({ signal }) =>
      store.authorized((token) => api.bookmarks(page, signal, token)),
  });
}

export function isDiscussionDenied(error: unknown) {
  return error instanceof ApiError && [401, 403, 404].includes(error.status);
}

export function engagementError(error: unknown) {
  if (error instanceof ApiError) {
    if (error.status === 429)
      return 'Too many requests. Wait before trying again.';
    if (error.status === 409)
      return 'This discussion changed. Review the current version and try again.';
    if (error.status === 400) return 'Check the comment text and try again.';
    if (isDiscussionDenied(error)) return 'This action is unavailable.';
  }
  return 'Something went wrong. Try again.';
}

function retryDelay(error: unknown) {
  if (!(error instanceof ApiError) || error.status !== 429) return 0;
  const header = error.retryAfter ?? '';
  const delay = /^\d+$/.test(header)
    ? Number(header) * 1000
    : Date.parse(header) - Date.now();
  return Number.isFinite(delay) ? Math.max(1000, delay) : 30_000;
}

type Update<Input> = (
  client: QueryClient,
  viewer: string,
  input: Input,
) => void;

function useWrite<Input>(
  key: QueryKey,
  operation: (token: string, input: Input) => Promise<unknown>,
  refresh: (client: QueryClient, viewer: string) => Promise<unknown>,
  options?: {
    optimisticQueries?: (viewer: string) => QueryFilters;
    optimistic?: Update<Input>;
    rollback?: Update<Input>;
    recover?: (client: QueryClient, viewer: string) => void;
  },
) {
  const { viewer, store } = useIdentity();
  const client = useQueryClient();
  const [busy, setBusy] = useState(false);
  const [until, setUntil] = useState(0);
  const [error, setError] = useState('');
  const inFlight = useRef(false);
  const mutationKey = [...engagementKey, viewer, 'write', ...key];
  const stillViewer = (actor: string) => {
    const current = store.snapshot();
    return current.status === 'authenticated' && current.user.id === actor;
  };
  const mutation = useMutation({
    mutationKey,
    gcTime: 0,
    retry: false,
    onMutate: async ({ actor, input }: { actor: string; input: Input }) => {
      if (options?.optimisticQueries) {
        await client.cancelQueries(options.optimisticQueries(actor));
      }
      if (!stillViewer(actor)) throw new ApiError(401);
      options?.optimistic?.(client, actor, input);
    },
    mutationFn: ({ actor, input }: { actor: string; input: Input }) => {
      if (!stillViewer(actor)) throw new ApiError(401);
      return store.authorized((token) => operation(token, input));
    },
  });
  useEffect(() => {
    if (!until) return;
    const timer = window.setTimeout(
      () => setUntil(0),
      Math.min(2_147_483_647, Math.max(0, until - Date.now())),
    );
    return () => window.clearTimeout(timer);
  }, [until]);

  async function run(input: Input) {
    if (
      !viewer ||
      !stillViewer(viewer) ||
      inFlight.current ||
      until > Date.now() ||
      client.isMutating({ mutationKey, exact: true })
    )
      return false;
    inFlight.current = true;
    setBusy(true);
    setError('');
    try {
      await mutation.mutateAsync({ actor: viewer, input });
      if (stillViewer(viewer)) await refresh(client, viewer);
      return true;
    } catch (failure) {
      if (stillViewer(viewer)) {
        options?.rollback?.(client, viewer, input);
        const delay = retryDelay(failure);
        if (delay) setUntil(Date.now() + delay);
        if (isDiscussionDenied(failure)) options?.recover?.(client, viewer);
        setError(engagementError(failure));
      }
      throw failure;
    } finally {
      inFlight.current = false;
      setBusy(false);
    }
  }

  return { run, error, disabled: busy || until > 0 };
}

type Desired = { before: boolean; desired: boolean };

export function usePostReaction(
  postId: string,
  kind: 'like' | 'bookmark',
  recover?: () => void,
) {
  const summaries = (viewer: string): QueryFilters => ({
    queryKey: summaryKey(viewer),
    predicate(query) {
      const ids = query.queryKey.at(-1);
      return Array.isArray(ids) && ids.includes(postId);
    },
  });
  const update = (client: QueryClient, viewer: string, desired: boolean) => {
    client.setQueriesData<api.Engagement[]>(summaries(viewer), (summary) =>
      summary?.map((status) => {
        if (status.postId !== postId) return status;
        if (kind === 'bookmark') return { ...status, bookmarked: desired };
        if (status.liked === desired) return status;
        return {
          ...status,
          liked: desired,
          likeCount:
            status.likeCount === undefined
              ? undefined
              : Math.max(0, status.likeCount + (desired ? 1 : -1)),
        };
      }),
    );
  };
  return useWrite(
    [kind, postId],
    (token, input: Desired) =>
      api.postReaction(token, postId, kind, input.desired),
    (client, viewer) =>
      Promise.all([
        client.invalidateQueries(summaries(viewer)),
        ...(kind === 'bookmark'
          ? [client.invalidateQueries({ queryKey: bookmarksKey(viewer) })]
          : []),
      ]),
    {
      optimisticQueries: summaries,
      optimistic: (client, viewer, { desired }) =>
        update(client, viewer, desired),
      rollback: (client, viewer, { before }) => update(client, viewer, before),
      recover(client, viewer) {
        void client.resetQueries(summaries(viewer));
        recover?.();
      },
    },
  );
}

export function useDiscussionWrite<Input>(
  postId: string,
  key: string,
  operation: (token: string, input: Input) => Promise<unknown>,
  recover: () => void,
) {
  return useWrite(
    [postId, key],
    operation,
    (client, viewer) =>
      Promise.all([
        client.invalidateQueries({ queryKey: discussionKey(viewer, postId) }),
        client.invalidateQueries({ queryKey: summaryKey(viewer) }),
      ]),
    { recover },
  );
}

export function useCommentReaction(
  postId: string,
  commentId: string,
  recover: () => void,
) {
  const pages = (viewer: string): QueryFilters => ({
    queryKey: discussionKey(viewer, postId),
  });
  const update = (client: QueryClient, viewer: string, desired: boolean) => {
    const updateComment = (comment: api.Comment) =>
      comment.id !== commentId || comment.liked === desired
        ? comment
        : {
            ...comment,
            liked: desired,
            likeCount: Math.max(0, comment.likeCount + (desired ? 1 : -1)),
          };
    client.setQueriesData<api.DiscussionPage>(
      pages(viewer),
      (page) =>
        page && {
          ...page,
          items: page.items.map(updateComment),
          pinned: page.pinned && updateComment(page.pinned),
        },
    );
  };
  return useWrite(
    [postId, 'comment-like', commentId],
    (token, input: Desired) =>
      api.commentReaction(token, commentId, input.desired),
    (client, viewer) =>
      client.invalidateQueries({ queryKey: discussionKey(viewer, postId) }),
    {
      optimisticQueries: pages,
      optimistic: (client, viewer, { desired }) =>
        update(client, viewer, desired),
      rollback: (client, viewer, { before }) => update(client, viewer, before),
      recover,
    },
  );
}

export function useResetDiscussion(postId: string, recheckAccess: () => void) {
  const { viewer } = useIdentity();
  const client = useQueryClient();
  return () => {
    recheckAccess();
    void client.resetQueries({ queryKey: discussionKey(viewer, postId) });
  };
}
