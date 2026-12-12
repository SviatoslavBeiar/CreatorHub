import { Link } from 'react-router';

import { ProfileImageView } from '@/components/profile-image-view';
import { PostEngagementBar } from '@/features/engagement/post-engagement';
import { useEngagement } from '@/features/engagement/engagement-queries';
import { ProfileQueryData } from '@/features/profile/profile-ui';

import type { CreatorIdentity, PublicPost } from './post-api';
import { postError } from './post-errors';
import { audienceLabels } from './post-model';
import { useCreatorPosts } from './post-queries';

export function PostDate({ value }: { value: string }) {
  return (
    <time dateTime={value}>
      {new Date(value).toLocaleDateString(undefined, { dateStyle: 'medium' })}
    </time>
  );
}

export function PostAuthor({ creator }: { creator: CreatorIdentity }) {
  return (
    <Link className="post-author" to={`/c/${encodeURIComponent(creator.slug)}`}>
      <ProfileImageView
        url={creator.avatarUrl}
        purpose="avatar"
        name={creator.displayName}
        context="Creator"
        decorative
      />
      {creator.displayName}
    </Link>
  );
}

export function PostTags({
  tags,
  creatorSlug,
}: {
  tags: string[];
  creatorSlug?: string;
}) {
  if (tags.length === 0) return null;
  return (
    <ul className="post-tags" aria-label="Post tags">
      {tags.map((tag) => (
        <li key={tag}>
          {creatorSlug ? (
            <Link
              className="badge"
              to={`/c/${encodeURIComponent(creatorSlug)}/posts?${new URLSearchParams({ tag })}`}
            >
              {tag}
            </Link>
          ) : (
            <span className="badge">{tag}</span>
          )}
        </li>
      ))}
    </ul>
  );
}

export function PostCards({
  posts,
  showCreators = false,
  heading: Heading = 'h2',
}: {
  posts: PublicPost[];
  showCreators?: boolean;
  heading?: 'h2' | 'h3';
}) {
  const engagement = useEngagement(posts.map((post) => post.id));
  const status = new Map(
    engagement.isSuccess
      ? engagement.data.map((entry) => [entry.postId, entry])
      : [],
  );
  return (
    <div className="post-cards">
      {posts.map((post) => {
        const path = `/c/${encodeURIComponent(post.creator.slug)}/posts/${encodeURIComponent(post.slug)}`;
        return (
          <article className="surface post-card" key={post.id}>
            {showCreators && <PostAuthor creator={post.creator} />}
            <div className="post-meta">
              <PostDate value={post.publishedAt} />
              <span className="badge">{audienceLabels[post.audience]}</span>
              {post.access === 'LOCKED' && (
                <span className="badge post-access-label">Locked</span>
              )}
            </div>
            <Heading>
              <Link className="post-title-link" to={path}>
                {post.title}
              </Link>
            </Heading>
            {post.teaser && <p className="post-teaser">{post.teaser}</p>}
            <PostTags tags={post.tags} creatorSlug={post.creator.slug} />
            <PostEngagementBar
              postId={post.id}
              postPath={path}
              fullAccess={post.access === 'FULL_ACCESS'}
              status={status.get(post.id)}
            />
          </article>
        );
      })}
    </div>
  );
}

export function RecentCreatorPosts({ slug }: { slug: string }) {
  const query = useCreatorPosts(slug, 0);
  return (
    <section
      className="creator-recent-posts"
      aria-labelledby="creator-recent-posts"
    >
      <div className="staff-list-heading">
        <h2 id="creator-recent-posts">Recent posts</h2>
        <Link className="text-link" to={`/c/${encodeURIComponent(slug)}/posts`}>
          View all posts
        </Link>
      </div>
      <ProfileQueryData
        query={query}
        loading="Loading recent posts…"
        formatFailure={postError}
      >
        {({ items }) =>
          items.length ? (
            <PostCards posts={items.slice(0, 3)} heading="h3" />
          ) : (
            <p className="creator-results-empty">
              No posts have been published yet.
            </p>
          )
        }
      </ProfileQueryData>
    </section>
  );
}
