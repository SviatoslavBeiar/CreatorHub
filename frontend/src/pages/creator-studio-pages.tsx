import { Link, NavLink, Outlet, useOutletContext } from 'react-router';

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

export function CreatorStudioRoutes() {
  const { state } = useAuth();
  const own = useOwnCreator();
  const creator =
    state.status === 'authenticated' && state.user.roles.includes('CREATOR');
  if (!creator || (own.error instanceof ApiError && own.error.status === 404)) {
    return (
      <div className="page-stack profile-page">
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
    <div className="page-stack profile-page">
      <ProfileQueryData
        query={own}
        loading="Loading Creator Studio…"
        formatFailure={creatorErrorMessage}
      >
        {(profile) => (
          <>
            <nav className="creator-studio-nav" aria-label="Creator Studio">
              <span>{profile.displayName}</span>
              <NavLink to="/studio" end>
                Overview
              </NavLink>
              <NavLink to="/studio/profile">Creator page</NavLink>
              <NavLink to="/studio/preview">Preview</NavLink>
              <NavLink to="/studio/posts">Posts</NavLink>
              <NavLink to="/studio/media">Media Library</NavLink>
              <NavLink to="/studio/memberships">Memberships</NavLink>
              <NavLink to="/studio/monetization">Monetization</NavLink>
              <NavLink to="/studio/analytics">Analytics</NavLink>
            </nav>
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
      <header className="page-heading">
        <h1>Creator Studio</h1>
        <p>Manage {creator.displayName}’s page and publication.</p>
      </header>
      <ProfileQueryData
        query={overview}
        loading="Loading publication status…"
        formatFailure={creatorErrorMessage}
      >
        {(status) => (
          <>
            <section className="surface">
              <div className="staff-list-heading">
                <h2>{creator.displayName}</h2>
                <PublicationBadge status={status.publicationStatus} />
              </div>
              <p className="muted">
                {status.followerCount.toLocaleString()}{' '}
                {status.followerCount === 1 ? 'follower' : 'followers'}
              </p>
              {status.publicationStatus === 'DRAFT' && (
                <p>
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
                <Link
                  className="button button-outline"
                  to="/studio/memberships"
                >
                  Manage memberships
                </Link>
                <Link className="button button-outline" to="/studio/posts">
                  Manage posts
                </Link>
              </div>
              <PublicationControls creator={creator} />
            </section>
            <PublicationChecklist missing={status.missingFields} />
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
      <section className="surface">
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
