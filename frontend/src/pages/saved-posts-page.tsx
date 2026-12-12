import { Link, useSearchParams } from 'react-router';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import { CreatorPagination } from '@/features/creator/creator-ui';
import type { Bookmark } from '@/features/engagement/engagement-api';
import {
  engagementError,
  useBookmarks,
  usePostReaction,
} from '@/features/engagement/engagement-queries';
import { PostAuthor, PostDate } from '@/features/post/post-cards';
import { audienceLabels } from '@/features/post/post-model';
import { ProfileQueryData } from '@/features/profile/profile-ui';
import '@/styles/public-experience.css';

function SavedCard({ item }: { item: Bookmark }) {
  const { post } = item;
  const remove = usePostReaction(item.postId, 'bookmark');
  return (
    <article className="surface post-card">
      {post ? (
        <>
          <PostAuthor creator={post.creator} />
          <div className="post-meta">
            <span className="badge">{audienceLabels[post.audience]}</span>
            {!post.fullAccess && (
              <span className="badge post-access-label">Locked</span>
            )}
          </div>
          <h2>
            <Link
              className="post-title-link"
              to={`/c/${encodeURIComponent(post.creator.slug)}/posts/${encodeURIComponent(post.slug)}`}
            >
              {post.title}
            </Link>
          </h2>
          {post.teaser && <p className="post-teaser">{post.teaser}</p>}
          {!post.fullAccess && (
            <p className="muted">
              Open the post to see the current access requirements.
            </p>
          )}
        </>
      ) : (
        <>
          <h2>Post unavailable</h2>
          <p className="muted">This post is no longer available to view.</p>
        </>
      )}
      <div className="button-row">
        <span className="muted">
          Saved <PostDate value={item.savedAt} />
        </span>
        <Button
          className="button-outline"
          disabled={remove.disabled}
          onClick={() =>
            void remove
              .run({ before: true, desired: false })
              .catch(() => undefined)
          }
        >
          Remove bookmark
        </Button>
      </div>
      {remove.error && <FeedbackMessage error>{remove.error}</FeedbackMessage>}
    </article>
  );
}

export function SavedPostsPage() {
  const [params, setParams] = useSearchParams();
  const rawPage = Number(params.get('page'));
  const page =
    Number.isSafeInteger(rawPage) && rawPage >= 0 && rawPage <= 100_000
      ? rawPage
      : 0;
  const query = useBookmarks(page);
  function update(next: number) {
    setParams(next > 0 ? { page: String(next) } : {});
  }
  return (
    <div className="page-stack profile-page member-feed saved-posts">
      <header className="page-heading">
        <h1>Saved posts</h1>
        <p>Revisit posts you’ve bookmarked. Only you can see this list.</p>
      </header>
      <ProfileQueryData
        query={query}
        loading="Loading saved posts…"
        formatFailure={engagementError}
      >
        {(result) => (
          <>
            {result.items.length > 0 ? (
              <div className="post-cards">
                {result.items.map((item) => (
                  <SavedCard key={item.postId} item={item} />
                ))}
              </div>
            ) : result.total === 0 ? (
              <section className="creator-results-empty">
                <h2>No saved posts yet</h2>
                <p>Save a post to find it here later.</p>
                <Link className="button button-outline" to="/discover/creators">
                  Discover creators
                </Link>
              </section>
            ) : (
              <p>No saved posts on this page.</p>
            )}
            <CreatorPagination
              {...result}
              update={update}
              label="Saved post pages"
            />
          </>
        )}
      </ProfileQueryData>
    </div>
  );
}
