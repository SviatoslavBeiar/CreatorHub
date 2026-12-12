import { Link, NavLink, Outlet, useOutletContext } from 'react-router';

import { Avatar } from '@/components/avatar';
import { useAuth } from '@/features/auth/auth-context';
import type { OwnerCreator } from '@/features/creator/creator-api';
import { creatorErrorMessage } from '@/features/creator/creator-errors';
import {
  useCreatorOverview,
  useOwnCreator,
} from '@/features/creator/creator-queries';
import {
  CreatorEditorSections,
  PublicationControls,
} from '@/features/creator/creator-studio';
import {
  CreatorPresentation,
  PublicationBadge,
  PublicationChecklist,
} from '@/features/creator/creator-ui';
import { ProfileQueryData } from '@/features/profile/profile-ui';
import { ApiError } from '@/shared/api/problem-details';
import './creator-studio.css';

const studioNavigation = [
  { to: '/studio', label: 'Overview', end: true },
  { to: '/studio/profile', label: 'Creator page' },
  { to: '/studio/preview', label: 'Preview' },
  { to: '/studio/posts', label: 'Posts' },
  { to: '/studio/media', label: 'Media Library' },
  { to: '/studio/memberships', label: 'Memberships' },
  { to: '/studio/monetization', label: 'Monetization' },
  { to: '/studio/analytics', label: 'Analytics' },
];

const studioActions = [
  {
    to: '/studio/posts',
    label: 'Manage posts',
    description: 'Draft, publish, and organize what you share.',
  },
  {
    to: '/studio/memberships',
    label: 'Manage memberships',
    description: 'Set tier benefits and manage current prices.',
  },
  {
    to: '/studio/analytics',
    label: 'View analytics',
    description: 'Review collections, audience, and engagement.',
  },
];

export function CreatorStudioRoutes() {
  const { state } = useAuth();
  const own = useOwnCreator();
  const creator =
    state.status === 'authenticated' && state.user.roles.includes('CREATOR');
  if (!creator || (own.error instanceof ApiError && own.error.status === 404)) {
    return (
      <div className="page-stack studio-workspace">
        <header className="page-heading">
          <h1>Creator Studio</h1>
          <p>Set up your creator page to open the studio.</p>
        </header>
        <Link
          className="button button-primary justify-self-start"
          to="/become-a-creator"
        >
          Become a creator
        </Link>
      </div>
    );
  }
  return (
    <div className="page-stack studio-workspace">
      <ProfileQueryData
        query={own}
        loading="Loading Creator Studio…"
        formatFailure={creatorErrorMessage}
      >
        {(profile) => (
          <>
            <div className="studio-bar">
              <div className="studio-identity">
                <span aria-hidden="true">
                  <Avatar name={profile.displayName} />
                </span>
                <div>
                  <strong>{profile.displayName}</strong>
                  <span>Creator Studio</span>
                </div>
              </div>
              <nav className="studio-nav" aria-label="Creator Studio">
                {studioNavigation.map(({ to, label, end }) => (
                  <NavLink to={to} end={end} key={to}>
                    {label}
                  </NavLink>
                ))}
              </nav>
            </div>
            <Outlet context={profile} />
          </>
        )}
      </ProfileQueryData>
    </div>
  );
}

export function CreatorStudioPage() {
  const creator = useOutletContext<OwnerCreator>();
  const overview = useCreatorOverview();
  return (
    <>
      <header className="page-heading page-actions studio-overview-heading">
        <div>
          <h1>Creator Studio</h1>
          <p>Manage your creator page, content, and memberships.</p>
        </div>
        <Link className="button button-primary" to="/studio/posts/new">
          Create post
        </Link>
      </header>
      <ProfileQueryData
        query={overview}
        loading="Loading publication status…"
        formatFailure={creatorErrorMessage}
      >
        {(status) => (
          <>
            <div className="studio-overview-grid">
              <section className="surface studio-overview-profile">
                <div className="staff-list-heading">
                  <h2>{creator.displayName}</h2>
                  <PublicationBadge status={status.publicationStatus} />
                </div>
                <p className="studio-follower-count">
                  <strong>{status.followerCount.toLocaleString()}</strong>{' '}
                  {status.followerCount === 1 ? 'follower' : 'followers'}
                </p>
                {status.publicationStatus === 'DRAFT' && (
                  <p className="muted">
                    Your page is a private draft. Edit or preview it before you
                    publish.
                  </p>
                )}
                <div className="button-row">
                  <Link className="button button-outline" to="/studio/profile">
                    Edit creator page
                  </Link>
                  <Link className="button button-outline" to="/studio/preview">
                    Preview creator page
                  </Link>
                </div>
                <PublicationControls creator={creator} />
              </section>
              <PublicationChecklist missing={status.missingFields} />
            </div>
            <ul className="studio-quick-links" aria-label="Studio shortcuts">
              {studioActions.map(({ to, label, description }) => (
                <li key={to}>
                  <Link
                    className="studio-quick-link"
                    to={to}
                    aria-label={label}
                  >
                    <strong>{label}</strong>
                    <span className="muted">{description}</span>
                    <span className="studio-link-arrow" aria-hidden="true">
                      ↗
                    </span>
                  </Link>
                </li>
              ))}
            </ul>
          </>
        )}
      </ProfileQueryData>
    </>
  );
}

export function CreatorStudioProfilePage() {
  const creator = useOutletContext<OwnerCreator>();
  return (
    <>
      <header className="page-heading page-actions">
        <div>
          <h1>Edit creator page</h1>
          <p>Manage the identity, links, and images for your creator page.</p>
        </div>
        <PublicationBadge status={creator.publicationStatus} />
      </header>
      <CreatorEditorSections key={creator.id} creator={creator} />
    </>
  );
}

export function CreatorStudioPreviewPage() {
  const creator = useOutletContext<OwnerCreator>();
  return (
    <>
      <section className="surface studio-preview-notice">
        <div className="staff-list-heading">
          <h2>Creator page preview</h2>
          <PublicationBadge status={creator.publicationStatus} />
        </div>
        <p className="muted">
          Only you can open this preview. It shows the content stored on your
          creator page.
        </p>
        <Link className="text-link justify-self-start" to="/studio/profile">
          Edit creator page
        </Link>
        <PublicationControls creator={creator} />
      </section>
      {creator.publicationStatus !== 'PUBLISHED' && (
        <PublicationChecklist missing={creator.missingFields} />
      )}
      <CreatorPresentation creator={creator} />
    </>
  );
}
