import { useEffect, useRef, useState } from 'react';
import { useBlocker, type Blocker } from 'react-router';

import { Button } from '@/components/button';
import { ConfirmationDialog } from '@/components/confirmation-dialog';
import { FeedbackMessage } from '@/components/feedback-message';
import { ApiError } from '@/shared/api/problem-details';

import { profileErrorMessage } from './profile-errors';
import {
  isSocialPlatform,
  platformNames,
  socialPlatforms,
  type OwnProfile,
  type SocialLink,
} from './profile-model';
import { useProfileEditor } from './profile-queries';
import {
  draftFrom,
  profilePatch,
  unchangedDraft,
  type ProfileDraft,
} from './profile-validation';

function UnsavedChangesDialog({
  blocker,
}: {
  blocker: Extract<Blocker, { state: 'blocked' }>;
}) {
  const leaving = useRef(false);
  return (
    <ConfirmationDialog
      title="Discard unsaved profile changes?"
      description="Your edits will be lost if you leave this page."
      confirmLabel="Discard changes"
      action={async () => {
        leaving.current = true;
        blocker.proceed();
      }}
      dismiss={() => {
        if (!leaving.current) blocker.reset();
      }}
    />
  );
}

function SocialLinkFields({
  links,
  update,
  invalid,
}: {
  links: SocialLink[];
  update: (links: SocialLink[]) => void;
  invalid: boolean;
}) {
  function change(index: number, patch: Partial<SocialLink>) {
    update(
      links.map((link, position) =>
        position === index ? { ...link, ...patch } : link,
      ),
    );
  }

  return (
    <fieldset className="profile-link-editor">
      <legend>Social links</legend>
      {links.map((entry, index) => (
        <div className="profile-link-row" key={index}>
          <label className="staff-field">
            Platform {index + 1}
            <select
              value={entry.platform}
              onChange={(event) => {
                const platform = event.currentTarget.value;
                if (isSocialPlatform(platform)) change(index, { platform });
              }}
            >
              {socialPlatforms.map((platform) => (
                <option key={platform} value={platform}>
                  {platformNames[platform]}
                </option>
              ))}
            </select>
          </label>
          <label className="staff-field">
            URL {index + 1}
            <input
              type="url"
              aria-invalid={invalid}
              value={entry.url}
              placeholder="https://example.com"
              maxLength={2048}
              onChange={(event) =>
                change(index, { url: event.currentTarget.value })
              }
            />
          </label>
          <Button
            className="button-outline"
            aria-label={`Remove social link ${index + 1}`}
            onClick={() =>
              update(links.filter((_, position) => position !== index))
            }
          >
            Remove
          </Button>
        </div>
      ))}
      <div>
        <Button
          className="button-outline"
          disabled={links.length >= 8}
          onClick={() => update([...links, { platform: 'WEBSITE', url: '' }])}
        >
          Add social link
        </Button>
      </div>
    </fieldset>
  );
}

