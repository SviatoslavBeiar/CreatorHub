import type { UseQueryResult } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { Link } from 'react-router';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import type { GlobalRole } from '@/features/auth/auth-api';
import { AccessDeniedPage } from '@/pages/access-denied-page';
import { ApiError } from '@/shared/api/problem-details';
import { isInstant, isUuid } from '@/shared/api/response-values';

import type { AccountStatus, AuditAction, AuditEvent, Page } from './admin-api';
import { staffErrorMessage } from './staff-errors';

const dateTime = new Intl.DateTimeFormat(undefined, {
  dateStyle: 'medium',
  timeStyle: 'short',
});

export function AdminDate({ value }: { value: string }) {
  return <time dateTime={value}>{dateTime.format(new Date(value))}</time>;
}

const statusNames: Record<AccountStatus, string> = {
  PENDING_VERIFICATION: 'Pending verification',
  ACTIVE: 'Active',
  SUSPENDED: 'Suspended',
  BANNED: 'Banned',
  DEACTIVATED: 'Deactivated',
};

export function StatusOption({ status }: { status: AccountStatus }) {
  return <option value={status}>{statusNames[status]}</option>;
}

export function StatusBadge({ status }: { status: AccountStatus }) {
  const restricted = status === 'SUSPENDED' || status === 'BANNED';
  return (
    <span className={restricted ? 'badge badge-restricted' : 'badge'}>
      {statusNames[status]}
    </span>
  );
}

export function RoleBadges({ roles }: { roles: readonly GlobalRole[] }) {
  return (
    <ul className="badge-list" aria-label="Assigned roles">
      {roles.map((role) => (
        <li key={role} className="badge badge-neutral">
          {role}
        </li>
      ))}
    </ul>
  );
}

const actionNames: Record<AuditAction, string> = {
  ADMIN_BOOTSTRAPPED: 'First administrator initialized',
  USER_ROLES_UPDATED: 'Assigned roles updated',
  USER_SUSPENDED: 'Account suspended',
  USER_BANNED: 'Account banned',
  USER_RESTORED: 'Account restored',
  USER_DEACTIVATED: 'Account deactivated',
  CREATOR_ONBOARDED: 'Creator onboarded',
  ACCOUNT_RESTRICTION_REVOKED: 'Restriction revoked',
  MODERATION_CASE_ASSIGNED: 'Case assigned',
  MODERATION_CASE_REVIEWED: 'Case review started',
  MODERATION_CASE_RESOLVED: 'Case resolved',
  MODERATION_CASE_DISMISSED: 'Case dismissed',
  PLATFORM_CONTENT_HIDDEN: 'Content hidden by moderation',
  PLATFORM_CONTENT_RESTORED: 'Content restored by moderation',
};

export function AuditActionOption({ action }: { action: AuditAction }) {
  return <option value={action}>{actionNames[action]}</option>;
}

function formatRoles(value: unknown) {
  return Array.isArray(value) && value.every((role) => typeof role === 'string')
    ? value.join(', ')
    : undefined;
}

