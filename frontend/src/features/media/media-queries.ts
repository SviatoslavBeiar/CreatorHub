import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';

import { useAuth } from '@/features/auth/auth-context';
import type { UploadOptions } from '@/shared/api/multipart-upload';

import {
  deleteMedia,
  listMedia,
  readQuota,
  renameMedia,
  uploadMedia,
  type MediaCategory,
  type MediaFile,
} from './media-api';

const libraryKey = (userId?: string) => ['media', 'library', userId] as const;

function useLibraryAccount() {
  const { state, store } = useAuth();
  return {
    store,
    userId:
      state.status === 'authenticated' && state.user.roles.includes('CREATOR')
        ? state.user.id
        : undefined,
  };
}

export function useMediaLibrary(
  page: number,
  category: MediaCategory | '',
  query: string,
) {
  const { store, userId } = useLibraryAccount();
  return useQuery({
    queryKey: [...libraryKey(userId), 'list', page, category, query],
    enabled: Boolean(userId),
    gcTime: 0,
    queryFn: ({ signal }) =>
      store.authorized((token) =>
        listMedia(token, page, category, query, signal),
      ),
  });
}

export function useMediaQuota() {
  const { store, userId } = useLibraryAccount();
  return useQuery({
    queryKey: [...libraryKey(userId), 'quota'],
    enabled: Boolean(userId),
    gcTime: 0,
    queryFn: ({ signal }) =>
      store.authorized((token) => readQuota(token, signal)),
  });
}

function useLibraryMutation<Input, Output>(
  operation: (token: string, input: Input) => Promise<Output>,
) {
  const { store, userId } = useLibraryAccount();
  const client = useQueryClient();
  return useMutation({
    gcTime: 0,
    mutationFn: (input: Input) =>
      store.authorized((token) => operation(token, input)),
    onSuccess: async () => {
      const current = store.snapshot();
      if (
        current.status === 'authenticated' &&
        current.user.id === userId &&
        current.user.roles.includes('CREATOR')
      ) {
        await client.invalidateQueries({ queryKey: libraryKey(userId) });
      }
    },
  });
}

export function useMediaUpload() {
  return useLibraryMutation(
    (
      token,
      input: {
        category: MediaCategory;
        file: File;
        options: UploadOptions;
      },
    ) => uploadMedia(token, input.category, input.file, input.options),
  );
}

export function useMediaRename() {
  return useLibraryMutation(
    (token, input: { file: MediaFile; displayName: string }) =>
      renameMedia(token, input.file, input.displayName),
  );
}

export function useMediaDelete() {
  return useLibraryMutation(deleteMedia);
}
