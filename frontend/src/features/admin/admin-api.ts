import {
  isRole,
  writeWithCsrf,
  type GlobalRole,
} from '@/features/auth/auth-api';
import type { Workspace } from '@/features/auth/workspace-access';
import { requestJson } from '@/shared/api/http-client';
import {
  isCount,
  isInstant,
  isRecord,
  readPage,
} from '@/shared/api/response-values';

export type { Page } from '@/shared/api/response-values';

export const accountStatuses = [
  'PENDING_VERIFICATION',
  'ACTIVE',
  'SUSPENDED',
  'BANNED',
  'DEACTIVATED',
] as const;
export type AccountStatus = (typeof accountStatuses)[number];

export const auditActions = [
  'ADMIN_BOOTSTRAPPED',
  'USER_ROLES_UPDATED',
  'USER_SUSPENDED',
  'USER_BANNED',
  'USER_RESTORED',
  'USER_DEACTIVATED',
  'CREATOR_ONBOARDED',
  'ACCOUNT_RESTRICTION_REVOKED',
  'MODERATION_CASE_ASSIGNED',
  'MODERATION_CASE_REVIEWED',
  'MODERATION_CASE_RESOLVED',
  'MODERATION_CASE_DISMISSED',
  'PLATFORM_CONTENT_HIDDEN',
  'PLATFORM_CONTENT_RESTORED',
] as const;
export type AuditAction = (typeof auditActions)[number];

export type UserSummary = {
  id: string;
  username: string;
  displayName: string;
  status: AccountStatus;
  roles: GlobalRole[];
  emailVerified: boolean;
  createdAt: string;
};

type Restriction = {
  id: string;
  type: 'SUSPENSION' | 'BAN';
  reason: string;
  createdBy: string;
  createdAt: string;
  expiresAt?: string;
  revokedBy?: string;
  revokedAt?: string;
  state: 'ACTIVE' | 'EXPIRED' | 'REVOKED';
};

export type UserDetail = UserSummary & {
  restrictions: Restriction[];
};

export type AuditEvent = {
  id: string;
  actorId?: string;
  action: AuditAction;
  targetId: string;
  createdAt: string;
  metadata: Record<string, unknown>;
};

type Overview = {
  total: number;
  active: number;
  pendingVerification: number;
  restricted: number;
  publishedCreators: number | null;
  publishedPosts: number | null;
  activePaidMemberships: number | null;
  openCases: number | null;
  inReviewCases: number | null;
  recentlyResolvedCases: number | null;
  recentActivity: AuditEvent[];
};

export type UserFilters = {
  page: number;
  query?: string;
  status?: AccountStatus;
  role?: GlobalRole;
};

export type AuditFilters = {
  page: number;
  action?: AuditAction;
  actorId?: string;
  targetId?: string;
  from?: string;
  to?: string;
};

export type RestrictionRequest =
  | { action: 'suspend'; reason: string; expiresAt: string }
  | { action: 'ban' | 'restore'; reason: string };

export function isAccountStatus(value: unknown): value is AccountStatus {
  return accountStatuses.some((status) => status === value);
}

export function isAuditAction(value: unknown): value is AuditAction {
  return auditActions.some((action) => action === value);
}

function readUser(value: unknown): UserSummary {
  if (
    !isRecord(value) ||
    typeof value.id !== 'string' ||
    typeof value.username !== 'string' ||
    typeof value.displayName !== 'string' ||
    !isAccountStatus(value.status) ||
    !Array.isArray(value.roles) ||
    !value.roles.every(isRole) ||
    typeof value.emailVerified !== 'boolean' ||
    !isInstant(value.createdAt)
  ) {
    throw new Error('Unexpected user summary.');
  }
  return {
    id: value.id,
    username: value.username,
    displayName: value.displayName,
    status: value.status,
    roles: value.roles,
    emailVerified: value.emailVerified,
    createdAt: value.createdAt,
  };
}

function readRestriction(value: unknown): Restriction {
  if (
    !isRecord(value) ||
    typeof value.id !== 'string' ||
    (value.type !== 'SUSPENSION' && value.type !== 'BAN') ||
    typeof value.reason !== 'string' ||
    typeof value.createdBy !== 'string' ||
    !isInstant(value.createdAt) ||
    (value.state !== 'ACTIVE' &&
      value.state !== 'EXPIRED' &&
      value.state !== 'REVOKED')
  ) {
    throw new Error('Unexpected account restriction.');
  }
  return {
    id: value.id,
    type: value.type,
    reason: value.reason,
    createdBy: value.createdBy,
    createdAt: value.createdAt,
    expiresAt: isInstant(value.expiresAt) ? value.expiresAt : undefined,
    revokedBy:
      typeof value.revokedBy === 'string' ? value.revokedBy : undefined,
    revokedAt: isInstant(value.revokedAt) ? value.revokedAt : undefined,
    state: value.state,
  };
}

