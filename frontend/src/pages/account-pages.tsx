import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Link } from 'react-router';

import { Button } from '@/components/button';
import { ConfirmationDialog } from '@/components/confirmation-dialog';
import { FeedbackMessage } from '@/components/feedback-message';
import type { ActiveSession } from '@/features/auth/auth-api';
import { useAuth } from '@/features/auth/auth-context';
import { AuthForm } from '@/features/auth/auth-form';
import { ProfileImageView } from '@/components/profile-image-view';
import {
  confirmationField,
  currentPasswordField,
  messageFor,
  newPasswordField,
} from '@/features/auth/auth-fields';

const dateFormat = new Intl.DateTimeFormat(undefined, {
  dateStyle: 'medium',
  timeStyle: 'short',
});
function displayDate(date: string) {
  return dateFormat.format(new Date(date));
}

export function DashboardPage() {
  const { state } = useAuth();
  if (state.status !== 'authenticated') return null;
  const { user } = state;
  return (
    <div className="page-stack member-dashboard">
      <header className="page-heading page-actions">
        <div>
          <h1>Welcome, {user.displayName}</h1>
          <p>@{user.username}</p>
        </div>
        <Link className="button button-primary" to="/feed">
          Open following feed
        </Link>
      </header>
      <section className="surface" aria-labelledby="account-details">
        <div className="profile-header">
          <ProfileImageView
            url={user.avatarUrl}
            purpose="avatar"
            name={user.displayName}
            decorative
          />
          <div>
            <h2 id="account-details">Account information</h2>
            <p>{user.displayName}</p>
          </div>
        </div>
        <dl className="data-grid">
          <div>
            <dt>Email</dt>
            <dd>{user.email}</dd>
          </div>
          <div>
            <dt>Username</dt>
            <dd>@{user.username}</dd>
          </div>
          <div>
            <dt>Email status</dt>
            <dd>Verified</dd>
          </div>
          <div>
            <dt>Roles</dt>
            <dd>{user.roles.join(', ')}</dd>
          </div>
          <div>
            <dt>Joined</dt>
            <dd>{displayDate(user.createdAt)}</dd>
          </div>
        </dl>
      </section>
      <div className="dashboard-shortcuts">
        <section className="surface">
          <h2>Manage access</h2>
          <p className="muted">
            Update your password and review where you’re signed in.
          </p>
          <div className="button-row">
            <Link className="button button-outline" to="/settings/security">
              Security settings
            </Link>
            <Link className="button button-outline" to="/settings/sessions">
              Active sessions
            </Link>
          </div>
        </section>
        <section className="surface" aria-labelledby="dashboard-memberships">
          <h2 id="dashboard-memberships">Memberships</h2>
          <p className="muted">
            See your memberships, renewal details, and billing history.
          </p>
          <Link className="button button-outline" to="/settings/memberships">
            My memberships
          </Link>
        </section>
      </div>
    </div>
  );
}

function SignOutEverywhere({
  action,
  dismiss,
}: {
  action: () => Promise<void>;
  dismiss: () => void;
}) {
  return (
    <ConfirmationDialog
      title="Sign out everywhere?"
      description="All active sessions, including this one, will be revoked."
      confirmLabel="Sign out everywhere"
      action={action}
      dismiss={dismiss}
    />
  );
}

