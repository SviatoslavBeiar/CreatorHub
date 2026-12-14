import { Link, useParams, useSearchParams } from 'react-router';

import { PublicLayout } from '@/components/public-layout';
import { useAuth } from '@/features/auth/auth-context';
import {
  membershipNeedsPayment,
  pendingMembershipCheckout,
} from '@/features/billing/billing-display';
import { useMemberships } from '@/features/billing/subscription-queries';
import { useOwnCreator } from '@/features/creator/creator-queries';
import { CreatorPagination } from '@/features/creator/creator-ui';
import { FollowButton } from '@/features/creator/follow-button';
import { Discussion } from '@/features/engagement/discussion';
import {
  useEngagement,
  useResetDiscussion,
} from '@/features/engagement/engagement-queries';
import { PostEngagementBar } from '@/features/engagement/post-engagement';
import { ReportControl } from '@/features/moderation/report-control';
import { PostAttachments } from '@/features/media/media-delivery';
import { usePublicMemberships } from '@/features/membership/membership-queries';
import type { PublicPostDetail } from '@/features/post/post-api';
import {
  PostAuthor,
  PostCards,
  PostDate,
  PostTags,
} from '@/features/post/post-cards';
import { isConcealedPost, postError } from '@/features/post/post-errors';
import { audienceLabels } from '@/features/post/post-model';
import {
  useCreatorPosts,
  useFollowingFeed,
  usePublicPost,
} from '@/features/post/post-queries';
import { RichTextRenderer } from '@/features/post/rich-text';
import { ProfileQueryData } from '@/features/profile/profile-ui';
import '@/styles/public-experience.css';

function usePostPagination() {
  const [parameters, setParameters] = useSearchParams();
  const rawPage = Number(parameters.get('page'));
  const page =
    Number.isSafeInteger(rawPage) && rawPage >= 0 && rawPage <= 100_000
      ? rawPage
      : 0;
  return {
    page,
    tag: parameters.get('tag')?.trim() ?? '',
    update(next: number) {
      const search = new URLSearchParams(parameters);
      if (next) search.set('page', String(next));
      else search.delete('page');
      setParameters(search);
    },
  };
}

function PostUnavailable({ title }: { title: string }) {
  return (
    <section className="surface">
      <header className="page-heading">
        <h1>{title}</h1>
        <p>Check the address or explore another creator.</p>
      </header>
      <Link className="button button-outline" to="/discover/creators">
        Discover creators
      </Link>
    </section>
  );
}

function ReaderLayout({ children }: { children: React.ReactNode }) {
  return (
    <PublicLayout>
      <div className="container profile-public-area reader-layout">
        <div className="page-stack profile-page">{children}</div>
      </div>
    </PublicLayout>
  );
}

export function CreatorTimelinePage() {
  const { creatorSlug = '' } = useParams();
  const { page, tag, update } = usePostPagination();
  const query = useCreatorPosts(creatorSlug, page, tag);
  const ownerLink = `/c/${encodeURIComponent(creatorSlug)}`;
  return (
    <ReaderLayout>
      {isConcealedPost(query.error) ? (
        <PostUnavailable title="Creator timeline unavailable" />
      ) : (
        <>
          <Link className="text-link justify-self-start" to={ownerLink}>
            Back to creator page
          </Link>
          <header className="page-heading">
            <h1>Creator posts</h1>
          </header>
          {tag && (
            <p className="post-meta">
              Showing posts tagged <strong>{tag}</strong>
              <Link className="text-link" to={`${ownerLink}/posts`}>
                Clear tag filter
              </Link>
            </p>
          )}
          <ProfileQueryData
            query={query}
            loading="Loading creator posts…"
            formatFailure={postError}
          >
            {(result) => (
              <>
                {result.items.length > 0 ? (
                  <PostCards posts={result.items} showCreators />
                ) : (
                  <p className="surface">
                    There are no posts to show on this page.
                  </p>
                )}
                <CreatorPagination
                  {...result}
                  label="Creator timeline pages"
                  update={update}
                />
              </>
            )}
          </ProfileQueryData>
        </>
      )}
    </ReaderLayout>
  );
}