function AuditMetadata({ event }: { event: AuditEvent }) {
  const data = event.metadata;
  const values = [
    ['Reason', typeof data.reason === 'string' ? data.reason : undefined],
    [
      'Previous status',
      typeof data.previousStatus === 'string' ? data.previousStatus : undefined,
    ],
    [
      'New status',
      typeof data.newStatus === 'string' ? data.newStatus : undefined,
    ],
    ['Previous roles', formatRoles(data.previousRoles)],
    [
      'Creator ID',
      typeof data.creatorId === 'string' ? data.creatorId : undefined,
    ],
    [
      'Guidelines version',
      typeof data.rulesVersion === 'string' ? data.rulesVersion : undefined,
    ],
    ['New roles', formatRoles(data.newRoles)],
    [
      'Restriction ID',
      typeof data.restrictionId === 'string' ? data.restrictionId : undefined,
    ],
    [
      'Expires at',
      isInstant(data.expiresAt) ? (
        <AdminDate value={data.expiresAt} />
      ) : undefined,
    ],
    [
      'Sessions revoked',
      typeof data.revokedSessions === 'number'
        ? data.revokedSessions
        : undefined,
    ],
    [
      'Reported target type',
      typeof data.targetType === 'string' ? data.targetType : undefined,
    ],
    ['Reported target ID', isUuid(data.targetId) ? data.targetId : undefined],
    [
      'Assigned reviewer ID',
      isUuid(data.assigneeId) ? data.assigneeId : undefined,
    ],
  ] as const;
  return (
    <dl className="data-grid">
      <div>
        <dt>Actor</dt>
        <dd>{event.actorId ?? 'Operator'}</dd>
      </div>
      <div>
        <dt>Event ID</dt>
        <dd>{event.id}</dd>
      </div>
      {values.map(
        ([label, value]) =>
          value !== undefined && (
            <div key={label}>
              <dt>{label}</dt>
              <dd>{value}</dd>
            </div>
          ),
      )}
    </dl>
  );
}

export function AuditList({
  events,
  detailed = false,
}: {
  events: AuditEvent[];
  detailed?: boolean;
}) {
  return (
    <ul className="staff-list">
      {events.map((event) => (
        <li key={event.id}>
          <div className="staff-list-heading">
            <h3>{actionNames[event.action]}</h3>
            <AdminDate value={event.createdAt} />
          </div>
          <p>
            <span className="muted">Account </span>
            <Link
              className="text-link"
              to={`/admin/users/${encodeURIComponent(event.targetId)}`}
            >
              {event.targetId}
            </Link>
          </p>
          {isUuid(event.metadata.caseId) && (
            <p>
              <Link
                className="text-link"
                to={`/moderation/cases/${event.metadata.caseId}`}
              >
                View moderation case
              </Link>
            </p>
          )}
          {detailed && (
            <details className="audit-details">
              <summary>Event details</summary>
              <AuditMetadata event={event} />
            </details>
          )}
        </li>
      ))}
    </ul>
  );
}

export function WorkspaceData<T>({
  query,
  loading,
  children,
  formatFailure = staffErrorMessage,
}: {
  query: UseQueryResult<T>;
  loading: string;
  children: (data: T) => ReactNode;
  formatFailure?: (error: unknown) => string;
}) {
  if (query.isError) {
    if (query.error instanceof ApiError && query.error.status === 403) {
      return <AccessDeniedPage />;
    }
    return (
      <section className="surface" aria-label="Request failed">
        <FeedbackMessage error>{formatFailure(query.error)}</FeedbackMessage>
        <Button
          className="button-outline justify-self-start"
          onClick={() => void query.refetch()}
        >
          Try again
        </Button>
      </section>
    );
  }
  if (!query.isSuccess) {
    return (
      <section className="surface" aria-busy="true">
        <FeedbackMessage>{loading}</FeedbackMessage>
      </section>
    );
  }
  return children(query.data);
}

export function StaffPagination({
  result,
  label,
  setPage,
}: {
  result: Pick<Page<unknown>, 'page' | 'size' | 'total'>;
  label: string;
  setPage: (page: number) => void;
}) {
  const { page, size, total } = result;
  const pageCount = Math.max(1, Math.ceil(total / size));
  if (pageCount <= 1 && page === 0) return null;
  return (
    <nav className="staff-pagination" aria-label={label}>
      <Button
        className="button-outline"
        disabled={page === 0}
        onClick={() => setPage(page - 1)}
      >
        Previous
      </Button>
      <span aria-live="polite">
        Page {page + 1} of {pageCount}
      </span>
      <Button
        className="button-outline"
        disabled={page + 1 >= pageCount}
        onClick={() => setPage(page + 1)}
      >
        Next
      </Button>
    </nav>
  );
}
