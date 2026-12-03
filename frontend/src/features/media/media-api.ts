import { uploadWithCsrf, writeWithCsrf } from '@/features/auth/auth-api';
import { apiConfig } from '@/shared/api/config';
import { requestJson } from '@/shared/api/http-client';
import type { UploadOptions } from '@/shared/api/multipart-upload';
import { isInstant, isRecord } from '@/shared/api/response-values';

const library = '/v1/creators/me/media';
export const mediaCategories = ['IMAGE', 'VIDEO', 'AUDIO', 'DOCUMENT'] as const;
export type MediaCategory = (typeof mediaCategories)[number];
export const categoryLabels: Record<MediaCategory, string> = {
  IMAGE: 'Image',
  VIDEO: 'Video',
  AUDIO: 'Audio',
  DOCUMENT: 'Document',
};
export const mediaExtensions: Record<MediaCategory, string> = {
  IMAGE: '.jpg,.jpeg,.png,.webp',
  VIDEO: '.mp4,.webm',
  AUDIO: '.mp3,.wav,.ogg',
  DOCUMENT: '.pdf,.txt',
};
export type MediaFile = {
  id: string;
  category: MediaCategory;
  displayName: string;
  contentType: string;
  sizeBytes: number;
  width: number | null;
  height: number | null;
  hasThumbnail: boolean;
  createdAt: string;
  updatedAt: string;
};
export type MediaQuota = {
  usedBytes: number;
  reservedBytes: number;
  maximumBytes: number;
  availableBytes: number;
  limits: Record<MediaCategory, number>;
};
export type MediaPage = {
  items: MediaFile[];
  page: number;
  size: number;
  total: number;
};
export type Attachment = {
  id: string;
  media: MediaFile;
  caption: string;
  altText: string;
};
export type AttachmentInput = {
  mediaId: string;
  caption: string;
  altText: string;
};
export type DeliveryVariant = 'content' | 'thumbnail';
export type MediaSource =
  | { ownerMediaId: string }
  | { creatorSlug: string; postSlug: string; attachmentId: string };

function unexpected(): never {
  throw new Error('Unexpected media response.');
}

function count(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}

function dimension(value: unknown) {
  if (value === undefined || value === null) return null;
  return count(value) && value > 0 ? value : unexpected();
}

function text(value: unknown) {
  if (value === undefined || value === null) return '';
  return typeof value === 'string' ? value : unexpected();
}

export function isMediaCategory(value: unknown): value is MediaCategory {
  return mediaCategories.some((category) => category === value);
}

export function readMediaFile(value: unknown): MediaFile {
  if (
    !isRecord(value) ||
    typeof value.id !== 'string' ||
    typeof value.displayName !== 'string' ||
    typeof value.contentType !== 'string' ||
    !isMediaCategory(value.category) ||
    !count(value.sizeBytes) ||
    !isInstant(value.createdAt) ||
    !isInstant(value.updatedAt)
  )
    return unexpected();
  return {
    id: value.id,
    category: value.category,
    displayName: value.displayName,
    contentType: value.contentType,
    sizeBytes: value.sizeBytes,
    width: dimension(value.width),
    height: dimension(value.height),
    hasThumbnail: value.hasThumbnail === true,
    createdAt: value.createdAt,
    updatedAt: value.updatedAt,
  };
}

export function readAttachments(value: unknown): Attachment[] {
  if (value === undefined) return [];
  if (!Array.isArray(value) || value.length > 10) return unexpected();
  return value.map((attachment: unknown) => {
    if (!isRecord(attachment) || typeof attachment.id !== 'string')
      return unexpected();
    return {
      id: attachment.id,
      media: readMediaFile(attachment.media),
      caption: text(attachment.caption),
      altText: text(attachment.altText),
    };
  });
}

function read(path: `/${string}`, token?: string, signal?: AbortSignal) {
  return requestJson(path, {
    headers: token ? { Authorization: `Bearer ${token}` } : undefined,
    signal,
    redirect: 'error',
  });
}

