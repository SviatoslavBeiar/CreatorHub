import { isRecord } from '@/shared/api/response-values';

export const audiences = [
  'PUBLIC',
  'FOLLOWERS_ONLY',
  'MEMBERS_ONLY',
  'SELECTED_TIERS',
] as const;
export type Audience = (typeof audiences)[number];
export const statuses = [
  'DRAFT',
  'PUBLISHED',
  'UNPUBLISHED',
  'ARCHIVED',
] as const;
export type PostStatus = (typeof statuses)[number];

export const audienceLabels: Record<Audience, string> = {
  PUBLIC: 'Public',
  FOLLOWERS_ONLY: 'Followers only',
  MEMBERS_ONLY: 'Paid members',
  SELECTED_TIERS: 'Selected membership tiers',
};

export const statusLabels: Record<PostStatus, string> = {
  DRAFT: 'Draft',
  PUBLISHED: 'Published',
  UNPUBLISHED: 'Withdrawn',
  ARCHIVED: 'Archived',
};

export const documentLimits = {
  blocks: 100,
  characters: 40_000,
  requestBytes: 128 * 1024,
};

export type InlineSpan = {
  text: string;
  bold?: boolean;
  italic?: boolean;
  code?: boolean;
  href?: string;
};

export type PostBlock =
  | { type: 'paragraph'; spans: InlineSpan[] }
  | { type: 'quote'; spans: InlineSpan[] }
  | { type: 'heading'; level: 2 | 3; spans: InlineSpan[] }
  | { type: 'orderedList'; items: InlineSpan[][] }
  | { type: 'unorderedList'; items: InlineSpan[][] }
  | { type: 'codeBlock'; text: string };

export type PostInput = {
  title: string;
  slug?: string;
  teaser: string;
  audience: Audience;
  content: PostBlock[];
  tierIds: string[];
  tags: string[];
};

export function isAudience(value: unknown): value is Audience {
  return audiences.some((audience) => audience === value);
}

export function isPostStatus(value: unknown): value is PostStatus {
  return statuses.some((status) => status === value);
}

export function safePostLink(value: string) {
  const authority = /^https:\/\/([^/?#]+)/i.exec(value)?.[1];
  if (!authority || authority.includes('@') || /[\s\\]/u.test(value))
    return undefined;
  try {
    const url = new URL(value);
    if (
      url.protocol === 'https:' &&
      url.hostname &&
      !url.username &&
      !url.password
    ) {
      return url.href;
    }
  } catch {
    return undefined;
  }
}

export function isUnexpected(): never {
  throw new Error('Unexpected post response.');
}

function readSpans(value: unknown): InlineSpan[] {
  if (!Array.isArray(value)) return isUnexpected();
  return value.map((span: unknown) => {
    if (
      !isRecord(span) ||
      typeof span.text !== 'string' ||
      (span.bold !== undefined && typeof span.bold !== 'boolean') ||
      (span.italic !== undefined && typeof span.italic !== 'boolean') ||
      (span.code !== undefined && typeof span.code !== 'boolean') ||
      (span.href !== undefined && typeof span.href !== 'string')
    )
      return isUnexpected();
    return {
      text: span.text,
      ...(span.bold && { bold: true }),
      ...(span.italic && { italic: true }),
      ...(span.code && { code: true }),
      ...(span.href && safePostLink(span.href) ? { href: span.href } : {}),
    };
  });
}

export function readDocument(value: unknown): PostBlock[] {
  if (!Array.isArray(value) || value.length > documentLimits.blocks)
    return isUnexpected();
  return value.map((block: unknown) => {
    if (!isRecord(block)) return isUnexpected();
    switch (block.type) {
      case 'paragraph':
      case 'quote':
        return { type: block.type, spans: readSpans(block.spans) };
      case 'heading':
        if (block.level === 2 || block.level === 3) {
          return {
            type: block.type,
            level: block.level,
            spans: readSpans(block.spans),
          };
        }
        break;
      case 'orderedList':
      case 'unorderedList':
        if (Array.isArray(block.items)) {
          return { type: block.type, items: block.items.map(readSpans) };
        }
        break;
      case 'codeBlock':
        if (typeof block.text === 'string')
          return { type: block.type, text: block.text };
    }
    return isUnexpected();
  });
}

export function characterCount(value: string) {
  return [...value].length;
}

export function postLength(content: PostBlock[]) {
  return content.reduce((length, block) => {
    if (block.type === 'codeBlock') return length + characterCount(block.text);
    const spans = 'spans' in block ? block.spans : block.items.flat();
    return (
      length +
      spans.reduce((total, span) => total + characterCount(span.text), 0)
    );
  }, 0);
}

export function compactDocument(content: PostBlock[]): PostBlock[] {
  return content.flatMap<PostBlock>((block) => {
    if (block.type === 'codeBlock') return block.text.trim() ? [block] : [];
    if ('spans' in block) {
      const spans = block.spans.filter(({ text }) => text.length > 0);
      return spans.some(({ text }) => text.trim()) ? [{ ...block, spans }] : [];
    }
    const items = block.items
      .map((item) => item.filter(({ text }) => text.length > 0))
      .filter((item) => item.some(({ text }) => text.trim()));
    return items.length ? [{ ...block, items }] : [];
  });
}