export function ProfileEditForm({ profile }: { profile: OwnProfile }) {
  const [saved, setSaved] = useState(() => draftFrom(profile));
  const [draft, setDraft] = useState(saved);
  const [error, setError] = useState('');
  const [invalid, setInvalid] = useState<keyof ProfileDraft>();
  const [feedback, setFeedback] = useState('');
  const edit = useProfileEditor(profile.id);
  const dirty = !unchangedDraft(draft, saved);
  const blocker = useBlocker(dirty);
  useEffect(() => {
    if (!dirty) return;
    const warn = (event: BeforeUnloadEvent) => {
      event.preventDefault();
      event.returnValue = '';
    };
    window.addEventListener('beforeunload', warn);
    return () => window.removeEventListener('beforeunload', warn);
  }, [dirty]);

  function update<K extends keyof ProfileDraft>(
    name: K,
    value: ProfileDraft[K],
  ) {
    setDraft((current) => ({ ...current, [name]: value }));
    setError('');
    setInvalid(undefined);
    setFeedback('');
  }

  async function submit() {
    if (edit.isPending) return;
    setError('');
    setFeedback('');
    const result = profilePatch(draft, saved);
    if ('error' in result) {
      setError(result.error);
      setInvalid(result.field);
      document.getElementById(`profile-${result.field}`)?.focus();
      return;
    }
    if (Object.keys(result.patch).length === 0) {
      setDraft(saved);
      return;
    }
    try {
      const current = draftFrom(await edit.mutateAsync(result.patch));
      setDraft(current);
      setSaved(current);
      setFeedback('Profile saved.');
    } catch (failure) {
      setError(profileErrorMessage(failure));
      if (
        failure instanceof ApiError &&
        failure.problem?.code === 'username_unavailable'
      ) {
        setInvalid('username');
        document.getElementById('profile-username')?.focus();
      }
    }
  }

  return (
    <section className="surface" aria-label="Profile details">
      <h2>Profile details</h2>
      <form
        className="profile-form"
        noValidate
        onSubmit={(event) => {
          event.preventDefault();
          void submit();
        }}
      >
        <fieldset className="profile-form" disabled={edit.isPending}>
          <div className="profile-form-grid">
            <label className="staff-field">
              Display name
              <input
                id="profile-displayName"
                value={draft.displayName}
                maxLength={100}
                required
                autoComplete="nickname"
                aria-invalid={invalid === 'displayName'}
                onChange={(event) =>
                  update('displayName', event.currentTarget.value)
                }
              />
            </label>
            <label className="staff-field">
              Username
              <input
                id="profile-username"
                value={draft.username}
                maxLength={32}
                required
                autoComplete="username"
                aria-invalid={invalid === 'username'}
                aria-describedby="profile-username-hint"
                onChange={(event) =>
                  update('username', event.currentTarget.value)
                }
              />
            </label>
          </div>
          <p className="field-hint" id="profile-username-hint">
            3 to 32 letters, numbers, or underscores. Changing your username
            retires the old profile URL.
          </p>
          <div className="staff-field">
            <label htmlFor="profile-bio">Biography</label>
            <textarea
              id="profile-bio"
              value={draft.bio}
              maxLength={1000}
              rows={5}
              aria-invalid={invalid === 'bio'}
              aria-describedby="profile-bio-count"
              onChange={(event) => update('bio', event.currentTarget.value)}
            />
            <span className="field-hint" id="profile-bio-count">
              {draft.bio.length} / 1,000 characters
            </span>
          </div>
          <div className="staff-field">
            <label htmlFor="profile-location">Location</label>
            <input
              id="profile-location"
              value={draft.location}
              maxLength={100}
              aria-invalid={invalid === 'location'}
              aria-describedby="profile-location-count"
              onChange={(event) =>
                update('location', event.currentTarget.value)
              }
            />
            <span className="field-hint" id="profile-location-count">
              {draft.location.length} / 100 characters
            </span>
          </div>
          <SocialLinkFields
            links={draft.socialLinks}
            invalid={invalid === 'socialLinks'}
            update={(links) => update('socialLinks', links)}
          />
          <div className="button-row">
            <Button
              className="button-primary"
              type="submit"
              disabled={!dirty || edit.isPending}
            >
              {edit.isPending ? 'Saving profile…' : 'Save profile'}
            </Button>
            <Button
              className="button-outline"
              disabled={!dirty}
              onClick={() => {
                setDraft(saved);
                setError('');
                setInvalid(undefined);
              }}
            >
              Reset changes
            </Button>
          </div>
        </fieldset>
        {error && <FeedbackMessage error>{error}</FeedbackMessage>}
        {feedback && <FeedbackMessage>{feedback}</FeedbackMessage>}
      </form>
      {blocker.state === 'blocked' && (
        <UnsavedChangesDialog blocker={blocker} />
      )}
    </section>
  );
}
