import { useState } from 'react';

import { Button } from '@/components/button';
import { ConfirmationDialog } from '@/components/confirmation-dialog';
import { FeedbackMessage } from '@/components/feedback-message';
import {
  lifecycle,
  remove,
  type LifecycleAction,
  type OwnerPost,
  type OwnerPostDetail,
} from './post-api';
import { postError } from './post-errors';
import { usePostWrite } from './post-queries';

type Action = LifecycleAction | 'delete';
const actionLabels = {
  publish: [
    'Publish post',
    'This post will appear when your creator page is public. The audience remains in effect.',
    'Post published.',
  ],
  unpublish: [
    'Withdraw post',
    'This post will disappear from your public page and the following feed.',
    'Post withdrawn.',
  ],
  archive: [
    'Archive post',
    'This keeps the post for your records and removes it from public view. You cannot edit it after archiving.',
    'Post archived.',
  ],
  delete: [
    'Delete draft',
    'This permanently deletes the draft and its content.',
    'Draft deleted.',
  ],
} as const;

export function PostActions({
  post,
  onDelete,
  onChange,
}: {
  post: OwnerPost | OwnerPostDetail;
  onDelete?: () => void;
  onChange?: (updated: OwnerPostDetail) => void;
}) {
  const [action, setAction] = useState<Action>();
  const [notice, setNotice] = useState('');
  const write = usePostWrite(async (token, requested: Action) => {
    if (requested === 'delete') {
      await remove(token, post);
      return;
    }
    return lifecycle(token, post, requested);
  });
  const available: Action[] = [];
  if (post.status === 'DRAFT' || post.status === 'UNPUBLISHED')
    available.push('publish');
  if (post.status === 'PUBLISHED') available.push('unpublish');
  if (post.status === 'PUBLISHED' || post.status === 'UNPUBLISHED')
    available.push('archive');
  if (post.status === 'DRAFT' && post.firstPublishedAt === null)
    available.push('delete');
  return (
    <>
      {available.length > 0 && (
        <div className="button-row" aria-label="Post publication controls">
          {available.map((entry) => (
            <Button
              key={entry}
              className={
                entry === 'publish' ? 'button-primary' : 'button-outline'
              }
              disabled={
                write.isPending ||
                (entry === 'publish' &&
                  'readiness' in post &&
                  post.readiness.length > 0)
              }
              onClick={() => setAction(entry)}
            >
              {actionLabels[entry][0]}
            </Button>
          ))}
        </div>
      )}
      {notice && <FeedbackMessage>{notice}</FeedbackMessage>}
      {action && (
        <ConfirmationDialog
          title={`${actionLabels[action][0]}?`}
          description={actionLabels[action][1]}
          confirmLabel={actionLabels[action][0]}
          formatFailure={postError}
          dismiss={() => setAction(undefined)}
          action={async () => {
            const result = await write.mutateAsync(action);
            setNotice(actionLabels[action][2]);
            if (result) onChange?.(result);
            else onDelete?.();
          }}
        />
      )}
    </>
  );
}

export function PostReadiness({ missing }: { missing: string[] }) {
  return (
    <section className="surface" aria-label="Publication checklist">
      <h2>Publication checklist</h2>
      {missing.length ? (
        <ul className="creator-checklist">
          {missing.map((item) => (
            <li key={item}>{item}</li>
          ))}
        </ul>
      ) : (
        <p>This post is ready to publish.</p>
      )}
    </section>
  );
}
