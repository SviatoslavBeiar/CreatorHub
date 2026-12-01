import { Link, useSearchParams } from 'react-router';

import { Button } from '@/components/button';
import {
  accountStatuses,
  isAccountStatus,
  users,
  type UserFilters,
  type UserSummary,
} from '@/features/admin/admin-api';
import {
  AdminDate,
  RoleBadges,
  StaffPagination,
  StatusBadge,
  StatusOption,
  WorkspaceData,
} from '@/features/admin/admin-ui';
import {
  readFilterForm,
  readPageNumber,
  setPageNumber,
} from '@/features/admin/filter-params';
import { useWorkspaceQuery } from '@/features/admin/workspace-query';
import { globalRoles, isRole } from '@/features/auth/auth-api';
import type { Workspace } from '@/features/auth/workspace-access';

function UserTable({
  rows,
  workspace,
}: {
  rows: UserSummary[];
  workspace: Workspace;
}) {
  return (
    <div
      className="staff-table-scroll"
      tabIndex={0}
      role="region"
      aria-label="Accounts table"
    >
      <table className="staff-table">
        <caption className="sr-only">Matching user accounts</caption>
        <thead>
          <tr>
            <th scope="col">Account</th>
            <th scope="col">Status</th>
            <th scope="col">Assigned roles</th>
            <th scope="col">Joined</th>
          </tr>
        </thead>
        <tbody>
          {rows.map((entry) => (
            <tr key={entry.id}>
              <th scope="row">
                <Link
                  className="text-link"
                  to={`/${workspace}/users/${encodeURIComponent(entry.id)}`}
                >
                  {entry.displayName}
                </Link>
                <span className="staff-username">@{entry.username}</span>
              </th>
              <td>
                <StatusBadge status={entry.status} />
              </td>
              <td>
                <RoleBadges roles={entry.roles} />
              </td>
              <td>
                <AdminDate value={entry.createdAt} />
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

export function AdminUsersPage({ workspace }: { workspace: Workspace }) {
  const [params, setParams] = useSearchParams();
  const isAdmin = workspace === 'admin';
  const role = params.get('role');
  const status = params.get('status');
  const filters: UserFilters = {
    page: readPageNumber(params),
    query: params.get('query')?.trim().slice(0, 100) || undefined,
    role: isAdmin && isRole(role) ? role : undefined,
    status: isAccountStatus(status) ? status : undefined,
  };
  const query = useWorkspaceQuery(
    workspace,
    ['users', filters],
    (token, signal) => users(token, workspace, filters, signal),
  );

  return (
    <div className="page-stack staff-page">
      <header className="page-heading">
        <h1>{isAdmin ? 'User management' : 'Account moderation'}</h1>
        <p>
          {isAdmin
            ? 'Find accounts and manage assigned roles and restrictions.'
            : 'Review ordinary accounts and apply temporary suspensions.'}
        </p>
      </header>
      <section className="surface" aria-label="Filter accounts">
        <form
          className="staff-filters"
          key={JSON.stringify([filters.query, filters.role, filters.status])}
          onSubmit={(event) => {
            event.preventDefault();
            setParams(
              readFilterForm(
                event.currentTarget,
                isAdmin ? ['query', 'role', 'status'] : ['query', 'status'],
              ),
            );
          }}
        >
          <label className="staff-field">
            Search accounts
            <input
              name="query"
              type="search"
              placeholder="Username or display name"
              maxLength={100}
              defaultValue={filters.query}
            />
          </label>
          {isAdmin && (
            <label className="staff-field">
              Role
              <select name="role" defaultValue={filters.role ?? ''}>
                <option value="">All roles</option>
                {globalRoles.map((value) => (
                  <option key={value} value={value}>
                    {value}
                  </option>
                ))}
              </select>
            </label>
          )}
          <label className="staff-field">
            Status
            <select name="status" defaultValue={filters.status ?? ''}>
              <option value="">All statuses</option>
              {accountStatuses.map((value) => (
                <StatusOption key={value} status={value} />
              ))}
            </select>
          </label>
          <Button type="submit" className="button-primary">
            Apply filters
          </Button>
        </form>
      </section>
      <WorkspaceData query={query} loading="Loading accounts…">
        {(result) => (
          <section className="surface staff-results" aria-label="User accounts">
            <div className="staff-list-heading">
              <h2>Accounts</h2>
              <p className="muted">
                {result.total} {result.total === 1 ? 'result' : 'results'}
              </p>
            </div>
            {result.items.length > 0 ? (
              <UserTable rows={result.items} workspace={workspace} />
            ) : (
              <p className="muted">No accounts found on this page.</p>
            )}
            <StaffPagination
              result={result}
              label="Account pages"
              setPage={(page) =>
                setParams((current) => setPageNumber(current, page))
              }
            />
          </section>
        )}
      </WorkspaceData>
    </div>
  );
}
