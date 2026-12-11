import { Link } from 'react-router';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import { useAuth } from '@/features/auth/auth-context';

import type { Engagement } from './engagement-api';
import { usePostReaction } from './engagement-queries';

export function PostEngagementBar({
  postId,
  postPath,
  fullAccess,
  status,
  onAccessDenied,
}: {
  postId: string;
  postPath: string;
  fullAccess: boolean;
  status?: Engagement;
  onAccessDenied?: () => void;
}) {
  const { state } = useAuth();
  const like = usePostReaction(postId, 'like', onAccessDenied);
  const save = usePostReaction(postId, 'bookmark', onAccessDenied);
  if (!status || state.status === 'loading') return null;
  const interactive = state.status === 'authenticated';
  const canDiscuss = fullAccess && status.commentCount !== undefined;
  const canLike = fullAccess && status.likeCount !== undefined;
  const error = like.error || save.error;

  return (
    <div className="engagement-bar" aria-label="Post engagement">
      <div className="button-row">
        {canLike &&
          (interactive ? (
            <Button
              className="button-outline"
              aria-pressed={status.liked}
              aria-label={status.liked ? 'Unlike post' : 'Like post'}
              disabled={like.disabled}
              onClick={() =>
                void like
                  .run({ before: status.liked, desired: !status.liked })
                  .catch(() => undefined)
              }
            >
              {status.liked ? 'Liked' : 'Like'} · {status.likeCount}
            </Button>
          ) : (
            <span>
              {status.likeCount} {status.likeCount === 1 ? 'like' : 'likes'}
            </span>
          ))}
        {canDiscuss && (
          <a className="text-link" href={`${postPath}#post-discussion`}>
            {status.commentCount}{' '}
            {status.commentCount === 1 ? 'comment' : 'comments'}
          </a>
        )}
        {interactive ? (
          <Button
            className="button-outline"
            aria-pressed={status.bookmarked}
            disabled={save.disabled}
            onClick={() =>
              void save
                .run({ before: status.bookmarked, desired: !status.bookmarked })
                .catch(() => undefined)
            }
          >
            {status.bookmarked ? 'Remove bookmark' : 'Save post'}
          </Button>
        ) : (
          <Link
            className="text-link"
            to="/login"
            state={{ callback: postPath }}
          >
            {canLike ? 'Sign in to like or save' : 'Sign in to save'}
          </Link>
        )}
      </div>
      {error && <FeedbackMessage error>{error}</FeedbackMessage>}
    </div>
  );
}
