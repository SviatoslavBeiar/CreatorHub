import { useEffect, useRef, useState } from 'react';
import { Link, Outlet, useLocation } from 'react-router';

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
import { AppNavigation } from './app-navigation';

export function AppLayout({ user }: { user: Account }) {
  const { state, store } = useAuth();
  const { key } = useLocation();
  const [menuAt, setMenuAt] = useState<string>();
  const menu = menuAt === key;
  const accountControl = useRef<HTMLDivElement>(null);
  const accountButton = useRef<HTMLButtonElement>(null);
  const navigation = useRef<HTMLDialogElement>(null);
  const [navigationOpen, setNavigationOpen] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const navigationAccess = {
    creator: user.roles.includes('CREATOR'),
    admin: canAccessWorkspace(state, 'admin'),
    moderator: canAccessWorkspace(state, 'moderation'),
  };

  useEffect(() => {
    if (!menu) return;
    function dismiss(event: PointerEvent) {
      if (
        event.target instanceof Node &&
        !accountControl.current?.contains(event.target)
      )
        setMenuAt(undefined);
    }
    document.addEventListener('pointerdown', dismiss);
    return () => document.removeEventListener('pointerdown', dismiss);
  }, [menu]);

  useEffect(() => {
    if (!navigationOpen) return;
    const mobile = window.matchMedia('(max-width: 48rem)');
    function closeOnDesktop(event: MediaQueryListEvent) {
      if (!event.matches) navigation.current?.close();
    }
    mobile.addEventListener('change', closeOnDesktop);
    return () => mobile.removeEventListener('change', closeOnDesktop);
  }, [navigationOpen]);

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
        <div className="app-identity">
          <Button
            className="button-quiet workspace-nav-toggle"
            aria-label="Navigation"
            aria-haspopup="dialog"
            aria-expanded={navigationOpen}
            aria-controls="workspace-navigation"
            onClick={() => {
              navigation.current?.showModal();
              setNavigationOpen(true);
            }}
          >
            <span className="workspace-menu-symbol" aria-hidden="true" />
          </Button>
          <Wordmark />
        </div>
        <div className="topbar-actions">
          <ThemeToggle />
          <NotificationBell />
          <div
            className="account-control"
            ref={accountControl}
            onKeyDown={(event) => {
              if (event.key === 'Escape' && menu) {
                setMenuAt(undefined);
                accountButton.current?.focus();
              }
            }}
          >
            <Button
              className="button-quiet account-button"
              ref={accountButton}
              aria-label="Account menu"
              aria-expanded={menu}
              aria-controls={menu ? 'account-actions' : undefined}
              onClick={() => setMenuAt(menu ? undefined : key)}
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
                <Link to="/profile">View profile</Link>
                <Link to="/settings/account">Account management</Link>
                <Link to="/settings/security">Security settings</Link>
                <Link to="/settings/sessions">Active sessions</Link>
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
        {!navigationOpen && <AppNavigation {...navigationAccess} />}
      </aside>
      <dialog
        id="workspace-navigation"
        className="workspace-drawer"
        aria-labelledby="workspace-navigation-title"
        ref={navigation}
        onClose={() => setNavigationOpen(false)}
      >
        <div className="workspace-drawer-heading">
          <h2 id="workspace-navigation-title">Navigation</h2>
          <Button
            className="button-outline"
            onClick={() => navigation.current?.close()}
          >
            Close
          </Button>
        </div>
        {navigationOpen && (
          <AppNavigation
            {...navigationAccess}
            onNavigate={() => navigation.current?.close()}
          />
        )}
      </dialog>
      <main className="app-main" id="main-content">
        <Outlet />
      </main>
    </div>
  );
}
