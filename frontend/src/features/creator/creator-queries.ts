import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';

import { useAuth } from '@/features/auth/auth-context';
import { publicMembershipKey } from '@/features/membership/membership-queries';
import { postReadKey } from '@/features/post/post-queries';
import type { ProfileImage } from '@/shared/api/profile-media';

import * as api from './creator-api';
import type { CreatorFilters, CreatorPatch, OwnerCreator } from './creator-api';

const publicKey = ['creator', 'public'] as const;
const discoveryKey = ['creator', 'discovery'] as const;
const followingKey = ['creator', 'following'] as const;
const ownerKey = (userId?: string) => ['creator', 'owner', userId] as const;
const overviewKey = (userId?: string) =>
  ['creator', 'overview', userId] as const;

export function useCreatorCategories() {
  return useQuery({
    queryKey: ['creator', 'categories'],
    staleTime: 300_000,
    queryFn: ({ signal }) => api.categories(signal),
  });
}

export function useCreatorEligibility(enabled = true) {
  const { state, store } = useAuth();
  const userId = state.status === 'authenticated' ? state.user.id : undefined;
  return useQuery({
    queryKey: ['creator', 'eligibility', userId],
    enabled: enabled && Boolean(userId),
    queryFn: ({ signal }) =>
      store.authorized((token) => api.onboardingStatus(token, signal)),
  });
}

export function useOwnCreator(enabled = true) {
  const { state, store } = useAuth();
  const userId = state.status === 'authenticated' ? state.user.id : undefined;
  const creator =
    state.status === 'authenticated' && state.user.roles.includes('CREATOR');
  return useQuery({
    queryKey: ownerKey(userId),
    enabled: enabled && creator,
    queryFn: ({ signal }) =>
      store.authorized((token) => api.owner(token, signal)),
  });
}

export function useCreatorOverview() {
  const { state, store } = useAuth();
  const userId = state.status === 'authenticated' ? state.user.id : undefined;
  return useQuery({
    queryKey: overviewKey(userId),
    enabled: Boolean(userId),
    queryFn: ({ signal }) =>
      store.authorized((token) => api.overview(token, signal)),
  });
}

export function usePublicCreator(slug: string) {
  const { state, store } = useAuth();
  const viewer = state.status === 'authenticated' ? state.user.id : undefined;
  return useQuery({
    queryKey: [...publicKey, viewer, slug.toLowerCase()],
    enabled: state.status !== 'loading' && Boolean(slug),
    gcTime: 0,
    queryFn: ({ signal }) =>
      viewer
        ? store.authorized((token) => api.creator(slug, token, signal))
        : api.creator(slug, undefined, signal),
  });
}

export function useCreatorDiscovery(filters: CreatorFilters) {
  return useQuery({
    queryKey: [...discoveryKey, filters],
    enabled: !filters.q || (filters.q.length >= 2 && filters.q.length <= 100),
    gcTime: 0,
    queryFn: ({ signal }) => api.discover(filters, signal),
  });
}

export function useFollowing(page: number) {
  const { state, store } = useAuth();
  const viewer = state.status === 'authenticated' ? state.user.id : undefined;
  return useQuery({
    queryKey: [...followingKey, viewer, page],
    enabled: Boolean(viewer),
    gcTime: 0,
    queryFn: ({ signal }) =>
      store.authorized((token) => api.following(token, page, signal)),
  });
}

function useOwnedCreatorUpdate<Input>(
  operation: (token: string, input: Input) => Promise<OwnerCreator>,
) {
  const { state, store } = useAuth();
  const userId = state.status === 'authenticated' ? state.user.id : undefined;
  const client = useQueryClient();
  return useMutation({
    mutationFn: (input: Input) =>
      store.authorized((token) => operation(token, input)),
    onSuccess: async (creator) => {
      const current = store.snapshot();
      if (current.status !== 'authenticated' || current.user.id !== userId)
        return;
      client.setQueryData(ownerKey(userId), creator);
      client.setQueryData(overviewKey(userId), {
        publicationStatus: creator.publicationStatus,
        publishedAt: creator.publishedAt,
        followerCount: creator.followerCount,
        missingFields: creator.missingFields,
      });
      await Promise.all([
        client.invalidateQueries({ queryKey: publicKey }),
        client.invalidateQueries({ queryKey: discoveryKey }),
        client.invalidateQueries({ queryKey: followingKey }),
        client.invalidateQueries({ queryKey: publicMembershipKey }),
        client.resetQueries({ queryKey: postReadKey }),
        client.invalidateQueries({ queryKey: ownerKey(userId) }),
      ]);
    },
  });
}

export function useEditCreator() {
  return useOwnedCreatorUpdate<CreatorPatch>(api.edit);
}

export function useCreatorPublication() {
  return useOwnedCreatorUpdate(api.publication);
}

export function useCreatorImageEditor(purpose: ProfileImage) {
  const { state, store } = useAuth();
  const userId = state.status === 'authenticated' ? state.user.id : undefined;
  const client = useQueryClient();
  return useMutation({
    mutationFn: (file: File | null) =>
      store.authorized((token) => api.image(token, purpose, file)),
    onSuccess: (url) => {
      const current = store.snapshot();
      if (current.status !== 'authenticated' || current.user.id !== userId)
        return;
      client.setQueryData<OwnerCreator>(
        ownerKey(userId),
        (creator) =>
          creator && {
            ...creator,
            [purpose === 'avatar' ? 'avatarUrl' : 'coverUrl']: url,
          },
      );
      void client.invalidateQueries({ queryKey: ownerKey(userId) });
      void client.invalidateQueries({ queryKey: publicKey });
      void client.invalidateQueries({ queryKey: discoveryKey });
      void client.invalidateQueries({ queryKey: followingKey });
      void client.invalidateQueries({ queryKey: postReadKey });
    },
  });
}

export function useFollowCreator(slug: string) {
  const { store } = useAuth();
  const client = useQueryClient();
  return useMutation({
    mutationFn: (value: boolean) =>
      store.authorized((token) => api.follow(token, slug, value)),
    onSuccess: async (_, following) => {
      await Promise.all([
        client.invalidateQueries({ queryKey: publicKey }),
        client.invalidateQueries({ queryKey: discoveryKey }),
        client.invalidateQueries({ queryKey: followingKey }),
        client.invalidateQueries({ queryKey: ['creator', 'overview'] }),
        following
          ? client.invalidateQueries({ queryKey: postReadKey })
          : client.resetQueries({ queryKey: postReadKey }),
      ]);
    },
  });
}
