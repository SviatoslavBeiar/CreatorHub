import { Link } from 'react-router';

import { overview } from '@/features/admin/admin-api';
import { AuditList, WorkspaceData } from '@/features/admin/admin-ui';
import { useWorkspaceQuery } from '@/features/admin/workspace-query';

export function AdminOverviewPage() {
  const query = useWorkspaceQuery('admin', ['overview'], overview);

  return (
    <div className="page-stack staff-page">
      <header className="page-heading">
        <h1>Administration</h1>
        <p>Manage accounts, access, and administrative activity.</p>
      </header>
      <WorkspaceData query={query} loading="Loading account overview…">
        {(data) => (
          <>
            <dl className="staff-metrics" aria-label="Account counts">
              <div className="surface">
                <dt>Total accounts</dt>
                <dd>{data.total}</dd>
              </div>
              <div className="surface">
                <dt>Active accounts</dt>
                <dd>{data.active}</dd>
              </div>
              <div className="surface">
                <dt>Pending verification</dt>
                <dd>{data.pendingVerification}</dd>
              </div>
              <div className="surface">
                <dt>Restricted accounts</dt>
                <dd>{data.restricted}</dd>
              </div>
            </dl>
            <section className="surface" aria-labelledby="recent-activity">
              <div className="staff-list-heading">
                <h2 id="recent-activity">Recent activity</h2>
                <Link className="text-link" to="/admin/audit-logs">
                  View audit logs
                </Link>
              </div>
              {data.recentActivity.length > 0 ? (
                <AuditList events={data.recentActivity} />
              ) : (
                <p className="muted">No administrative activity yet.</p>
              )}
            </section>
          </>
        )}
      </WorkspaceData>
    </div>
  );
}