function readUserDetail(value: unknown): UserDetail {
  if (!isRecord(value) || !Array.isArray(value.restrictions)) {
    throw new Error('Unexpected user details.');
  }
  return {
    ...readUser(value),
    restrictions: value.restrictions.map(readRestriction),
  };
}

function readAuditEvent(value: unknown): AuditEvent {
  if (
    !isRecord(value) ||
    typeof value.id !== 'string' ||
    !isAuditAction(value.action) ||
    typeof value.targetId !== 'string' ||
    !isInstant(value.createdAt) ||
    !isRecord(value.metadata)
  ) {
    throw new Error('Unexpected audit event.');
  }
  return {
    id: value.id,
    actorId: typeof value.actorId === 'string' ? value.actorId : undefined,
    action: value.action,
    targetId: value.targetId,
    createdAt: value.createdAt,
    metadata: value.metadata,
  };
}

function readOverview(value: unknown): Overview {
  if (
    !isRecord(value) ||
    !isCount(value.total) ||
    !isCount(value.active) ||
    !isCount(value.pendingVerification) ||
    !isCount(value.restricted) ||
    !Array.isArray(value.recentActivity)
  ) {
    throw new Error('Unexpected administrative overview.');
  }
  return {
    total: value.total,
    active: value.active,
    pendingVerification: value.pendingVerification,
    restricted: value.restricted,
    publishedCreators: isCount(value.publishedCreators)
      ? value.publishedCreators
      : null,
    publishedPosts: isCount(value.publishedPosts) ? value.publishedPosts : null,
    activePaidMemberships: isCount(value.activePaidMemberships)
      ? value.activePaidMemberships
      : null,
    openCases: isCount(value.openCases) ? value.openCases : null,
    inReviewCases: isCount(value.inReviewCases) ? value.inReviewCases : null,
    recentlyResolvedCases: isCount(value.recentlyResolvedCases)
      ? value.recentlyResolvedCases
      : null,
    recentActivity: value.recentActivity.map(readAuditEvent),
  };
}

function read(path: `/${string}`, token: string, signal?: AbortSignal) {
  return requestJson(path, {
    headers: { Authorization: `Bearer ${token}` },
    signal,
  });
}

function queryString(filters: Record<string, string | number | undefined>) {
  const search = new URLSearchParams();
  for (const [name, value] of Object.entries(filters)) {
    if (value !== undefined) search.set(name, String(value));
  }
  return search.toString();
}

function userPath(workspace: Workspace, id: string) {
  return `/v1/${workspace}/users/${encodeURIComponent(id)}` as const;
}

export async function overview(token: string, signal?: AbortSignal) {
  return readOverview(await read('/v1/admin/overview', token, signal));
}

export async function users(
  token: string,
  workspace: Workspace,
  filters: UserFilters,
  signal?: AbortSignal,
) {
  return readPage(
    await read(`/v1/${workspace}/users?${queryString(filters)}`, token, signal),
    readUser,
  );
}

export async function user(
  token: string,
  workspace: Workspace,
  id: string,
  signal?: AbortSignal,
) {
  return readUserDetail(await read(userPath(workspace, id), token, signal));
}

export async function replaceRoles(
  token: string,
  id: string,
  roles: GlobalRole[],
) {
  return readUserDetail(
    await writeWithCsrf(`${userPath('admin', id)}/roles`, {
      method: 'PUT',
      token,
      payload: { roles },
    }),
  );
}

export async function restrict(
  token: string,
  workspace: Workspace,
  id: string,
  { action, ...payload }: RestrictionRequest,
) {
  return readUserDetail(
    await writeWithCsrf(`${userPath(workspace, id)}/${action}`, {
      token,
      payload,
    }),
  );
}

export async function audit(
  token: string,
  filters: AuditFilters,
  signal?: AbortSignal,
) {
  return readPage(
    await read(`/v1/admin/audit-logs?${queryString(filters)}`, token, signal),
    readAuditEvent,
  );
}
