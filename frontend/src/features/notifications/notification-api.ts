import { writeWithCsrf } from '@/features/auth/auth-api';
import { requestJson } from '@/shared/api/http-client';
import { isInstant, isRecord } from '@/shared/api/response-values';

const inbox = '/v1/users/me/notifications';
const preferences = '/v1/users/me/notification-preferences';

export const categoryLabels = {
  COMMUNITY: 'Community',
  CONTENT: 'Content',
  MEMBERSHIP: 'Membership',
  BILLING: 'Billing',
  ACCOUNT: 'Account',
} as const;

export const notificationKinds = {
  FOLLOW_CREATED: ['COMMUNITY', 'New followers'],
  COMMENT_CREATED: ['COMMUNITY', 'New comments'],
  COMMENT_REPLY_CREATED: ['COMMUNITY', 'Replies'],
  POST_LIKED: ['COMMUNITY', 'Post likes'],
  COMMENT_LIKED: ['COMMUNITY', 'Comment likes'],
  POST_PUBLISHED: ['CONTENT', 'New publications'],
  MEMBERSHIP_STARTED: ['MEMBERSHIP', 'New paid members'],
  MEMBERSHIP_RENEWED: ['MEMBERSHIP', 'Membership renewals'],
  MEMBERSHIP_CANCELLATION_SCHEDULED: ['MEMBERSHIP', 'Scheduled cancellations'],
  MEMBERSHIP_RESUMED: ['MEMBERSHIP', 'Resumed memberships'],
  MEMBERSHIP_ENDED: ['MEMBERSHIP', 'Ended memberships'],
  PAYMENT_SUCCEEDED: ['BILLING', 'Successful payments'],
  PAYMENT_FAILED: ['BILLING', 'Failed payments'],
  PAYMENT_RECOVERED: ['BILLING', 'Recovered payments'],
  CONNECT_ACCOUNT_READY: ['ACCOUNT', 'Monetization ready'],
  CONNECT_ACCOUNT_RESTRICTED: ['ACCOUNT', 'Monetization restrictions'],
  ACCOUNT_RESTRICTED: ['ACCOUNT', 'Account restrictions'],
  ACCOUNT_RESTORED: ['ACCOUNT', 'Account restored'],
  REPORT_RESOLVED: ['ACCOUNT', 'Reports resolved'],
  REPORT_DISMISSED: ['ACCOUNT', 'Reports dismissed'],
  PLATFORM_CONTENT_HIDDEN: ['CONTENT', 'Content hidden by moderation'],
  PLATFORM_CONTENT_RESTORED: ['CONTENT', 'Content restored by moderation'],
} as const;

export type NotificationCategory = keyof typeof categoryLabels;
export type NotificationKind = keyof typeof notificationKinds;
export type NotificationChannel = 'IN_APP' | 'EMAIL';

export interface NotificationItem {
  id: string;
  kind: NotificationKind;
  category: NotificationCategory;
  message: string;
  targetPath: string | null;
  createdAt: string;
  readAt: string | null;
}

export interface NotificationPage {
  items: NotificationItem[];
  page: number;
  size: number;
  total: number;
}

export interface NotificationFilter {
  page: number;
  size: number;
  unread: boolean;
  category?: NotificationCategory;
}

export interface NotificationPreference {
  kind: NotificationKind;
  channel: NotificationChannel;
  enabled: boolean;
}

export type NotificationReadAction =
  { kind: 'all' } | { kind: 'read' | 'unread'; id: string };

export function isNotificationCategory(
  value: unknown,
): value is NotificationCategory {
  return typeof value === 'string' && Object.hasOwn(categoryLabels, value);
}

function isKind(value: unknown): value is NotificationKind {
  return typeof value === 'string' && Object.hasOwn(notificationKinds, value);
}

