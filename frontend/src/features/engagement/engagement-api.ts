import { writeWithCsrf } from '@/features/auth/auth-api';
import type { CreatorIdentity, Page } from '@/features/post/post-api';
import {
  isAudience,
  isUnexpected,
  type Audience,
} from '@/features/post/post-model';
import { requestJson } from '@/shared/api/http-client';
import { readImageUrl } from '@/shared/api/profile-media';
import { isInstant, isRecord } from '@/shared/api/response-values';

export type Engagement = {
  postId: string;
  liked: boolean;
  bookmarked: boolean;
  likeCount?: number;
  commentCount?: number;
};

export type Comment = {
  id: string;
  parentId: string | null;
  body: string | null;
  status: 'VISIBLE' | 'HIDDEN' | 'DELETED';
  author: { displayName: string; avatarUrl?: string };
  createdAt: string;
  editedAt: string | null;
  version: number;
  likeCount: number;
  liked: boolean;
  replyCount: number;
  canEdit: boolean;
  canDelete: boolean;
  canReply: boolean;
  canHide: boolean;
  canRestore: boolean;
  canPin: boolean;
  pinned: boolean;
};

export type DiscussionPage = Page<Comment> & { pinned: Comment | null };
export const sorts = {
  NEWEST: 'Newest',
  OLDEST: 'Oldest',
  MOST_LIKED: 'Most liked',
} as const;
export type Sort = keyof typeof sorts;
export type SavedPost = {
  id: string;
  slug: string;
  title: string;
  teaser: string;
  audience: Audience;
  publishedAt: string;
  creator: CreatorIdentity;
  fullAccess: boolean;
};
export type Bookmark = {
  postId: string;
  savedAt: string;
  post: SavedPost | null;
};

const posts = '/v1/posts';
const comments = '/v1/comments';
const ownPosts = '/v1/creators/me/posts';
const id = encodeURIComponent;

function requiredCount(value: unknown): number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0
    ? value
    : isUnexpected();
}

function optionalCount(value: unknown) {
  return value == null ? undefined : requiredCount(value);
}

function string(value: unknown): string {
  return typeof value === 'string' ? value : isUnexpected();
}

function bool(value: unknown): boolean {
  return typeof value === 'boolean' ? value : isUnexpected();
}

function instant(value: unknown): string {
  return isInstant(value) ? value : isUnexpected();
}

function readPage<T>(value: unknown, item: (entry: unknown) => T): Page<T> {
  if (!isRecord(value) || !Array.isArray(value.items)) return isUnexpected();
  return {
    items: value.items.map(item),
    page: requiredCount(value.page),
    size: requiredCount(value.size),
    total: requiredCount(value.total),
  };
}

function parseEngagement(value: unknown): Engagement {
  if (!isRecord(value)) return isUnexpected();
  return {
    postId: string(value.postId),
    liked: bool(value.liked),
    bookmarked: bool(value.bookmarked),
    likeCount: optionalCount(value.likeCount),
    commentCount: optionalCount(value.commentCount),
  };
}

function readComment(value: unknown): Comment {
  if (
    !isRecord(value) ||
    !['VISIBLE', 'HIDDEN', 'DELETED'].some((status) => value.status === status)
  )
    return isUnexpected();
  const { status } = value;
  if (status !== 'VISIBLE' && status !== 'HIDDEN' && status !== 'DELETED')
    return isUnexpected();
  const author = isRecord(value.author) ? value.author : {};
  return {
    id: string(value.id),
    parentId: value.parentId == null ? null : string(value.parentId),
    body: status === 'VISIBLE' ? string(value.body) : null,
    status,
    author: {
      displayName:
        typeof author.displayName === 'string'
          ? author.displayName
          : 'Community member',
      avatarUrl: readImageUrl(author.avatarUrl, 'users'),
    },
    createdAt: instant(value.createdAt),
    editedAt: value.editedAt == null ? null : instant(value.editedAt),
    version: requiredCount(value.version),
    likeCount: optionalCount(value.likeCount) ?? 0,
    liked: bool(value.liked),
    replyCount: optionalCount(value.replyCount) ?? 0,
    canEdit: bool(value.canEdit),
    canDelete: bool(value.canDelete),
    canReply: bool(value.canReply),
    canHide: bool(value.canHide),
    canRestore: bool(value.canRestore),
    canPin: bool(value.canPin),
    pinned: bool(value.pinned),
  };
}