export async function listMedia(
  token: string,
  page: number,
  category: MediaCategory | '',
  query: string,
  signal: AbortSignal,
): Promise<MediaPage> {
  const search = new URLSearchParams({ page: String(page) });
  if (category) search.set('category', category);
  if (query) search.set('q', query);
  const value = await read(`${library}?${search}`, token, signal);
  if (
    !isRecord(value) ||
    !Array.isArray(value.items) ||
    !count(value.page) ||
    !count(value.size) ||
    !count(value.total)
  )
    return unexpected();
  return {
    items: value.items.map(readMediaFile),
    page: value.page,
    size: value.size,
    total: value.total,
  };
}

export async function readQuota(
  token: string,
  signal: AbortSignal,
): Promise<MediaQuota> {
  const value = await read(`${library}/quota`, token, signal);
  if (
    !isRecord(value) ||
    !isRecord(value.limits) ||
    !count(value.usedBytes) ||
    !count(value.reservedBytes) ||
    !count(value.maximumBytes) ||
    !count(value.availableBytes)
  ) {
    return unexpected();
  }
  const { IMAGE, VIDEO, AUDIO, DOCUMENT } = value.limits;
  if (!count(IMAGE) || !count(VIDEO) || !count(AUDIO) || !count(DOCUMENT))
    return unexpected();
  return {
    usedBytes: value.usedBytes,
    reservedBytes: value.reservedBytes,
    maximumBytes: value.maximumBytes,
    availableBytes: value.availableBytes,
    limits: { IMAGE, VIDEO, AUDIO, DOCUMENT },
  };
}

export async function uploadMedia(
  token: string,
  category: MediaCategory,
  file: File,
  options: UploadOptions,
) {
  const data = new FormData();
  data.set('category', category);
  data.set('file', file);
  return readMediaFile(await uploadWithCsrf(library, data, token, options));
}

function mediaPath(id: string): `/${string}` {
  return `${library}/${encodeURIComponent(id)}`;
}

export async function renameMedia(
  token: string,
  asset: MediaFile,
  displayName: string,
) {
  return readMediaFile(
    await writeWithCsrf(mediaPath(asset.id), {
      token,
      method: 'PATCH',
      payload: { displayName, updatedAt: asset.updatedAt },
    }),
  );
}

export async function deleteMedia(token: string, id: string) {
  await writeWithCsrf(mediaPath(id), { token, method: 'DELETE' });
}

export async function replaceAttachments(
  token: string,
  postId: string,
  version: number,
  attachments: AttachmentInput[],
) {
  const result = await writeWithCsrf(
    `/v1/creators/me/posts/${encodeURIComponent(postId)}/attachments`,
    {
      token,
      method: 'PUT',
      payload: { version, attachments },
    },
  );
  if (
    !isRecord(result) ||
    !count(result.version) ||
    !Array.isArray(result.attachments)
  )
    return unexpected();
  return {
    version: result.version,
    attachments: readAttachments(result.attachments),
  };
}

export function mediaSourcePath(source: MediaSource): `/${string}` {
  if ('ownerMediaId' in source) return mediaPath(source.ownerMediaId);
  const creator = encodeURIComponent(source.creatorSlug);
  const post = encodeURIComponent(source.postSlug);
  const attachment = encodeURIComponent(source.attachmentId);
  return `/v1/creators/${creator}/posts/${post}/media/${attachment}`;
}

export async function requestMediaAccess(
  scope: `/${string}`,
  variant: DeliveryVariant,
  token?: string,
  signal?: AbortSignal,
) {
  const value = await read(
    `${scope}/access${variant === 'thumbnail' ? '?variant=thumbnail' : ''}`,
    token,
    signal,
  );
  const expected = `${apiConfig.basePath}${scope}/${variant}`;
  if (!isRecord(value) || value.url !== expected || !isInstant(value.expiresAt))
    return unexpected();
  return { url: expected, expiresAt: value.expiresAt };
}