function LockedMembership({ post }: { post: PublicPostDetail }) {
  const { state } = useAuth();
  const membershipQuery = useMemberships(0, post.creator.slug);
  const membership = membershipQuery.data?.items[0];
  const checkout = membership && pendingMembershipCheckout(membership);
  const offers = usePublicMemberships(
    post.creator.slug,
    state.status === 'authenticated' &&
      membershipQuery.isSuccess &&
      !membership,
  );
  const selected = post.audience === 'SELECTED_TIERS';
  const creatorPath = `/c/${encodeURIComponent(post.creator.slug)}`;
  const available = offers.data?.some(
    (tier) =>
      (!selected ||
        post.requiredTiers.some((required) => required.id === tier.id)) &&
      (tier.monthlyPrice?.checkoutAvailable ||
        tier.yearlyPrice?.checkoutAvailable),
  );

  return (
    <>
      <p>
        {selected
          ? 'A paid membership in one of the selected tiers is required.'
          : 'A current paid membership with this creator is required.'}
      </p>
      {selected && post.requiredTiers.length > 0 && (
        <ul aria-label="Qualifying published tiers">
          {post.requiredTiers.map((tier) => (
            <li key={tier.id}>{tier.name}</li>
          ))}
        </ul>
      )}
      {state.status === 'guest' ? (
        <Link
          className="button button-primary justify-self-start"
          to="/login"
          state={{
            callback: `${creatorPath}/posts/${encodeURIComponent(post.slug)}`,
          }}
        >
          Sign in to view
        </Link>
      ) : checkout ? (
        <>
          <p>
            CreatorHub is waiting for verified payment and current paid
            coverage.
          </p>
          <Link className="button button-outline" to={checkout}>
            View checkout
          </Link>
        </>
      ) : membership ? (
        <>
          <p>
            {membershipNeedsPayment(membership)
              ? 'Review your payment status and update your payment method if needed.'
              : 'Review your plan and verified coverage. A membership may cover a different tier or billing period.'}
          </p>
          <Link
            className="button button-outline"
            to={`/settings/memberships/${membership.id}`}
          >
            {membershipNeedsPayment(membership)
              ? 'Resolve payment issue'
              : 'Manage membership'}
          </Link>
        </>
      ) : state.status !== 'authenticated' || membershipQuery.isError ? (
        <Link className="button button-outline" to="/settings/memberships">
          Check your memberships
        </Link>
      ) : membershipQuery.isPending || offers.isPending ? (
        <p role="status">Checking membership options…</p>
      ) : available ? (
        <Link
          className="button button-primary"
          to={`${creatorPath}#creator-memberships`}
        >
          Choose membership
        </Link>
      ) : (
        <p>No qualifying membership is available for purchase.</p>
      )}
    </>
  );
}

