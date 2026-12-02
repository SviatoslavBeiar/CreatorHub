import { writeWithCsrf } from '@/features/auth/auth-api';
import { requestJson } from '@/shared/api/http-client';
import { readImageUrl } from '@/shared/api/profile-media';
import { isInstant, isRecord } from '@/shared/api/response-values';
import { readSocialLinks } from '@/shared/lib/social-links';

import {
  isProfileVisibility,
  type DiscoveryItem,
  type OwnProfile,
  type Profile,
  type ProfileImage,
  type ProfilePatch,
} from './profile-model';

const users = '/v1/users';
function mediaUrl(value: unknown) {
  return readImageUrl(value, 'users');
}

function text(value: unknown) {
  return typeof value === 'string' ? value : undefined;
}

function readDiscoveryItem(value: unknown): DiscoveryItem {
  if (
    !isRecord(value) ||
    typeof value.username !== 'string' ||
    typeof value.displayName !== 'string'
  ) {
    throw new Error('Unexpected user profile response.');
  }
  return {
    username: value.username,
    displayName: value.displayName,
    bio: text(value.bio),
    avatarUrl: mediaUrl(value.avatarUrl),
  };
}

function readProfile(value: unknown): Profile {
  if (!isRecord(value)) throw new Error('Unexpected user profile response.');
  return {
    ...readDiscoveryItem(value),
    location: text(value.location),
    coverUrl: mediaUrl(value.coverUrl),
    socialLinks: readSocialLinks(value.socialLinks),
  };
}

function readOwn(value: unknown): OwnProfile {
  if (
    !isRecord(value) ||
    typeof value.id !== 'string' ||
    typeof value.email !== 'string' ||
    !isProfileVisibility(value.visibility) ||
    !isInstant(value.createdAt) ||
    !isInstant(value.updatedAt)
  ) {
    throw new Error('Unexpected private profile response.');
  }
  return {
    ...readProfile(value),
    id: value.id,
    email: value.email,
    visibility: value.visibility,
    createdAt: value.createdAt,
    updatedAt: value.updatedAt,
  };
}

function bearer(token?: string) {
  return token ? { Authorization: `Bearer ${token}` } : undefined;
}

export async function ownProfile(token: string, signal?: AbortSignal) {
  return readOwn(
    await requestJson(`${users}/me`, { headers: bearer(token), signal }),
  );
}

export async function changeProfile(token: string, payload: ProfilePatch) {
  return readOwn(
    await writeWithCsrf(`${users}/me/profile`, {
      method: 'PATCH',
      token,
      payload,
    }),
  );
}

export async function publicProfile(
  username: string,
  token?: string,
  signal?: AbortSignal,
) {
  return readProfile(
    await requestJson(`${users}/by-username/${encodeURIComponent(username)}`, {
      headers: bearer(token),
      signal,
    }),
  );
}

function nonnegative(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}

export async function searchPeople(
  query: string,
  page: number,
  token?: string,
  signal?: AbortSignal,
) {
  const filters = new URLSearchParams({ q: query, page: String(page) });
  const value = await requestJson(`${users}/search?${filters}`, {
    headers: bearer(token),
    signal,
  });
  if (
    !isRecord(value) ||
    !Array.isArray(value.items) ||
    !nonnegative(value.page) ||
    !nonnegative(value.size) ||
    value.size < 1 ||
    !nonnegative(value.total)
  ) {
    throw new Error('Unexpected people search response.');
  }
  return {
    items: value.items.map(readDiscoveryItem),
    page: value.page,
    size: value.size,
    total: value.total,
  };
}

export async function uploadImage(
  token: string,
  purpose: ProfileImage,
  file: File,
) {
  const payload = new FormData();
  payload.set('file', file);
  const result = await writeWithCsrf(`${users}/me/${purpose}`, {
    token,
    payload,
  });
  const url = isRecord(result) ? mediaUrl(result.url) : undefined;
  if (!url) throw new Error('Unexpected image upload response.');
  return url;
}

export async function removeImage(token: string, purpose: ProfileImage) {
  await writeWithCsrf(`${users}/me/${purpose}`, { method: 'DELETE', token });
}

export async function deactivate(token: string, currentPassword: string) {
  await writeWithCsrf(`${users}/me/deactivate`, {
    token,
    payload: { currentPassword, confirmed: true },
  });
}
