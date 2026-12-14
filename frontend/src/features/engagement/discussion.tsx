import { useId, useState } from 'react';
import { Link } from 'react-router';

import { Button } from '@/components/button';
import { ConfirmationDialog } from '@/components/confirmation-dialog';
import { FeedbackMessage } from '@/components/feedback-message';
import { ProfileImageView } from '@/components/profile-image-view';
import { useAuth } from '@/features/auth/auth-context';
import { CreatorPagination } from '@/features/creator/creator-ui';
import { ProfileSkeleton } from '@/features/profile/profile-ui';

import {
  moderate,
  removeComment,
  sorts,
  type Comment,
  type Sort,
} from './engagement-api';
import { CommentForm } from './comment-form';
import { ReportControl } from '@/features/moderation/report-control';
import {
  engagementError,
  isDiscussionDenied,
  useCommentReaction,
  useDiscussion,
  useDiscussionWrite,
  useResetDiscussion,
} from './engagement-queries';

type Context = {
  postId: string;
  recover: () => void;
};

const commentActions = {
  pin: 'Pin comment',
  unpin: 'Unpin comment',
  hide: 'Hide comment',
  restore: 'Restore comment',
  delete: 'Delete comment',
} as const;
type Action = keyof typeof commentActions;

function Thread({ parent, context }: { parent: Comment; context: Context }) {
  const [page, setPage] = useState(0);
  const replies = useDiscussion(context.postId, page, 'OLDEST', parent.id);
  return (
    <div className="engagement-replies" aria-label="Replies">
      {replies.isPending ? (
        <ProfileSkeleton label="Loading replies…" />
      ) : replies.isError ? (
        <>
          <FeedbackMessage error>
            {engagementError(replies.error)}
          </FeedbackMessage>
          <Button
            className="button-outline"
            onClick={() => void replies.refetch()}
          >
            Retry replies
          </Button>
        </>
      ) : (
        <>
          {replies.data.items.length === 0 && (
            <p className="muted">No replies yet.</p>
          )}
          <div className="engagement-comments">
            {replies.data.items.map((reply) => (
              <CommentCard
                key={reply.id}
                comment={reply}
                context={context}
                reply
              />
            ))}
          </div>
          <CreatorPagination
            {...replies.data}
            update={setPage}
            label="Reply pages"
          />
        </>
      )}
    </div>
  );
}

function CommentCard({
  comment,
  context,
  reply = false,
}: {
  comment: Comment;
  context: Context;
  reply?: boolean;
}) {
  const { state } = useAuth();
  const { postId, recover } = context;
  const [editing, setEditing] = useState(false);
  const [expanded, setExpanded] = useState(false);
  const [replying, setReplying] = useState(false);
  const [confirm, setConfirm] = useState<'hide' | 'delete'>();
  const replyId = useId();
  const like = useCommentReaction(postId, comment.id, recover);
  const action = useDiscussionWrite(
    postId,
    `moderate-${comment.id}`,
    (token, operation: Action) =>
      operation === 'delete'
        ? removeComment(token, comment.id)
        : moderate(token, postId, comment.id, operation),
    recover,
  );
  const visible = comment.status === 'VISIBLE';
  const interactive = state.status === 'authenticated';
  const canReviewReplies = !reply && visible && comment.canHide;
  const time = new Date(comment.createdAt).toLocaleString(undefined, {
    dateStyle: 'medium',
    timeStyle: 'short',
  });
  const error = like.error || action.error;

  return (
    <article className="engagement-comment">
      {visible ? (
        <>
          <header className="engagement-author">
            <ProfileImageView
              url={comment.author.avatarUrl}
              purpose="avatar"
              name={comment.author.displayName}
              decorative
            />
            <div>
              <strong>{comment.author.displayName}</strong>
              <p className="muted">
                <time dateTime={comment.createdAt}>{time}</time>
                {comment.editedAt && (
                  <>
                    {' '}
                    ·{' '}
                    <span title={new Date(comment.editedAt).toLocaleString()}>
                      Edited
                    </span>
                  </>
                )}
              </p>
            </div>
            {comment.pinned && <span className="badge">Pinned</span>}
          </header>
          {editing && comment.body !== null && interactive ? (
            <CommentForm
              postId={postId}
              recover={recover}
              existing={{
                id: comment.id,
                version: comment.version,
                body: comment.body,
              }}
              cancel={() => setEditing(false)}
              finish={() => setEditing(false)}
            />
          ) : (
            <p className="engagement-body">{comment.body}</p>
          )}
        </>
      ) : (
        <p className="muted">
          {comment.status === 'DELETED' ? 'Comment deleted' : 'Comment hidden'}
        </p>
      )}
      <div className="button-row engagement-actions">
        {visible &&
          (interactive ? (
            <Button
              className="button-outline"
              aria-pressed={comment.liked}
              aria-label={comment.liked ? 'Unlike comment' : 'Like comment'}
              disabled={like.disabled}
              onClick={() =>
                void like
                  .run({ before: comment.liked, desired: !comment.liked })
                  .catch(() => undefined)
              }
            >
              {comment.liked ? 'Liked' : 'Like'} · {comment.likeCount}
            </Button>
          ) : (
            <span className="muted">
              {comment.likeCount} {comment.likeCount === 1 ? 'like' : 'likes'}
            </span>
          ))}
        {!reply && (comment.replyCount > 0 || canReviewReplies || expanded) && (
          <Button
            className="button-outline"
            aria-expanded={expanded}
            aria-controls={expanded ? replyId : undefined}
            onClick={() => {
              setExpanded(!expanded);
              setReplying(false);
            }}
          >
            {expanded
              ? 'Hide replies'
              : comment.replyCount > 0
                ? `View replies (${comment.replyCount})`
                : 'View replies'}
          </Button>
        )}
        {interactive && comment.canReply && !reply && !replying && (
          <Button
            className="button-outline"
            onClick={() => {
              setExpanded(true);
              setReplying(true);
            }}
          >
            Reply
          </Button>
        )}
        {interactive && comment.canEdit && !editing && (
          <Button className="button-outline" onClick={() => setEditing(true)}>
            Edit
          </Button>
        )}
        {interactive && comment.canDelete && (
          <Button
            className="button-outline"
            disabled={action.disabled}
            onClick={() => setConfirm('delete')}
          >
            Delete
          </Button>
        )}
        {interactive && comment.canHide && (
          <Button
            className="button-outline"
            disabled={action.disabled}
            onClick={() => setConfirm('hide')}
          >
            Hide comment
          </Button>
        )}
        {interactive && comment.canRestore && (
          <Button
            className="button-outline"
            disabled={action.disabled}
            onClick={() => void action.run('restore').catch(() => undefined)}
          >
            Restore comment
          </Button>
        )}
        {interactive && comment.canPin && (
          <Button
            className="button-outline"
            disabled={action.disabled}
            onClick={() =>
              void action
                .run(comment.pinned ? 'unpin' : 'pin')
                .catch(() => undefined)
            }
          >
            {comment.pinned ? 'Unpin comment' : 'Pin comment'}
          </Button>
        )}
        {visible && !comment.canEdit && (
          <ReportControl targetType="COMMENT" targetId={comment.id} />
        )}
      </div>
      {error && !confirm && <FeedbackMessage error>{error}</FeedbackMessage>}
      {!reply && expanded && (comment.replyCount > 0 || visible) && (
        <div id={replyId}>
          {replying && comment.canReply && interactive && (
            <CommentForm
              postId={postId}
              parentId={comment.id}
              recover={recover}
              cancel={() => setReplying(false)}
              finish={() => setReplying(false)}
            />
          )}
          {(comment.replyCount > 0 || canReviewReplies) && (
            <Thread parent={comment} context={context} />
          )}
        </div>
      )}
      {confirm && (
        <ConfirmationDialog
          title={commentActions[confirm]}
          confirmLabel={commentActions[confirm]}
          description={
            confirm === 'delete'
              ? 'Remove your comment from this discussion?'
              : 'Hide this comment from readers?'
          }
          action={async () => {
            await action.run(confirm);
          }}
          dismiss={() => setConfirm(undefined)}
          confirmDisabled={action.disabled}
          formatFailure={engagementError}
        />
      )}
    </article>
  );
}

