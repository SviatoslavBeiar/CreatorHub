import { requestImage } from './http-client';

export type ProfileImage = 'avatar' | 'cover';

const imagePath =
  /^\/api\/v1\/(users|creators)\/media\/[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;

export function readImageUrl(value: unknown, namespace: 'users' | 'creators') {
  return typeof value === 'string' &&
    value.startsWith(`/api/v1/${namespace}/`) &&
    imagePath.test(value)
    ? value
    : undefined;
}

export function profileImage(
  url: string,
  token: string | undefined,
  signal: AbortSignal,
) {
  if (!imagePath.test(url) || !url.startsWith('/api/'))
    throw new Error('Unexpected image URL.');
  const apiPath = url.slice(4) as `/${string}`;
  return requestImage(apiPath, {
    headers: token ? { Authorization: `Bearer ${token}` } : undefined,
    signal,
  });
}
