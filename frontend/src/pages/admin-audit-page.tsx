import { useState } from 'react';
import { useSearchParams } from 'react-router';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import {
  audit,
  auditActions,
  isAuditAction,
  type AuditFilters,
} from '@/features/admin/admin-api';
import {
  AuditActionOption,
  AuditList,
  StaffPagination,
  WorkspaceData,
} from '@/features/admin/admin-ui';
import {
  isUuid,
  readFilterForm,
  readPageNumber,
  setPageNumber,
  toLocalDateTime,
} from '@/features/admin/filter-params';
import { useWorkspaceQuery } from '@/features/admin/workspace-query';
import { isInstant } from '@/shared/api/response-values';

const filterNames = ['action', 'actorId', 'targetId', 'from', 'to'] as const;

export function AdminAuditPage() {
  const [params, setParams] = useSearchParams();
  const [error, setError] = useState('');
  const action = params.get('action');
  const actorId = params.get('actorId');
  const targetId = params.get('targetId');
  const from = params.get('from');
  const to = params.get('to');
  const filters: AuditFilters = {
    page: readPageNumber(params),
    action: isAuditAction(action) ? action : undefined,
    actorId: isUuid(actorId) ? actorId : undefined,
    targetId: isUuid(targetId) ? targetId : undefined,
    from: isInstant(from) ? from : undefined,
    to: isInstant(to) ? to : undefined,
  };
  const query = useWorkspaceQuery(
    'admin',
    ['audit', filters],
    (token, signal) => audit(token, filters, signal),
  );

  function applyFilters(form: HTMLFormElement) {
    const next = readFilterForm(form, filterNames);
    for (const uuidKey of ['actorId', 'targetId']) {
      if (next.has(uuidKey) && !isUuid(next.get(uuidKey))) {
        setError('Use the full account UUID for the actor and target filters.');
        return;
      }
    }
    for (const dateKey of ['from', 'to']) {
      const value = next.get(dateKey);
      if (value) {
        if (!isInstant(value)) {
          setError('Enter a valid start and end date.');
          return;
        }
        next.set(dateKey, new Date(value).toISOString());
      }
    }
    const start = next.get('from');
    const end = next.get('to');
    if (start && end && Date.parse(start) >= Date.parse(end)) {
      setError('Choose an end date later than the start date.');
      return;
    }
    setError('');
    setParams(next);
  }

  return (
    <div className="page-stack staff-page">
      <header className="page-heading">
        <h1>Audit logs</h1>
        <p>Review recorded changes to roles, restrictions, and access.</p>
      </header>
      <section className="surface" aria-label="Filter audit events">
        <form
          className="staff-filters audit-filters"
          key={JSON.stringify(filterNames.map((name) => filters[name]))}
          onSubmit={(event) => {
            event.preventDefault();
            applyFilters(event.currentTarget);
          }}
        >
          <label className="staff-field">
            Action
            <select name="action" defaultValue={filters.action ?? ''}>
              <option value="">All actions</option>
              {auditActions.map((value) => (
                <AuditActionOption key={value} action={value} />
              ))}
            </select>
          </label>
          <label className="staff-field">
            Actor ID
            <input
              name="actorId"
              maxLength={36}
              defaultValue={filters.actorId}
              placeholder="Account UUID"
            />
          </label>
          <label className="staff-field">
            Target ID
            <input
              name="targetId"
              maxLength={36}
              defaultValue={filters.targetId}
              placeholder="Account UUID"
            />
          </label>
          <label className="staff-field">
            From (local time)
            <input
              name="from"
              type="datetime-local"
              defaultValue={
                filters.from ? toLocalDateTime(filters.from) : undefined
              }
            />
          </label>
          <label className="staff-field">
            Before (local time)
            <input
              name="to"
              type="datetime-local"
              defaultValue={
                filters.to ? toLocalDateTime(filters.to) : undefined
              }
            />
          </label>
          <Button type="submit" className="button-primary">
            Apply filters
          </Button>
        </form>
        {error && <FeedbackMessage error>{error}</FeedbackMessage>}
      </section>
      <WorkspaceData query={query} loading="Loading audit events…">
        {(result) => (
          <section className="surface" aria-label="Audit events">
            <div className="staff-list-heading">
              <h2>Events</h2>
              <p className="muted">
                {result.total} {result.total === 1 ? 'event' : 'events'}
              </p>
            </div>
            {result.items.length > 0 ? (
              <AuditList events={result.items} detailed />
            ) : (
              <p className="muted">No audit events match these filters.</p>
            )}
            <StaffPagination
              result={result}
              label="Audit event pages"
              setPage={(next) =>
                setParams((current) => setPageNumber(current, next))
              }
            />
          </section>
        )}
      </WorkspaceData>
    </div>
  );
}
