import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';

import { useAuth } from '@/features/auth/auth-context';
import * as api from './post-api';
import type { PostStatus } from './post-model';

export const postReadKey = ['post', 'read'] as const;
export const postDetailKey = [...postReadKey, 'detail'] as const;
const workspaceKey = (userId?: string) =>
  ['post', 'workspace', userId] as const;
const detailKey = (userId: string | undefined, id: string) =>
  [...workspaceKey(userId), 'detail', id] as const;

function usePostIdentity() {
  const { state, store } = useAuth();
  return {
    state,
    store,
    viewer: state.status === 'authenticated' ? state.user.id : undefined,
    creator:
      state.status === 'authenticated' && state.user.roles.includes('CREATOR'),
  };
}

export function usePostWorkspace(page: number, status: PostStatus | '') {
  const { viewer, creator, store } = usePostIdentity();
  return useQuery({
    queryKey: [...workspaceKey(viewer), 'list', page, status],
    enabled: creator,
    gcTime: 0,
    queryFn: ({ signal }) =>
      store.authorized((token) => api.list(page, status, token, signal)),
  });
}

export function useOwnerPost(id: string) {
  const { viewer, creator, store } = usePostIdentity();
  return useQuery({
    queryKey: detailKey(viewer, id),
    enabled: creator && Boolean(id),
    gcTime: 0,
    queryFn: ({ signal }) =>
      store.authorized((token) => api.detail(id, token, signal)),
  });
}

export function useCreatorPosts(slug: string, page: number, tag = '') {
  const { state, viewer, store } = usePostIdentity();
  return useQuery({
    queryKey: [
      ...postReadKey,
      'timeline',
      slug.toLowerCase(),
      viewer,
      page,
      tag,
    ],
    enabled: state.status !== 'loading' && Boolean(slug),
    gcTime: 0,
    refetchOnWindowFocus: 'always',
    queryFn: ({ signal }) =>
      viewer
        ? store.authorized((token) =>
            api.timeline(slug, page, tag, token, signal),
          )
        : api.timeline(slug, page, tag, undefined, signal),
  });
}

export function usePublicPost(creatorSlug: string, slug: string) {
  const { state, viewer, store } = usePostIdentity();
  return useQuery<api.PublicPostDetail>({
    queryKey: [
      ...postDetailKey,
      creatorSlug.toLowerCase(),
      slug.toLowerCase(),
      viewer,
    ],
    enabled: state.status !== 'loading' && Boolean(creatorSlug && slug),
    gcTime: 0,
    refetchOnWindowFocus: 'always',
    refetchOnReconnect: 'always',
    refetchInterval: ({ state: query }) => {
      const audience = query.data?.audience;
      return viewer &&
        (audience === 'MEMBERS_ONLY' || audience === 'SELECTED_TIERS')
        ? 30_000
        : false;
    },
    queryFn: ({ signal }) =>
      viewer
        ? store.authorized((token) =>
            api.publicPost(creatorSlug, slug, token, signal),
          )
        : api.publicPost(creatorSlug, slug, undefined, signal),
  });
}

export function useFollowingFeed(page: number) {
  const { viewer, store } = usePostIdentity();
  return useQuery({
    queryKey: [...postReadKey, 'feed', viewer, page],
    enabled: Boolean(viewer),
    gcTime: 0,
    refetchOnWindowFocus: 'always',
    queryFn: ({ signal }) =>
      store.authorized((token) => api.feed(page, token, signal)),
  });
}

export function usePostWrite<Input>(
  operation: (
    token: string,
    input: Input,
  ) => Promise<api.OwnerPostDetail | undefined>,
) {
  const { viewer, store } = usePostIdentity();
  const client = useQueryClient();
  return useMutation({
    gcTime: 0,
    mutationFn: (input: Input) =>
      store.authorized((token) => operation(token, input)),
    onSuccess: async (post) => {
      const current = store.snapshot();
      if (
        current.status !== 'authenticated' ||
        current.user.id !== viewer ||
        !current.user.roles.includes('CREATOR')
      )
        return;
      if (post) client.setQueryData(detailKey(viewer, post.id), post);
      await Promise.all([
        client.invalidateQueries({
          queryKey: [...workspaceKey(viewer), 'list'],
        }),
        client.invalidateQueries({ queryKey: postReadKey }),
      ]);
    },
  });
}