export function SecurityPage() {
  const { store } = useAuth();
  const [confirmAll, setConfirmAll] = useState(false);
  return (
    <div className="page-stack">
      <header className="page-heading">
        <h1>Security settings</h1>
        <p>Manage your password and signed-in devices.</p>
      </header>
      <section className="surface settings-form">
        <h2>Change password</h2>
        <p className="muted">
          Changing your password signs you out on all devices.
        </p>
        <AuthForm
          fields={[currentPasswordField, newPasswordField, confirmationField]}
          submitLabel="Change password"
          onSubmit={({ currentPassword, password, passwordConfirmation }) =>
            store.changePassword({
              currentPassword,
              password,
              passwordConfirmation,
            })
          }
        />
      </section>
      <section className="surface">
        <h2>Sessions</h2>
        <p className="muted">
          Review active sessions or revoke all of them at once.
        </p>
        <div className="button-row">
          <Link className="button button-outline" to="/settings/sessions">
            View active sessions
          </Link>
          <Button
            className="button-outline"
            onClick={() => setConfirmAll(true)}
          >
            Sign out everywhere
          </Button>
        </div>
      </section>
      {confirmAll && (
        <SignOutEverywhere
          action={store.signOutAll}
          dismiss={() => setConfirmAll(false)}
        />
      )}
    </div>
  );
}

export function SessionsPage() {
  const { state, store } = useAuth();
  const client = useQueryClient();
  const userId = state.status === 'authenticated' ? state.user.id : undefined;
  const key = ['active-sessions', userId];
  const sessions = useQuery({
    queryKey: key,
    queryFn: ({ signal }) => store.sessions(signal),
    enabled: Boolean(userId),
  });
  const [selected, setSelected] = useState<ActiveSession>();
  const [confirmAll, setConfirmAll] = useState(false);
  const [feedback, setFeedback] = useState('');
  return (
    <div className="page-stack">
      <header className="page-heading page-actions">
        <div>
          <h1>Active sessions</h1>
          <p>Review and revoke access for signed-in devices.</p>
        </div>
        <Button className="button-outline" onClick={() => setConfirmAll(true)}>
          Sign out everywhere
        </Button>
      </header>
      {feedback && <FeedbackMessage>{feedback}</FeedbackMessage>}
      {sessions.isPending && (
        <section className="surface">
          <FeedbackMessage>Loading sessions…</FeedbackMessage>
        </section>
      )}
      {sessions.isError && (
        <section className="surface">
          <FeedbackMessage error>{messageFor(sessions.error)}</FeedbackMessage>
          <Button
            className="button-outline"
            onClick={() => void sessions.refetch()}
          >
            Try again
          </Button>
        </section>
      )}
      {sessions.data?.length === 0 && (
        <section className="surface">
          <FeedbackMessage>No active sessions.</FeedbackMessage>
        </section>
      )}
      {sessions.data && sessions.data.length > 0 && (
        <ul className="session-list">
          {sessions.data.map((session) => (
            <li className="surface" key={session.id}>
              <div className="session-heading">
                <div>
                  <h2>{session.device ?? 'Browser session'}</h2>
                  {session.current && (
                    <span className="badge">Current session</span>
                  )}
                </div>
                <Button
                  className="button-outline"
                  onClick={() => setSelected(session)}
                >
                  Revoke session
                </Button>
              </div>
              <dl className="data-grid">
                <div>
                  <dt>Signed in</dt>
                  <dd>{displayDate(session.createdAt)}</dd>
                </div>
                {session.lastActivityAt && (
                  <div>
                    <dt>Last activity</dt>
                    <dd>{displayDate(session.lastActivityAt)}</dd>
                  </div>
                )}
                <div>
                  <dt>Expires</dt>
                  <dd>{displayDate(session.expiresAt)}</dd>
                </div>
              </dl>
            </li>
          ))}
        </ul>
      )}
      {selected && (
        <ConfirmationDialog
          title="Revoke this session?"
          description={
            selected.current
              ? 'This browser will be signed out.'
              : 'The device will need to sign in again.'
          }
          confirmLabel="Revoke session"
          action={async () => {
            await store.revoke(selected.id, selected.current);
            if (!selected.current) {
              await client.invalidateQueries({ queryKey: key });
              setFeedback('Session revoked.');
            }
          }}
          dismiss={() => setSelected(undefined)}
        />
      )}
      {confirmAll && (
        <SignOutEverywhere
          action={store.signOutAll}
          dismiss={() => setConfirmAll(false)}
        />
      )}
    </div>
  );
}
