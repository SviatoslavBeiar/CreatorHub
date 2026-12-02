import { writeWithCsrf } from '@/features/auth/auth-api';
import { requestImage, requestJson } from '@/shared/api/http-client';
import { isInstant, isRecord } from '@/shared/api/response-values';

import {
  isProfileVisibility,
  isSocialPlatform,
  safeSocialUrl,
  type DiscoveryItem,
  type OwnProfile,
  type Profile,
  type ProfileImage,
  type ProfilePatch,
  type SocialLink,
} from './profile-model';

const users = '/v1/users';
const mediaPattern =
  /^\/api\/v1\/users\/media\/[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;

function mediaUrl(value: unknown) {
  return typeof value === 'string' && mediaPattern.test(value)
    ? value
    : undefined;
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

function readLinks(value: unknown) {
  if (!Array.isArray(value))
    throw new Error('Unexpected social links response.');
  const links: SocialLink[] = [];
  for (const link of value) {
    if (
      isRecord(link) &&
      isSocialPlatform(link.platform) &&
      typeof link.url === 'string'
    ) {
      const url = safeSocialUrl(link.url);
      if (url) links.push({ platform: link.platform, url });
    }
  }
  return links;
}

function readProfile(value: unknown): Profile {
  if (!isRecord(value)) throw new Error('Unexpected user profile response.');
  return {
    ...readDiscoveryItem(value),
    location: text(value.location),
    coverUrl: mediaUrl(value.coverUrl),
    socialLinks: readLinks(value.socialLinks),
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

export async function profileImage(
  url: string,
  token: string | undefined,
  signal: AbortSignal,
) {
  if (!mediaUrl(url)) throw new Error('Unexpected profile image URL.');
  return requestImage(`${users}/media/${url.split('/').at(-1)}`, {
    headers: bearer(token),
    signal,
  });
}

export async function deactivate(token: string, currentPassword: string) {
  await writeWithCsrf(`${users}/me/deactivate`, {
    token,
    payload: { currentPassword, confirmed: true },
  });
}
