import { useId, useRef, useState, type FormEvent } from 'react';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';

import { writeComment } from './engagement-api';
import { useDiscussionWrite } from './engagement-queries';

const commentLimit = 2000;

export function CommentForm({
  postId,
  recover,
  parentId,
  existing,
  cancel,
  finish,
}: {
  postId: string;
  recover: () => void;
  parentId?: string;
  existing?: { id: string; version: number; body: string };
  cancel?: () => void;
  finish?: () => void;
}) {
  const field = useId();
  const [original] = useState(existing);
  const [text, setText] = useState(original?.body ?? '');
  const [validation, setValidation] = useState('');
  const submission = useRef<{ id: string; body: string } | undefined>(
    undefined,
  );
  const count = Array.from(text.trim()).length;
  const label = original
    ? 'Edit comment'
    : parentId
      ? 'Write a reply'
      : 'Write a comment';
  const save = useDiscussionWrite(
    postId,
    original?.id ?? parentId ?? 'root',
    (token, input: Parameters<typeof writeComment>[2]) =>
      writeComment(token, postId, input),
    recover,
  );

  async function submit(event: FormEvent) {
    event.preventDefault();
    if (!count || count > commentLimit) {
      setValidation(
        `Enter a comment between 1 and ${commentLimit.toLocaleString()} characters.`,
      );
      return;
    }
    setValidation('');
    const body = text.trim();
    if (!submission.current || submission.current.body !== body) {
      submission.current = { id: crypto.randomUUID(), body };
    }
    try {
      const completed = await save.run(
        original
          ? { id: original.id, version: original.version, body }
          : { ...submission.current, parentId },
      );
      if (completed) {
        submission.current = undefined;
        setText('');
        finish?.();
      }
    } catch {
      // The write hook presents the failure and preserves this input for retry.
    }
  }

  return (
    <form className="engagement-form" onSubmit={(event) => void submit(event)}>
      <label htmlFor={field}>{label}</label>
      <textarea
        id={field}
        className="engagement-input"
        value={text}
        rows={3}
        aria-describedby={`${field}-limit`}
        aria-invalid={Boolean(validation)}
        disabled={save.disabled}
        onChange={(event) => {
          setText(event.currentTarget.value);
          setValidation('');
        }}
      />
      <small id={`${field}-limit`} className="muted">
        {count.toLocaleString()} / {commentLimit.toLocaleString()} characters
      </small>
      {(validation || save.error) && (
        <FeedbackMessage error>{validation || save.error}</FeedbackMessage>
      )}
      <div className="button-row">
        <Button
          type="submit"
          className="button-primary"
          disabled={save.disabled}
        >
          {original ? 'Save changes' : parentId ? 'Post reply' : 'Post comment'}
        </Button>
        {cancel && (
          <Button
            className="button-outline"
            disabled={save.disabled}
            onClick={cancel}
          >
            Cancel
          </Button>
        )}
      </div>
    </form>
  );
}