function readSaved(value: unknown): SavedPost {
  if (
    !isRecord(value) ||
    !isRecord(value.creator) ||
    !isAudience(value.audience)
  )
    return isUnexpected();
  return {
    id: string(value.id),
    slug: string(value.slug),
    title: string(value.title),
    teaser: value.teaser == null ? '' : string(value.teaser),
    audience: value.audience,
    publishedAt: instant(value.publishedAt),
    fullAccess: bool(value.fullAccess),
    creator: {
      slug: string(value.creator.slug),
      displayName: string(value.creator.displayName),
      avatarUrl: readImageUrl(value.creator.avatarUrl, 'creators'),
    },
  };
}

function readBookmark(value: unknown): Bookmark {
  if (!isRecord(value)) return isUnexpected();
  return {
    postId: string(value.postId),
    savedAt: instant(value.savedAt),
    post: value.post == null ? null : readSaved(value.post),
  };
}

function get(path: `/${string}`, signal: AbortSignal, token?: string) {
  return requestJson(path, {
    signal,
    headers: token ? { Authorization: `Bearer ${token}` } : undefined,
  });
}

export async function readEngagement(
  postIds: string[],
  signal: AbortSignal,
  token?: string,
) {
  const query = new URLSearchParams();
  for (const postId of postIds) query.append('postId', postId);
  const result = await get(`${posts}/engagement?${query}`, signal, token);
  return Array.isArray(result) ? result.map(parseEngagement) : isUnexpected();
}

export async function discussion(
  postId: string,
  page: number,
  sort: Sort,
  signal: AbortSignal,
  token?: string,
  parentId?: string,
): Promise<DiscussionPage> {
  const path = `${posts}/${id(postId)}/comments` as const;
  const query = new URLSearchParams({ page: String(page), sort });
  const result = await get(
    parentId ? `${path}/${id(parentId)}/replies?${query}` : `${path}?${query}`,
    signal,
    token,
  );
  if (!isRecord(result)) return isUnexpected();
  return {
    ...readPage(result, readComment),
    pinned: result.pinned == null ? null : readComment(result.pinned),
  };
}

export async function bookmarks(
  page: number,
  signal: AbortSignal,
  token: string,
) {
  return readPage(
    await get(`/v1/users/me/bookmarks?page=${page}`, signal, token),
    readBookmark,
  );
}

export function writeComment(
  token: string,
  postId: string,
  input:
    | { id: string; body: string; parentId?: string }
    | { id: string; body: string; version: number },
) {
  return 'version' in input
    ? writeWithCsrf(`${comments}/${id(input.id)}`, {
        token,
        method: 'PATCH',
        payload: { body: input.body, version: input.version },
      })
    : writeWithCsrf(`${posts}/${id(postId)}/comments`, {
        token,
        payload: input,
      });
}

export function removeComment(token: string, commentId: string) {
  return writeWithCsrf(`${comments}/${id(commentId)}`, {
    token,
    method: 'DELETE',
  });
}

export function postReaction(
  token: string,
  postId: string,
  kind: 'like' | 'bookmark',
  desired: boolean,
) {
  return writeWithCsrf(`${posts}/${id(postId)}/${kind}`, {
    token,
    method: desired ? 'PUT' : 'DELETE',
  });
}

export function commentReaction(
  token: string,
  commentId: string,
  desired: boolean,
) {
  return writeWithCsrf(`${comments}/${id(commentId)}/like`, {
    token,
    method: desired ? 'PUT' : 'DELETE',
  });
}

export function moderate(
  token: string,
  postId: string,
  commentId: string,
  action: 'hide' | 'restore' | 'pin' | 'unpin',
) {
  const postPath = `${ownPosts}/${id(postId)}` as const;
  if (action === 'pin' || action === 'unpin') {
    return writeWithCsrf(
      `${postPath}/pinned-comment`,
      action === 'pin'
        ? { token, method: 'PUT', payload: { commentId } }
        : { token, method: 'DELETE' },
    );
  }
  return writeWithCsrf(`${postPath}/comments/${id(commentId)}/${action}`, {
    token,
  });
}