const uuid = '[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}';
const identifier = new RegExp(`^${uuid}$`, 'i');
const membershipDetail = new RegExp(`^/settings/memberships/${uuid}$`, 'i');
const creator = /^\/c\/[a-z0-9][a-z0-9-]{0,62}[a-z0-9]$/;
const post =
  /^\/c\/[a-z0-9][a-z0-9-]{0,62}[a-z0-9]\/posts\/[a-z0-9][a-z0-9-]{0,78}[a-z0-9](?:#post-discussion)?$/;
const trustedPages = new Set([
  '/settings/memberships',
  '/settings/payments',
  '/settings/account',
  '/settings/security',
  '/reports',
  '/studio/monetization',
]);

export function safeNotificationTarget(value: unknown): string | null {
  if (typeof value !== 'string' || value.length > 200 || /[\s\\%]/.test(value))
    return null;
  return trustedPages.has(value) ||
    membershipDetail.test(value) ||
    creator.test(value) ||
    post.test(value)
    ? value
    : null;
}

function isCount(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}

function invalidResponse(): never {
  throw new Error('Unexpected notification response.');
}

function parseNotification(value: unknown): NotificationItem {
  if (!isRecord(value)) return invalidResponse();
  const { id, kind, category, message, targetPath, createdAt, readAt } = value;
  if (
    typeof id !== 'string' ||
    !identifier.test(id) ||
    !isKind(kind) ||
    !isNotificationCategory(category) ||
    typeof message !== 'string' ||
    !message.trim() ||
    message.length > 500 ||
    !isInstant(createdAt) ||
    (readAt != null && !isInstant(readAt))
  )
    return invalidResponse();
  return {
    id,
    kind,
    category,
    message,
    targetPath:
      kind === 'PLATFORM_CONTENT_HIDDEN' || kind === 'PLATFORM_CONTENT_RESTORED'
        ? null
        : safeNotificationTarget(targetPath),
    createdAt,
    readAt: readAt ?? null,
  };
}

function parsePreferences(value: unknown): NotificationPreference[] {
  if (!Array.isArray(value)) return invalidResponse();
  return value.map((entry) => {
    if (!isRecord(entry)) return invalidResponse();
    const { kind, channel, enabled } = entry;
    if (
      !isKind(kind) ||
      (channel !== 'IN_APP' && channel !== 'EMAIL') ||
      typeof enabled !== 'boolean'
    ) {
      return invalidResponse();
    }
    return { kind, channel, enabled };
  });
}

function get(path: `/${string}`, token: string, signal: AbortSignal) {
  return requestJson(path, {
    headers: { Authorization: `Bearer ${token}` },
    signal,
  });
}

export async function listNotifications(
  filter: NotificationFilter,
  token: string,
  signal: AbortSignal,
): Promise<NotificationPage> {
  const parameters = new URLSearchParams({
    page: String(filter.page),
    size: String(filter.size),
    unread: String(filter.unread),
  });
  if (filter.category) parameters.set('category', filter.category);
  const result = await get(`${inbox}?${parameters}`, token, signal);
  if (!isRecord(result)) return invalidResponse();
  const { items, page, size, total } = result;
  if (
    !Array.isArray(items) ||
    !isCount(page) ||
    !isCount(size) ||
    size === 0 ||
    !isCount(total)
  )
    return invalidResponse();
  return { items: items.map(parseNotification), page, size, total };
}

export async function unreadCount(
  token: string,
  signal: AbortSignal,
): Promise<number> {
  const result = await get(`${inbox}/unread-count`, token, signal);
  return isRecord(result) && isCount(result.count)
    ? result.count
    : invalidResponse();
}

export function changeReadState(action: NotificationReadAction, token: string) {
  if (action.kind === 'all')
    return writeWithCsrf(`${inbox}/read-all`, { token });
  return writeWithCsrf(
    `${inbox}/${encodeURIComponent(action.id)}/${action.kind}`,
    { token, method: 'PATCH' },
  );
}

export async function readPreferences(token: string, signal: AbortSignal) {
  return parsePreferences(await get(preferences, token, signal));
}

export async function savePreferences(
  changes: NotificationPreference[],
  token: string,
) {
  return parsePreferences(
    await writeWithCsrf(preferences, {
      token,
      method: 'PATCH',
      payload: { preferences: changes },
    }),
  );
}
