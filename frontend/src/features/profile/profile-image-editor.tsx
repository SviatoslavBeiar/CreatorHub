import { useEffect, useRef, useState } from 'react';

import { Button } from '@/components/button';
import { ConfirmationDialog } from '@/components/confirmation-dialog';
import { FeedbackMessage } from '@/components/feedback-message';

import { profileErrorMessage } from './profile-errors';
import { ProfileImageView } from './profile-images';
import type { OwnProfile, ProfileImage } from './profile-model';
import { useProfileImageEditor } from './profile-queries';

const maxSize = { avatar: 5, cover: 10 };
const allowedTypes = new Set(['image/jpeg', 'image/png']);

export function ProfileImageEditor({
  profile,
  purpose,
}: {
  profile: OwnProfile;
  purpose: ProfileImage;
}) {
  const [preview, setPreview] = useState<{ file: File; url: string }>();
  const [feedback, setFeedback] = useState('');
  const [error, setError] = useState('');
  const [confirmRemoval, setConfirmRemoval] = useState(false);
  const upload = useProfileImageEditor(profile.id, purpose);
  const input = useRef<HTMLInputElement>(null);
  const url = purpose === 'avatar' ? profile.avatarUrl : profile.coverUrl;
  const name = purpose === 'avatar' ? 'Avatar' : 'Cover';
  useEffect(
    () => () => {
      if (preview) URL.revokeObjectURL(preview.url);
    },
    [preview],
  );

  function reset() {
    setPreview(undefined);
    if (input.current) input.current.value = '';
  }

  function select(chosen: File | undefined) {
    setFeedback('');
    setError('');
    if (!chosen) {
      reset();
    } else if (!allowedTypes.has(chosen.type) || chosen.size === 0) {
      reset();
      setError('Choose a non-empty JPEG or PNG image.');
    } else if (chosen.size > maxSize[purpose] * 1_048_576) {
      reset();
      setError(`${name} images can be up to ${maxSize[purpose]} MiB.`);
    } else {
      setPreview({ file: chosen, url: URL.createObjectURL(chosen) });
    }
  }

  async function send() {
    if (!preview || upload.isPending) return;
    setError('');
    setFeedback('');
    try {
      await upload.mutateAsync(preview.file);
      reset();
      setFeedback(`${name} updated.`);
    } catch (failure) {
      setError(profileErrorMessage(failure));
    }
  }

  return (
    <section
      className="surface profile-media-editor"
      aria-label={`${name} settings`}
    >
      <h2>{purpose === 'avatar' ? 'Profile avatar' : 'Cover image'}</h2>
      {preview ? (
        <span className={`profile-image profile-image-${purpose}`}>
          <img src={preview.url} alt={`${name} preview`} />
        </span>
      ) : (
        <ProfileImageView
          url={url}
          purpose={purpose}
          name={profile.displayName}
        />
      )}
      <label className="staff-field">
        {name} image
        <input
          ref={input}
          type="file"
          accept="image/jpeg,image/png"
          disabled={upload.isPending}
          onChange={(event) => select(event.currentTarget.files?.[0])}
        />
      </label>
      <p className="field-hint">JPEG or PNG, up to {maxSize[purpose]} MiB.</p>
      {error && <FeedbackMessage error>{error}</FeedbackMessage>}
      {feedback && <FeedbackMessage>{feedback}</FeedbackMessage>}
      <div className="button-row">
        <Button
          className="button-primary"
          disabled={!preview || upload.isPending}
          onClick={() => void send()}
        >
          {upload.isPending ? 'Saving image…' : `Upload ${purpose}`}
        </Button>
        {preview && (
          <Button
            className="button-outline"
            disabled={upload.isPending}
            onClick={() => reset()}
          >
            Cancel preview
          </Button>
        )}
        {url && (
          <Button
            className="button-outline"
            disabled={upload.isPending}
            onClick={() => setConfirmRemoval(true)}
          >
            Remove {purpose}
          </Button>
        )}
      </div>
      {confirmRemoval && (
        <ConfirmationDialog
          title={`Remove ${purpose}?`}
          description="Your profile will show the default image."
          confirmLabel={`Remove ${purpose}`}
          formatFailure={profileErrorMessage}
          action={async () => {
            await upload.mutateAsync(null);
            reset();
            setError('');
            setFeedback(`${name} removed.`);
          }}
          dismiss={() => setConfirmRemoval(false)}
        />
      )}
    </section>
  );
}
