import { Link, useParams, useSearchParams } from 'react-router';

import { PublicLayout } from '@/components/public-layout';
import { useAuth } from '@/features/auth/auth-context';
import { useOwnCreator } from '@/features/creator/creator-queries';
import { CreatorPagination } from '@/features/creator/creator-ui';
import { FollowButton } from '@/features/creator/follow-button';
import { PostAttachments } from '@/features/media/media-delivery';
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
      <div className="container profile-public-area">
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

function Reader({
  post,
  checking,
}: {
  post: PublicPostDetail;
  checking: boolean;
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
  return (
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
        <section className="post-locked">
          <h2>This post is locked</h2>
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
            <>
              <p>Paid membership access is not available yet.</p>
              <Link
                className="text-link"
                to={`${creatorPath}#creator-memberships`}
              >
                View creator memberships
              </Link>
            </>
          )}
        </section>
      ) : (
        <>
          {checking && post.audience !== 'PUBLIC' ? (
            <p role="status">Checking post access…</p>
          ) : (
            <>
              <RichTextRenderer content={post.content} />
              <PostAttachments
                attachments={post.attachments}
                publicPost={{
                  creatorSlug: post.creator.slug,
                  postSlug: post.slug,
                }}
              />
            </>
          )}
          {followerAudience && canFollow && (
            <FollowButton slug={post.creator.slug} following={post.following} />
          )}
        </>
      )}
      <Link
        className="text-link justify-self-start"
        to={`${creatorPath}/posts`}
      >
        More from this creator
      </Link>
    </article>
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
          {(post) => <Reader post={post} checking={query.isRefetching} />}
        </ProfileQueryData>
      )}
    </ReaderLayout>
  );
}

export function FollowingFeedPage() {
  const { page, update } = usePostPagination();
  const query = useFollowingFeed(page);
  return (
    <div className="page-stack profile-page">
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
              <section className="surface">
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
