import { writeWithCsrf } from '@/features/auth/auth-api';
import { readAttachments, type Attachment } from '@/features/media/media-api';
import { requestJson } from '@/shared/api/http-client';
import { readImageUrl } from '@/shared/api/profile-media';
import { isInstant, isRecord } from '@/shared/api/response-values';

import {
  isAudience,
  isPostStatus,
  isUnexpected,
  readDocument,
  type Audience,
  type PostBlock,
  type PostInput,
  type PostStatus,
} from './post-model';

const root = '/v1/creators';
const workspace = '/v1/creators/me/posts';
export type LifecycleAction = 'publish' | 'unpublish' | 'archive';
export type Page<T> = { items: T[]; page: number; size: number; total: number };

export type OwnerPost = {
  id: string;
  title: string;
  slug: string;
  teaser: string;
  status: PostStatus;
  audience: Audience;
  tags: string[];
  updatedAt: string;
  firstPublishedAt: string | null;
  publishedAt: string | null;
  archivedAt: string | null;
  version: number;
};
export type OwnerPostDetail = OwnerPost & {
  content: PostBlock[];
  attachments: Attachment[];
  tierIds: string[];
  readiness: string[];
};
export type CreatorIdentity = {
  slug: string;
  displayName: string;
  avatarUrl?: string;
};
export type PublicPost = {
  id: string;
  title: string;
  slug: string;
  teaser: string;
  audience: Audience;
  tags: string[];
  publishedAt: string;
  creator: CreatorIdentity;
  access: 'FULL_ACCESS' | 'LOCKED';
  following: boolean;
  requiredTiers: { id: string; name: string }[];
};
export type PublicPostDetail = PublicPost &
  (
    | { access: 'FULL_ACCESS'; content: PostBlock[]; attachments: Attachment[] }
    | { access: 'LOCKED' }
  );

function int(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}
function strings(value: unknown): value is string[] {
  return (
    Array.isArray(value) && value.every((item) => typeof item === 'string')
  );
}
function nullableInstant(value: unknown) {
  if (value === undefined || value === null) return null;
  return isInstant(value) ? value : isUnexpected();
}

function readPost(value: unknown) {
  if (
    !isRecord(value) ||
    typeof value.id !== 'string' ||
    typeof value.title !== 'string' ||
    typeof value.slug !== 'string' ||
    !(
      value.teaser === null ||
      value.teaser === undefined ||
      typeof value.teaser === 'string'
    ) ||
    !isAudience(value.audience) ||
    !strings(value.tags)
  )
    return isUnexpected();
  return {
    id: value.id,
    title: value.title,
    slug: value.slug,
    teaser: value.teaser ?? '',
    audience: value.audience,
    tags: value.tags,
  };
}

function readOwned(value: unknown): OwnerPost {
  if (
    !isRecord(value) ||
    !isPostStatus(value.status) ||
    !int(value.version) ||
    !isInstant(value.updatedAt)
  ) {
    return isUnexpected();
  }
  return {
    ...readPost(value),
    status: value.status,
    updatedAt: value.updatedAt,
    firstPublishedAt: nullableInstant(value.firstPublishedAt),
    publishedAt: nullableInstant(value.publishedAt),
    archivedAt: nullableInstant(value.archivedAt),
    version: value.version,
  };
}

function readOwnedDetail(value: unknown): OwnerPostDetail {
  if (!isRecord(value) || !strings(value.tierIds) || !strings(value.readiness))
    return isUnexpected();
  return {
    ...readOwned(value),
    content: readDocument(value.content),
    attachments: readAttachments(value.attachments),
    tierIds: value.tierIds,
    readiness: value.readiness,
  };
}

function readRequiredTiers(value: unknown) {
  if (value === undefined) return [];
  if (!Array.isArray(value)) return isUnexpected();
  return value.map((tier: unknown) => {
    if (
      !isRecord(tier) ||
      typeof tier.id !== 'string' ||
      typeof tier.name !== 'string'
    )
      return isUnexpected();
    return { id: tier.id, name: tier.name };
  });
}