function Reader({
  post,
  recheckAccess,
}: {
  post: PublicPostDetail;
  recheckAccess: () => void;
}) {
  const { state } = useAuth();
  const own = useOwnCreator(post.audience === 'FOLLOWERS_ONLY');
  const viewer = state.status === 'authenticated';
  const ownsPost = own.data?.slug === post.creator.slug;
  const canFollow =
    viewer &&
    !ownsPost &&
    (!state.user.roles.includes('CREATOR') ||
      own.isSuccess ||
      isConcealedPost(own.error));
  const followerAudience = post.audience === 'FOLLOWERS_ONLY';
  const creatorPath = `/c/${encodeURIComponent(post.creator.slug)}`;
  const postPath = `${creatorPath}/posts/${encodeURIComponent(post.slug)}`;
  const engagement = useEngagement([post.id]);
  const recoverEngagement = useResetDiscussion(post.id, recheckAccess);
  return (
    <>
      <article className="surface post-reader">
        <PostAuthor creator={post.creator} />
        <div className="post-meta">
          <PostDate value={post.publishedAt} />
          <span className="badge">{audienceLabels[post.audience]}</span>
        </div>
        <h1>{post.title}</h1>
        <PostTags tags={post.tags} creatorSlug={post.creator.slug} />
        {post.teaser && <p className="post-teaser">{post.teaser}</p>}
        {post.access === 'LOCKED' ? (
          <section className="post-locked" aria-labelledby="locked-post-title">
            <h2 id="locked-post-title">This post is locked</h2>
            {followerAudience ? (
              <>
                <p>Follow this creator to read the full post.</p>
                {canFollow && (
                  <FollowButton
                    slug={post.creator.slug}
                    following={post.following}
                  />
                )}
                {!viewer && (
                  <Link
                    className="button button-primary justify-self-start"
                    to="/login"
                  >
                    Sign in to follow
                  </Link>
                )}
              </>
            ) : (
              <LockedMembership post={post} />
            )}
          </section>
        ) : (
          <>
            <RichTextRenderer content={post.content} />
            <PostAttachments
              attachments={post.attachments}
              publicPost={{
                creatorSlug: post.creator.slug,
                postSlug: post.slug,
              }}
              onAccessDenied={recheckAccess}
            />
            {followerAudience && canFollow && (
              <FollowButton
                slug={post.creator.slug}
                following={post.following}
              />
            )}
          </>
        )}
        <PostEngagementBar
          postId={post.id}
          postPath={postPath}
          fullAccess={post.access === 'FULL_ACCESS'}
          status={engagement.isSuccess ? engagement.data[0] : undefined}
          onAccessDenied={recoverEngagement}
        />
        <div className="button-row">
          <Link className="text-link" to={`${creatorPath}/posts`}>
            More from this creator
          </Link>
          {post.access === 'FULL_ACCESS' && !ownsPost && (
            <ReportControl targetType="POST" targetId={post.id} />
          )}
        </div>
      </article>
      {post.access === 'FULL_ACCESS' && (
        <Discussion
          key={post.id}
          postId={post.id}
          postPath={postPath}
          recheckAccess={recheckAccess}
        />
      )}
    </>
  );
}

export function PublicPostPage() {
  const { creatorSlug = '', postSlug = '' } = useParams();
  const query = usePublicPost(creatorSlug, postSlug);
  return (
    <ReaderLayout>
      {isConcealedPost(query.error) ? (
        <PostUnavailable title="Post unavailable" />
      ) : (
        <ProfileQueryData
          query={query}
          loading="Loading post…"
          formatFailure={postError}
        >
          {(post) => (
            <Reader
              post={post}
              recheckAccess={() => void query.refetch({ cancelRefetch: false })}
            />
          )}
        </ProfileQueryData>
      )}
    </ReaderLayout>
  );
}

export function FollowingFeedPage() {
  const { page, update } = usePostPagination();
  const query = useFollowingFeed(page);
  return (
    <div className="page-stack profile-page member-feed">
      <header className="page-heading">
        <h1>Following feed</h1>
        <p>Recent posts from the creators you follow.</p>
      </header>
      <Link className="text-link justify-self-start" to="/following">
        See everyone you follow
      </Link>
      <ProfileQueryData
        query={query}
        loading="Loading your following feed…"
        formatFailure={postError}
      >
        {(result) => (
          <>
            {result.items.length > 0 ? (
              <PostCards posts={result.items} showCreators />
            ) : (
              <section className="creator-results-empty">
                <h2>No posts to show</h2>
                <p>Follow creators to see their published posts here.</p>
                <Link
                  className="button button-outline justify-self-start"
                  to="/discover/creators"
                >
                  Discover creators
                </Link>
              </section>
            )}
            <CreatorPagination
              {...result}
              label="Following feed pages"
              update={update}
            />
          </>
        )}
      </ProfileQueryData>
    </div>
  );
}
