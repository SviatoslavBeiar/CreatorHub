import { Link, useParams } from 'react-router';

import { PublicLayout } from '@/components/public-layout';
import { useAuth } from '@/features/auth/auth-context';
import { ReportControl } from '@/features/moderation/report-control';
import { visibilityText } from '@/features/profile/profile-model';
import {
  useOwnProfile,
  usePublicProfile,
} from '@/features/profile/profile-queries';
import {
  ProfilePresentation,
  ProfileQueryData,
} from '@/features/profile/profile-ui';
import { ApiError } from '@/shared/api/problem-details';

export function PersonalProfilePage() {
  const query = useOwnProfile();
  return (
    <div className="page-stack profile-page">
      <ProfileQueryData query={query} loading="Loading your profile…">
        {(profile) => (
          <>
            <ProfilePresentation
              profile={profile}
              joinedAt={profile.createdAt}
              actions={
                <>
                  {profile.visibility !== 'PRIVATE' && (
                    <Link
                      className="button button-outline"
                      to={`/u/${encodeURIComponent(profile.username)}`}
                    >
                      Preview public profile
                    </Link>
                  )}
                  <Link
                    className="button button-primary"
                    to="/settings/profile"
                  >
                    Edit profile
                  </Link>
                </>
              }
            />
            <section className="surface" aria-label="Your profile visibility">
              <h2>Profile visibility</h2>
              <div>
                <span className="badge">
                  {visibilityText[profile.visibility].label}
                </span>
                <p className="muted mt-2">
                  {visibilityText[profile.visibility].detail}
                </p>
              </div>
              <Link
                className="text-link justify-self-start"
                to="/settings/privacy"
              >
                Change visibility
              </Link>
            </section>
          </>
        )}
      </ProfileQueryData>
    </div>
  );
}

export function PublicProfilePage() {
  const { username = '' } = useParams();
  const { state } = useAuth();
  const query = usePublicProfile(username);
  const concealed =
    query.error instanceof ApiError &&
    [401, 403, 404].includes(query.error.status);
  return (
    <PublicLayout>
      <div className="container profile-public-area">
        <div className="page-stack profile-page">
          {concealed ? (
            <section className="surface">
              <header className="page-heading">
                <h1>Profile unavailable</h1>
                <p>Check the profile address or look for another account.</p>
              </header>
              <Link
                className="button button-outline justify-self-start"
                to="/discover"
              >
                Discover people
              </Link>
            </section>
          ) : (
            <ProfileQueryData query={query} loading="Loading profile…">
              {(profile) => {
                const owner =
                  state.status === 'authenticated' &&
                  state.user.username.toLowerCase() ===
                    profile.username.toLowerCase();
                return (
                  <ProfilePresentation
                    profile={profile}
                    actions={
                      owner ? (
                        <Link
                          className="button button-primary"
                          to="/settings/profile"
                        >
                          Edit profile
                        </Link>
                      ) : (
                        <ReportControl
                          targetType="USER"
                          targetUsername={profile.username}
                        />
                      )
                    }
                  />
                );
              }}
            </ProfileQueryData>
          )}
        </div>
      </div>
    </PublicLayout>
  );
}