function readPublic(value: unknown): PublicPost {
  if (
    !isRecord(value) ||
    !isRecord(value.creator) ||
    typeof value.creator.slug !== 'string' ||
    typeof value.creator.displayName !== 'string' ||
    (value.access !== 'FULL_ACCESS' && value.access !== 'LOCKED') ||
    typeof value.following !== 'boolean' ||
    !isInstant(value.publishedAt)
  )
    return isUnexpected();
  return {
    ...readPost(value),
    access: value.access,
    following: value.following,
    publishedAt: value.publishedAt,
    requiredTiers:
      value.audience === 'SELECTED_TIERS'
        ? readRequiredTiers(value.requiredTiers)
        : [],
    creator: {
      slug: value.creator.slug,
      displayName: value.creator.displayName,
      avatarUrl: readImageUrl(value.creator.avatarUrl, 'creators'),
    },
  };
}

function readPage<T>(value: unknown, read: (item: unknown) => T): Page<T> {
  if (
    !isRecord(value) ||
    !Array.isArray(value.items) ||
    !int(value.page) ||
    !int(value.size) ||
    !int(value.total)
  ) {
    return isUnexpected();
  }
  return {
    items: value.items.map(read),
    page: value.page,
    size: value.size,
    total: value.total,
  };
}

function read(path: `/${string}`, token?: string, signal?: AbortSignal) {
  return requestJson(path, {
    headers: token ? { Authorization: `Bearer ${token}` } : undefined,
    signal,
  });
}

function timelinePath(slug: string): `/${string}` {
  return `${root}/${encodeURIComponent(slug)}/posts`;
}

function ownedPath(id: string): `/${string}` {
  return `${workspace}/${encodeURIComponent(id)}`;
}

function pageSearch(page: number, filters: Record<string, string> = {}) {
  return new URLSearchParams({ page: String(page), ...filters });
}

export async function list(
  page: number,
  status: PostStatus | '',
  token: string,
  signal?: AbortSignal,
) {
  const query = pageSearch(page, status ? { status } : {});
  return readPage(
    await read(`${workspace}?${query}`, token, signal),
    readOwned,
  );
}

export async function detail(id: string, token: string, signal?: AbortSignal) {
  return readOwnedDetail(await read(ownedPath(id), token, signal));
}

export async function save(
  token: string,
  input: Partial<PostInput>,
  post?: Pick<OwnerPost, 'id' | 'version'>,
) {
  return readOwnedDetail(
    await writeWithCsrf(post ? ownedPath(post.id) : workspace, {
      method: post ? 'PATCH' : 'POST',
      payload: post ? { ...input, version: post.version } : input,
      token,
    }),
  );
}

export async function lifecycle(
  token: string,
  post: Pick<OwnerPost, 'id' | 'version'>,
  action: LifecycleAction,
) {
  return readOwnedDetail(
    await writeWithCsrf(
      `${ownedPath(post.id)}/${action}?version=${post.version}`,
      { token },
    ),
  );
}

export function remove(token: string, post: Pick<OwnerPost, 'id' | 'version'>) {
  return writeWithCsrf(`${ownedPath(post.id)}?version=${post.version}`, {
    token,
    method: 'DELETE',
  });
}

export async function timeline(
  slug: string,
  page: number,
  tag: string,
  token?: string,
  signal?: AbortSignal,
) {
  const query = pageSearch(page, tag ? { tag } : {});
  return readPage(
    await read(`${timelinePath(slug)}?${query}`, token, signal),
    readPublic,
  );
}

export async function publicPost(
  creatorSlug: string,
  postSlug: string,
  token?: string,
  signal?: AbortSignal,
): Promise<PublicPostDetail> {
  const value = await read(
    `${timelinePath(creatorSlug)}/${encodeURIComponent(postSlug)}`,
    token,
    signal,
  );
  const summary = readPublic(value);
  if (summary.access === 'LOCKED') return { ...summary, access: 'LOCKED' };
  if (!isRecord(value)) return isUnexpected();
  return {
    ...summary,
    access: 'FULL_ACCESS',
    content: readDocument(value.content),
    attachments: readAttachments(value.attachments),
  };
}

export async function feed(page: number, token: string, signal?: AbortSignal) {
  return readPage(
    await read(`/v1/feed/following?${pageSearch(page)}`, token, signal),
    readPublic,
  );
}
