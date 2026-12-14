import { useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useParams, useSearchParams } from 'react-router';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import {
  AdminDate,
  StaffPagination,
  WorkspaceData,
} from '@/features/admin/admin-ui';
import { readPageNumber, setPageNumber } from '@/features/admin/filter-params';
import {
  useWorkspaceQuery,
  workspaceKey,
} from '@/features/admin/workspace-query';
import { useAuth } from '@/features/auth/auth-context';
import { canAccessWorkspace } from '@/features/auth/workspace-access';
import { CaseActionDialog } from '@/features/moderation/case-action-dialog';
import {
  caseActionLabels,
  moderationCaseError,
} from '@/features/moderation/case-presentation';
import {
  moderationCase,
  updateCase,
  type CaseAction,
  type CaseCommand,
  type CaseEventKind,
} from '@/features/moderation/cases-api';
import {
  caseStatuses,
  reportCategories,
  reportTargets,
} from '@/features/moderation/report-model';
import { ApiError } from '@/shared/api/problem-details';
import { isUuid } from '@/shared/api/response-values';

const eventLabels: Record<CaseEventKind, string> = {
  ASSIGNED: 'Reviewer assigned',
  REVIEWED: 'Review started',
  RESOLVED: 'Case resolved',
  DISMISSED: 'Case dismissed',
  HIDDEN: 'Content hidden',
  RESTORED: 'Content restored',
};

function CaseContents({ id }: { id: string }) {
  const [params, setParams] = useSearchParams();
  const [action, setAction] = useState<CaseAction>();
  const [saved, setSaved] = useState(false);
  const { state, store } = useAuth();
  const client = useQueryClient();
  const userId = state.status === 'authenticated' ? state.user.id : null;
  const key = workspaceKey(userId, 'moderation');
  const reportPage = readPageNumber(params);
  const query = useWorkspaceQuery(
    'moderation',
    ['case', id, reportPage],
    (token, signal) => moderationCase(token, id, reportPage, signal),
  );

  async function apply(command: CaseCommand) {
    setSaved(false);
    try {
      const result = await store.authorized((token) =>
        updateCase(token, id, command),
      );
      client.setQueryData([...key, 'case', id, result.reports.page], result);
      setSaved(true);
      void client.invalidateQueries({ queryKey: [...key, 'cases'] });
      void client.invalidateQueries({
        queryKey: [...workspaceKey(userId, 'admin'), 'overview'],
      });
      void client.invalidateQueries({ queryKey: [...key, 'case', id] });
    } catch (error) {
      if (error instanceof ApiError && error.status === 409) {
        void client.invalidateQueries({ queryKey: [...key, 'case', id] });
      }
      throw error;
    }
  }

  return (
    <WorkspaceData
      query={query}
      loading="Loading moderation case…"
      formatFailure={moderationCaseError}
    >
      {({
        summary,
        resolutionReason,
        reports,
        actions,
        actionsTruncated,
        allowedActions,
      }) => (
        <>
          <section className="surface" aria-label="Case overview">
            <div className="staff-list-heading">
              <h2>{reportTargets[summary.targetType]} case</h2>
              <span className="badge">{caseStatuses[summary.status]}</span>
            </div>
            <dl className="data-grid">
              <div>
                <dt>Case ID</dt>
                <dd className="break-all">{summary.id}</dd>
              </div>
              <div>
                <dt>Target ID</dt>
                <dd className="break-all">{summary.targetId}</dd>
              </div>
              <div>
                <dt>Owner ID</dt>
                <dd className="break-all">
                  {summary.ownerId ?? 'Unavailable'}
                </dd>
              </div>
              <div>
                <dt>Assigned reviewer</dt>
                <dd className="break-all">
                  {summary.assigneeId === userId
                    ? 'You'
                    : (summary.assigneeId ?? 'Unassigned')}
                </dd>
              </div>
              <div>
                <dt>Created</dt>
                <dd>
                  <AdminDate value={summary.createdAt} />
                </dd>
              </div>
              {summary.resolvedAt && (
                <div>
                  <dt>Closed</dt>
                  <dd>
                    <AdminDate value={summary.resolvedAt} />
                  </dd>
                </div>
              )}
              <div>
                <dt>Reports</dt>
                <dd>{summary.reportCount}</dd>
              </div>
            </dl>
            {summary.platformRestricted && <p>Hidden by platform moderation</p>}
            {resolutionReason && (
              <p className="whitespace-pre-wrap break-words">
                {resolutionReason}
              </p>
            )}
            {allowedActions.length > 0 && (
              <div className="button-row">
                {allowedActions.map((operation) => (
                  <Button
                    key={operation}
                    className="button-outline"
                    aria-haspopup="dialog"
                    onClick={() => setAction(operation)}
                  >
                    {caseActionLabels[operation]}
                  </Button>
                ))}
              </div>
            )}
            {saved && <FeedbackMessage>Case updated.</FeedbackMessage>}
          </section>
          <section className="surface" aria-label="Reports in case">
            <h2>Reports</h2>
            {reports.items.length ? (
              <ul className="staff-list">
                {reports.items.map((item) => (
                  <li key={item.id}>
                    <div className="staff-list-heading">
                      <h3>{reportCategories[item.category]}</h3>
                      <AdminDate value={item.submittedAt} />
                    </div>
                    <p className="muted break-all">
                      Reporter ID {item.reporterId}
                    </p>
                    {item.explanation && (
                      <p className="whitespace-pre-wrap break-words">
                        {item.explanation}
                      </p>
                    )}
                  </li>
                ))}
              </ul>
            ) : (
              <p className="muted">No reports on this page.</p>
            )}
            <StaffPagination
              result={reports}
              label="Case report pages"
              setPage={(page) =>
                setParams((current) => setPageNumber(current, page))
              }
            />
          </section>
          <section className="surface" aria-label="Case activity">
            <h2>Case activity</h2>
            {actions.length ? (
              <ul className="staff-list">
                {actions.map((event, index) => (
                  <li
                    key={`${event.kind}:${event.actorId}:${event.createdAt}:${index}`}
                  >
                    <div className="staff-list-heading">
                      <h3>{eventLabels[event.kind]}</h3>
                      <AdminDate value={event.createdAt} />
                    </div>
                    <p className="muted break-all">
                      Staff account {event.actorId}
                    </p>
                    {event.assigneeId && (
                      <p className="muted break-all">
                        Assigned to {event.assigneeId}
                      </p>
                    )}
                    {event.reason && (
                      <p className="whitespace-pre-wrap break-words">
                        {event.reason}
                      </p>
                    )}
                  </li>
                ))}
              </ul>
            ) : (
              <p className="muted">No staff actions recorded.</p>
            )}
            {actionsTruncated && (
              <p className="muted">
                Showing the 100 most recent staff actions.
              </p>
            )}
          </section>
          {action && (
            <CaseActionDialog
              key={action}
              action={action}
              admin={canAccessWorkspace(state, 'admin')}
              dismiss={() => setAction(undefined)}
              apply={apply}
            />
          )}
        </>
      )}
    </WorkspaceData>
  );
}

export function ModerationCasePage() {
  const { caseId } = useParams();
  return (
    <div className="page-stack staff-page">
      <header className="page-heading">
        <h1>Moderation case</h1>
        <Link className="text-link" to="/moderation/cases">
          Back to moderation cases
        </Link>
      </header>
      {isUuid(caseId) ? (
        <CaseContents key={caseId} id={caseId} />
      ) : (
        <FeedbackMessage error>
          This moderation case is unavailable.
        </FeedbackMessage>
      )}
    </div>
  );
}
