import { Link, useParams } from 'react-router';

import { PublicLayout } from '@/components/public-layout';
import { useAuth } from '@/features/auth/auth-context';
import { creatorErrorMessage } from '@/features/creator/creator-errors';
import {
  useOwnCreator,
  usePublicCreator,
} from '@/features/creator/creator-queries';
import { CreatorPresentation } from '@/features/creator/creator-ui';
import { FollowButton } from '@/features/creator/follow-button';
import { PublicMembershipSection } from '@/features/membership/membership-ui';
import { ReportControl } from '@/features/moderation/report-control';
import { RecentCreatorPosts } from '@/features/post/post-cards';
import { ProfileQueryData } from '@/features/profile/profile-ui';
import { ApiError } from '@/shared/api/problem-details';
import '@/styles/public-experience.css';

export function PublicCreatorPage() {
  const { slug = '' } = useParams();
  const { state } = useAuth();
  const creator = usePublicCreator(slug);
  const own = useOwnCreator(creator.isSuccess);
  const concealed =
    creator.error instanceof ApiError &&
    [401, 403, 404].includes(creator.error.status);
  const ownPageUnknown =
    state.status === 'authenticated' &&
    state.user.roles.includes('CREATOR') &&
    !own.isSuccess &&
    !(own.error instanceof ApiError && own.error.status === 404);
  return (
    <PublicLayout>
      <div className="container profile-public-area creator-storefront">
        <div className="page-stack profile-page">
          {concealed ? (
            <section className="surface">
              <header className="page-heading">
                <h1>Creator page unavailable</h1>
                <p>Check the page address or find another creator.</p>
              </header>
              <Link
                className="button button-outline justify-self-start"
                to="/discover/creators"
              >
                Discover creators
              </Link>
            </section>
          ) : (
            <ProfileQueryData
              query={creator}
              loading="Loading creator page…"
              formatFailure={creatorErrorMessage}
            >
              {(profile) => {
                const owner = own.data?.id === profile.id;
                return (
                  <>
                    <CreatorPresentation
                      creator={profile}
                      navigation={
                        <nav
                          className="creator-section-nav"
                          aria-label="Creator page sections"
                        >
                          <a href="#creator-about-section">About</a>
                          <a href="#creator-memberships">Membership tiers</a>
                          <a href="#creator-recent-posts">Recent posts</a>
                        </nav>
                      }
                      actions={
                        state.status !== 'authenticated' ? (
                          <Link className="button button-primary" to="/login">
                            Sign in to follow
                          </Link>
                        ) : owner ? (
                          <Link
                            className="button button-outline"
                            to="/studio/profile"
                          >
                            Edit creator page
                          </Link>
                        ) : (
                          !ownPageUnknown && (
                            <>
                              <FollowButton
                                slug={profile.slug}
                                following={profile.following}
                              />
                              <ReportControl
                                targetType="CREATOR"
                                targetId={profile.id}
                              />
                            </>
                          )
                        )
                      }
                    />
                    <PublicMembershipSection
                      key={profile.slug}
                      slug={profile.slug}
                      creatorName={profile.displayName}
                      owner={owner || ownPageUnknown}
                    />
                    <RecentCreatorPosts slug={profile.slug} />
                  </>
                );
              }}
            </ProfileQueryData>
          )}
        </div>
      </div>
    </PublicLayout>
  );
}
