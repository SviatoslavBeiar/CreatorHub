import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';

import { useAuth } from '@/features/auth/auth-context';

import * as api from './profile-api';
import type { OwnProfile, ProfileImage, ProfilePatch } from './profile-model';

const publicKey = ['profile', 'public'] as const;
const searchKey = ['profile', 'search'] as const;
const privateKey = (userId?: string) => ['profile', 'own', userId] as const;

export function useOwnProfile() {
  const { state, store } = useAuth();
  const userId = state.status === 'authenticated' ? state.user.id : undefined;
  return useQuery({
    queryKey: privateKey(userId),
    enabled: Boolean(userId),
    queryFn: ({ signal }) =>
      store.authorized((token) => api.ownProfile(token, signal)),
  });
}

export function usePublicProfile(username: string) {
  const { state, store } = useAuth();
  const viewer = state.status === 'authenticated' ? state.user.id : null;
  return useQuery({
    queryKey: [...publicKey, viewer, username.toLowerCase()],
    gcTime: 0,
    enabled: state.status !== 'loading' && Boolean(username),
    queryFn: ({ signal }) =>
      viewer
        ? store.authorized((token) =>
            api.publicProfile(username, token, signal),
          )
        : api.publicProfile(username, undefined, signal),
  });
}

export function usePeopleSearch(query: string, page: number) {
  const { state, store } = useAuth();
  const viewer = state.status === 'authenticated' ? state.user.id : null;
  return useQuery({
    queryKey: [...searchKey, viewer, query, page],
    gcTime: 0,
    enabled:
      state.status !== 'loading' && query.length >= 2 && query.length <= 100,
    queryFn: ({ signal }) =>
      viewer
        ? store.authorized((token) =>
            api.searchPeople(query, page, token, signal),
          )
        : api.searchPeople(query, page, undefined, signal),
  });
}

export function useProfileEditor(userId: string) {
  const client = useQueryClient();
  const { store } = useAuth();
  return useMutation({
    mutationFn: (patch: ProfilePatch) =>
      store.authorized((token) => api.changeProfile(token, patch)),
    onSuccess: async (profile, patch) => {
      const state = store.snapshot();
      if (state.status !== 'authenticated' || state.user.id !== userId) return;
      client.setQueryData(privateKey(userId), profile);
      client.removeQueries({ queryKey: publicKey });
      client.removeQueries({ queryKey: searchKey });
      if (patch.username !== undefined || patch.displayName !== undefined) {
        await store
          .reconcile()
          .then((account) => {
            if (
              account.username !== profile.username ||
              account.displayName !== profile.displayName
            ) {
              return store.reconcile();
            }
          })
          .catch(() => undefined);
      }
    },
  });
}

export function useProfileImageEditor(userId: string, purpose: ProfileImage) {
  const client = useQueryClient();
  const { store } = useAuth();
  return useMutation({
    mutationFn: (file: File | null) =>
      store.authorized(async (token) => {
        if (file) return api.uploadImage(token, purpose, file);
        await api.removeImage(token, purpose);
        return undefined;
      }),
    onSuccess: async (url) => {
      const state = store.snapshot();
      if (state.status !== 'authenticated' || state.user.id !== userId) return;
      client.setQueryData<OwnProfile>(
        privateKey(userId),
        (profile) =>
          profile && {
            ...profile,
            [purpose === 'avatar' ? 'avatarUrl' : 'coverUrl']: url,
          },
      );
      client.removeQueries({ queryKey: publicKey });
      client.removeQueries({ queryKey: searchKey });
      void client.invalidateQueries({ queryKey: privateKey(userId) });
      if (purpose === 'avatar') {
        await store
          .reconcile()
          .then((account) => {
            if (account.avatarUrl !== url) return store.reconcile();
          })
          .catch(() => undefined);
      }
    },
  });
}
