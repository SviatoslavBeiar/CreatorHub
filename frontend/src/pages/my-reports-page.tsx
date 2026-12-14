import { useQuery } from '@tanstack/react-query';
import { useSearchParams } from 'react-router';

import { AdminDate, StaffPagination } from '@/features/admin/admin-ui';
import { readPageNumber, setPageNumber } from '@/features/admin/filter-params';
import { useAuth } from '@/features/auth/auth-context';
import { messageFor } from '@/features/auth/auth-fields';
import {
  caseStatuses,
  reportTargets,
} from '@/features/moderation/report-model';
import { myReports } from '@/features/moderation/reports-api';
import { ProfileQueryData } from '@/features/profile/profile-ui';

const resolutionLabels = {
  NO_ACTION: 'Closed without action',
  REVIEW_COMPLETED: 'Review completed',
};

export function MyReportsPage() {
  const [params, setParams] = useSearchParams();
  const { state, store } = useAuth();
  const userId = state.status === 'authenticated' ? state.user.id : null;
  const page = readPageNumber(params);
  const query = useQuery({
    queryKey: ['my-reports', userId, page],
    enabled: userId !== null,
    gcTime: 0,
    queryFn: ({ signal }) =>
      store.authorized((token) => myReports(token, page, signal)),
  });

  return (
    <div className="page-stack profile-page">
      <header className="page-heading">
        <h1>My reports</h1>
        <p>Check the status of reports you sent to the moderation team.</p>
      </header>
      <ProfileQueryData
        query={query}
        loading="Loading your reports…"
        formatFailure={messageFor}
      >
        {(result) => (
          <section className="surface" aria-label="Report history">
            {result.items.length ? (
              <ul className="staff-list">
                {result.items.map((report) => (
                  <li key={report.id}>
                    <div className="staff-list-heading">
                      <h2>{reportTargets[report.targetType]} report</h2>
                      <span className="badge">
                        {caseStatuses[report.status]}
                      </span>
                    </div>
                    <p className="muted">
                      Submitted <AdminDate value={report.submittedAt} />
                    </p>
                    {report.resolution && (
                      <p>{resolutionLabels[report.resolution]}</p>
                    )}
                  </li>
                ))}
              </ul>
            ) : (
              <p className="muted">
                {page
                  ? 'No reports on this page.'
                  : 'You have not submitted any reports.'}
              </p>
            )}
            <StaffPagination
              label="Report pages"
              result={result}
              setPage={(next) =>
                setParams((current) => setPageNumber(current, next))
              }
            />
          </section>
        )}
      </ProfileQueryData>
    </div>
  );
}
