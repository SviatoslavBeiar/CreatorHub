import { useState } from 'react';
import { Link, NavLink, Outlet } from 'react-router';

import { useAuth } from '@/features/auth/auth-context';
import { messageFor } from '@/features/auth/auth-fields';
import type { Account } from '@/features/auth/auth-api';
import { canAccessWorkspace } from '@/features/auth/workspace-access';
import { NotificationBell } from '@/features/notifications/notification-bell';
import { ProfileImageView } from './profile-image-view';
import { Button } from './button';
import { FeedbackMessage } from './feedback-message';
import { Wordmark } from './public-layout';
import { ThemeToggle } from './theme-toggle';

export function AppLayout({ user }: { user: Account }) {
  const { state, store } = useAuth();
  const [menu, setMenu] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  async function signOut() {
    setError('');
    setBusy(true);
    try {
      await store.signOut();
    } catch (failure) {
      setError(messageFor(failure));
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="app-shell">
      <a className="skip-link" href="#main-content">
        Skip to content
      </a>
      <header className="app-topbar">
        <Wordmark />
        <div className="topbar-actions">
          <ThemeToggle />
          <NotificationBell />
          <div
            className="account-control"
            onKeyDown={(event) => {
              if (event.key === 'Escape' && menu) setMenu(false);
            }}
          >
            <Button
              className="button-quiet account-button"
              aria-label="Account menu"
              aria-expanded={menu}
              aria-controls="account-actions"
              onClick={() => setMenu((open) => !open)}
            >
              <ProfileImageView
                url={user.avatarUrl}
                purpose="avatar"
                name={user.displayName}
                decorative
              />
              <span>{user.displayName}</span>
            </Button>
            {menu && (
              <div className="account-menu" id="account-actions">
                <p>
                  {user.displayName}
                  <small>@{user.username}</small>
                </p>
                <Link to="/profile" onClick={() => setMenu(false)}>
                  View profile
                </Link>
                <Link to="/settings/account" onClick={() => setMenu(false)}>
                  Account management
                </Link>
                <Link to="/settings/security" onClick={() => setMenu(false)}>
                  Security settings
                </Link>
                <Link to="/settings/sessions" onClick={() => setMenu(false)}>
                  Active sessions
                </Link>
                <Button
                  className="button-quiet"
                  onClick={() => void signOut()}
                  disabled={busy}
                >
                  {busy ? 'Signing out…' : 'Sign out'}
                </Button>
                {error && <FeedbackMessage error>{error}</FeedbackMessage>}
              </div>
            )}
          </div>
        </div>
      </header>
      <aside className="app-sidebar">
        <nav aria-label="Account navigation">
          <NavLink to="/dashboard">Dashboard</NavLink>
          <NavLink to="/profile">My profile</NavLink>
          <NavLink to="/discover">Discover people</NavLink>
          <NavLink to="/discover/creators">Discover creators</NavLink>
          <NavLink to="/following">Following</NavLink>
          <NavLink to="/feed">Following feed</NavLink>
          <NavLink to="/saved">Saved posts</NavLink>
          <NavLink to="/notifications">Notifications</NavLink>
          <NavLink to="/settings/profile">Profile settings</NavLink>
          <NavLink to="/settings/privacy">Privacy settings</NavLink>
          <NavLink to="/settings/security">Security settings</NavLink>
          <NavLink to="/settings/sessions">Active sessions</NavLink>
          <NavLink to="/settings/notifications">Notification settings</NavLink>
          <NavLink to="/settings/account">Account management</NavLink>
          <NavLink to="/settings/payments">Payment history</NavLink>
          <NavLink to="/settings/memberships">My memberships</NavLink>
        </nav>
        <nav aria-label="Creator navigation">
          {user.roles.includes('CREATOR') ? (
            <>
              <NavLink to="/studio" end>
                Creator Studio
              </NavLink>
              <NavLink to="/studio/preview">My creator page</NavLink>
            </>
          ) : (
            <NavLink to="/become-a-creator">Become a creator</NavLink>
          )}
        </nav>
        {canAccessWorkspace(state, 'admin') && (
          <nav aria-label="Administration navigation">
            <NavLink to="/admin" end>
              Administration
            </NavLink>
            <NavLink to="/admin/users">User management</NavLink>
            <NavLink to="/admin/audit-logs">Audit logs</NavLink>
          </nav>
        )}
        {canAccessWorkspace(state, 'moderation') && (
          <nav aria-label="Moderation navigation">
            <NavLink to="/moderation">Account moderation</NavLink>
          </nav>
        )}
      </aside>
      <main className="app-main" id="main-content">
        <Outlet />
      </main>
    </div>
  );
}
