import { Link } from 'react-router';
import type { ReactNode } from 'react';

import { ThemeToggle } from './theme-toggle';
import { useAuth } from '@/features/auth/auth-context';

export function Wordmark() {
  return (
    <Link className="wordmark" to="/" aria-label="CreatorHub home">
      <span className="wordmark-icon" aria-hidden="true">
        C
      </span>
      CreatorHub
    </Link>
  );
}

export function PublicLayout({ children }: { children: ReactNode }) {
  const { state } = useAuth();
  return (
    <div className="public-layout">
      <a className="skip-link" href="#main-content">
        Skip to content
      </a>
      <header className="site-header">
        <div className="container site-header-inner">
          <Wordmark />
          <nav className="site-nav" aria-label="Main navigation">
            <Link className="nav-anchor discovery-nav" to="/discover/creators">
              Discover creators
            </Link>
            <Link className="nav-anchor discovery-nav" to="/discover">
              People
            </Link>
            <a className="nav-anchor" href="/#memberships">
              Memberships
            </a>
          </nav>
          <div className="site-actions">
            <ThemeToggle />
            {state.status === 'authenticated' ? (
              <Link className="button button-primary" to="/dashboard">
                Dashboard
              </Link>
            ) : (
              <Link className="button button-outline" to="/login">
                Sign in
              </Link>
            )}
          </div>
        </div>
      </header>
      <main id="main-content">{children}</main>
      <footer className="site-footer">
        <div className="container site-footer-inner">
          <Wordmark />
          <nav aria-label="Footer navigation">
            <Link className="nav-anchor" to="/discover/creators">
              Discover creators
            </Link>
            <Link className="nav-anchor" to="/status">
              Service status
            </Link>
          </nav>
        </div>
      </footer>
    </div>
  );
}
