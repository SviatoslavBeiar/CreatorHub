import { useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useParams } from 'react-router';

import { Avatar } from '@/components/app-layout';
import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import {
  RestrictionDialog,
  RoleDialog,
} from '@/features/admin/account-dialogs';
import {
  replaceRoles,
  restrict,
  user,
  type RestrictionRequest,
  type UserDetail,
} from '@/features/admin/admin-api';
import {
  AdminDate,
  RoleBadges,
  StatusBadge,
  WorkspaceData,
} from '@/features/admin/admin-ui';
import { isUuid } from '@/features/admin/filter-params';
import {
  useWorkspaceQuery,
  workspaceKey,
} from '@/features/admin/workspace-query';
import { useAuth } from '@/features/auth/auth-context';
import type { Workspace } from '@/features/auth/workspace-access';
import { ApiError } from '@/shared/api/problem-details';

type Action = 'roles' | RestrictionRequest['action'];

function RestrictionHistory({
  restrictions,
}: Pick<UserDetail, 'restrictions'>) {
  return (
    <section className="surface" aria-label="Restriction history">
      <h2>Restriction history</h2>
      {restrictions.length === 0 ? (
        <p className="muted">No account restrictions recorded.</p>
      ) : (
        <ul className="staff-list">
          {restrictions.map((record) => (
            <li key={record.id}>
              <div className="staff-list-heading">
                <h3>{record.type === 'SUSPENSION' ? 'Suspension' : 'Ban'}</h3>
                <span
                  className={
                    record.state === 'ACTIVE'
                      ? 'badge badge-restricted'
                      : 'badge badge-neutral'
                  }
                >
                  {record.state.toLowerCase()}
                </span>
              </div>
              <p>{record.reason}</p>
              <dl className="data-grid">
                <div>
                  <dt>Applied</dt>
                  <dd>
                    <AdminDate value={record.createdAt} />
                  </dd>
                </div>
                <div>
                  <dt>Applied by</dt>
                  <dd>{record.createdBy}</dd>
                </div>
                {record.expiresAt && (
                  <div>
                    <dt>Expiration</dt>
                    <dd>
                      <AdminDate value={record.expiresAt} />
                    </dd>
                  </div>
                )}
                {record.revokedAt && (
                  <div>
                    <dt>Revoked</dt>
                    <dd>
                      <AdminDate value={record.revokedAt} />
                    </dd>
                  </div>
                )}
                {record.revokedBy && (
                  <div>
                    <dt>Revoked by</dt>
                    <dd>{record.revokedBy}</dd>
                  </div>
                )}
              </dl>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

function AccountDetail({
  profile,
  workspace,
}: {
  profile: UserDetail;
  workspace: Workspace;
}) {
  const { state, store } = useAuth();
  const client = useQueryClient();
  const [action, setAction] = useState<Action>();
  const [feedback, setFeedback] = useState('');
  if (state.status !== 'authenticated') return null;

  const actor = state.user.id;
  const isAdmin = workspace === 'admin';
  const canAct = actor !== profile.id && profile.emailVerified;
  const canEdit = canAct && isAdmin && profile.status === 'ACTIVE';
  const canSuspend = canAct && profile.status === 'ACTIVE';
  const canBan =
    canAct &&
    isAdmin &&
    (profile.status === 'ACTIVE' || profile.status === 'SUSPENDED');
  const canRestore =
    canAct &&
    isAdmin &&
    profile.restrictions.some((record) => record.state === 'ACTIVE');

  async function update(
    operation: (token: string) => Promise<UserDetail>,
    success: string,
  ) {
    let updated: UserDetail;
    try {
      updated = await store.authorized(operation);
    } catch (error) {
      if (
        error instanceof ApiError &&
        error.status === 403 &&
        error.problem?.code !== 'csrf_invalid'
      ) {
        store.denyWorkspace(workspace);
        void store.reconcile().catch(() => undefined);
      }
      throw error;
    }
    client.setQueryData(
      [...workspaceKey(actor, workspace), 'user', profile.id],
      updated,
    );
    void client.invalidateQueries({ queryKey: ['workspace-data', actor] });
    setFeedback(success);
  }

  return (
    <>
      <header className="page-heading">
        <h1>{profile.displayName}</h1>
        <p>@{profile.username}</p>
      </header>
      {feedback && <FeedbackMessage>{feedback}</FeedbackMessage>}
      <section className="surface" aria-label="Account information">
        <div className="profile-header">
          <Avatar name={profile.displayName} />
          <div>
            <h2>Account information</h2>
            <p className="muted">@{profile.username}</p>
          </div>
        </div>
        <dl className="data-grid">
          <div>
            <dt>Account ID</dt>
            <dd>{profile.id}</dd>
          </div>
          <div>
            <dt>Status</dt>
            <dd>
              <StatusBadge status={profile.status} />
            </dd>
          </div>
          <div>
            <dt>Email verification</dt>
            <dd>{profile.emailVerified ? 'Verified' : 'Pending'}</dd>
          </div>
          <div>
            <dt>Joined</dt>
            <dd>
              <AdminDate value={profile.createdAt} />
            </dd>
          </div>
        </dl>
      </section>
      <section className="surface" aria-label="Assigned roles">
        <div className="staff-list-heading">
          <h2>Assigned roles</h2>
          {canEdit && (
            <Button
              className="button-outline"
              onClick={() => setAction('roles')}
            >
              Edit roles
            </Button>
          )}
        </div>
        <RoleBadges roles={profile.roles} />
      </section>
      {(canSuspend || canBan || canRestore) && (
        <section className="surface" aria-label="Account restrictions">
          <h2>Account restrictions</h2>
          <div className="button-row">
            {canSuspend && (
              <Button
                className="button-outline"
                onClick={() => setAction('suspend')}
              >
                Suspend account
              </Button>
            )}
            {canBan && (
              <Button
                className="button-outline"
                onClick={() => setAction('ban')}
              >
                Ban account
              </Button>
            )}
            {canRestore && (
              <Button
                className="button-outline"
                onClick={() => setAction('restore')}
              >
                Restore account
              </Button>
            )}
          </div>
        </section>
      )}
      <RestrictionHistory restrictions={profile.restrictions} />
      {action === 'roles' && (
        <RoleDialog
          account={profile}
          save={(roles) =>
            update(
              (token) => replaceRoles(token, profile.id, roles),
              'Assigned roles updated.',
            )
          }
          dismiss={() => setAction(undefined)}
        />
      )}
      {action && action !== 'roles' && (
        <RestrictionDialog
          action={action}
          workspace={workspace}
          apply={(request) =>
            update(
              (token) => restrict(token, workspace, profile.id, request),
              {
                suspend: 'Account suspended.',
                ban: 'Account banned.',
                restore: 'Account restored.',
              }[request.action],
            )
          }
          dismiss={() => setAction(undefined)}
        />
      )}
    </>
  );
}

function UserDetailPage({
  userId,
  workspace,
}: {
  userId: string;
  workspace: Workspace;
}) {
  const query = useWorkspaceQuery(
    workspace,
    ['user', userId],
    (token, signal) => user(token, workspace, userId, signal),
  );
  const isAdmin = workspace === 'admin';
  return (
    <div className="page-stack staff-page">
      <Link
        className="text-link justify-self-start"
        to={isAdmin ? '/admin/users' : '/moderation'}
      >
        {isAdmin ? 'Back to user management' : 'Back to account moderation'}
      </Link>
      <WorkspaceData query={query} loading="Loading account details…">
        {(profile) => (
          <AccountDetail
            key={profile.id}
            profile={profile}
            workspace={workspace}
          />
        )}
      </WorkspaceData>
    </div>
  );
}

export function AdminUserPage({ workspace }: { workspace: Workspace }) {
  const { userId } = useParams();
  if (!isUuid(userId)) {
    return (
      <div className="page-stack staff-page">
        <header className="page-heading">
          <h1>Account not found</h1>
          <p>Check the address or return to the account list.</p>
        </header>
        <Link
          className="text-link justify-self-start"
          to={workspace === 'admin' ? '/admin/users' : '/moderation'}
        >
          Return to accounts
        </Link>
      </div>
    );
  }
  return <UserDetailPage userId={userId.toLowerCase()} workspace={workspace} />;
}
