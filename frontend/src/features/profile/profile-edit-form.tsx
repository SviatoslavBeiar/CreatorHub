import { useState } from 'react';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import { SocialLinkFields } from '@/components/social-link-fields';
import { UnsavedProfileWarning } from '@/components/unsaved-profile-warning';
import { ApiError } from '@/shared/api/problem-details';

import { profileErrorMessage } from './profile-errors';
import type { OwnProfile } from './profile-model';
import { useProfileEditor } from './profile-queries';
import {
  draftFrom,
  profilePatch,
  unchangedDraft,
  type ProfileDraft,
} from './profile-validation';

export function ProfileEditForm({ profile }: { profile: OwnProfile }) {
  const [saved, setSaved] = useState(() => draftFrom(profile));
  const [draft, setDraft] = useState(saved);
  const [error, setError] = useState('');
  const [invalid, setInvalid] = useState<keyof ProfileDraft>();
  const [feedback, setFeedback] = useState('');
  const edit = useProfileEditor(profile.id);
  const dirty = !unchangedDraft(draft, saved);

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
      <UnsavedProfileWarning dirty={dirty} />
    </section>
  );
}