export function Discussion({
  postId,
  postPath,
  recheckAccess,
}: {
  postId: string;
  postPath: string;
  recheckAccess: () => void;
}) {
  const { state } = useAuth();
  const recover = useResetDiscussion(postId, recheckAccess);
  const sortId = useId();
  const [page, setPage] = useState(0);
  const [sort, setSort] = useState<Sort>('NEWEST');
  const root = useDiscussion(postId, page, sort);
  const context = { postId, recover };

  return (
    <section
      className="surface engagement-discussion"
      id="post-discussion"
      aria-labelledby="post-discussion-title"
    >
      <div className="staff-list-heading">
        <h2 id="post-discussion-title">Discussion</h2>
        {!root.isError && (
          <div className="engagement-sort">
            <label htmlFor={sortId}>Sort comments</label>
            <select
              className="engagement-input"
              id={sortId}
              value={sort}
              onChange={(event) => {
                const value = event.currentTarget.value;
                if (
                  value === 'NEWEST' ||
                  value === 'OLDEST' ||
                  value === 'MOST_LIKED'
                ) {
                  setSort(value);
                  setPage(0);
                }
              }}
            >
              {Object.entries(sorts).map(([value, name]) => (
                <option key={value} value={value}>
                  {name}
                </option>
              ))}
            </select>
          </div>
        )}
      </div>
      {root.isPending ? (
        <ProfileSkeleton label="Loading discussion…" />
      ) : root.isError ? (
        <div>
          <FeedbackMessage error>
            {isDiscussionDenied(root.error)
              ? 'Discussion is unavailable.'
              : engagementError(root.error)}
          </FeedbackMessage>
          {!isDiscussionDenied(root.error) && (
            <Button
              className="button-outline"
              onClick={() => void root.refetch()}
            >
              Retry discussion
            </Button>
          )}
        </div>
      ) : (
        <>
          {state.status === 'authenticated' ? (
            <CommentForm postId={postId} recover={recover} />
          ) : (
            <Link
              className="text-link justify-self-start"
              to="/login"
              state={{ callback: postPath }}
            >
              Sign in to comment
            </Link>
          )}
          {!root.data.items.length && !root.data.pinned && (
            <p className="muted">No comments on this page.</p>
          )}
          <div className="engagement-comments">
            {root.data.pinned && (
              <CommentCard
                key={root.data.pinned.id}
                comment={root.data.pinned}
                context={context}
              />
            )}
            {root.data.items
              .filter((comment) => comment.id !== root.data.pinned?.id)
              .map((comment) => (
                <CommentCard
                  key={comment.id}
                  comment={comment}
                  context={context}
                />
              ))}
          </div>
          <CreatorPagination
            {...root.data}
            update={setPage}
            label="Discussion pages"
          />
        </>
      )}
    </section>
  );
}
