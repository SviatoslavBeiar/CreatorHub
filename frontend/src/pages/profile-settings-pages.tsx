import { useState } from 'react';
import { Link } from 'react-router';

import { Button } from '@/components/button';
import { ConfirmationDialog } from '@/components/confirmation-dialog';
import { FeedbackMessage } from '@/components/feedback-message';
import { useAuth } from '@/features/auth/auth-context';
import { deactivate } from '@/features/profile/profile-api';
import { ProfileEditForm } from '@/features/profile/profile-edit-form';
import { profileErrorMessage } from '@/features/profile/profile-errors';
import { ProfileImageEditor } from '@/features/profile/profile-image-editor';
import {
  visibilities,
  visibilityText,
  type OwnProfile,
  type ProfileVisibility,
} from '@/features/profile/profile-model';
import {
  useOwnProfile,
  useProfileEditor,
} from '@/features/profile/profile-queries';
import { ProfileQueryData } from '@/features/profile/profile-ui';

export function ProfileSettingsPage() {
  const query = useOwnProfile();
  return (
    <div className="page-stack profile-page">
      <header className="page-heading page-actions">
        <div>
          <h1>Profile settings</h1>
          <p>Update how you appear to the CreatorHub community.</p>
        </div>
        <Link className="button button-outline" to="/profile">
          View my profile
        </Link>
      </header>
      <ProfileQueryData query={query} loading="Loading profile settings…">
        {(profile) => (
          <>
            <ProfileEditForm key={profile.id} profile={profile} />
            <div className="profile-media-settings">
              <ProfileImageEditor
                key={`${profile.id}-avatar`}
                profile={profile}
                purpose="avatar"
              />
              <ProfileImageEditor
                key={`${profile.id}-cover`}
                profile={profile}
                purpose="cover"
              />
            </div>
          </>
        )}
      </ProfileQueryData>
    </div>
  );
}

function PrivacyForm({ profile }: { profile: OwnProfile }) {
  const [selected, setSelected] = useState<ProfileVisibility>();
  const [status, setStatus] = useState('');
  const [error, setError] = useState('');
  const editor = useProfileEditor(profile.id);
  const visibility = selected ?? profile.visibility;

  async function save() {
    if (visibility === profile.visibility || editor.isPending) return;
    setStatus('');
    setError('');
    try {
      await editor.mutateAsync({ visibility });
      setSelected(undefined);
      setStatus('Privacy settings saved.');
    } catch (failure) {
      setError(profileErrorMessage(failure));
    }
  }

  return (
    <section className="surface" aria-label="Profile visibility settings">
      <form
        className="profile-form"
        onSubmit={(event) => {
          event.preventDefault();
          void save();
        }}
      >
        <fieldset
          className="profile-visibility-options"
          disabled={editor.isPending}
        >
          <legend>Profile visibility</legend>
          {visibilities.map((option) => (
            <label className="profile-visibility-option" key={option}>
              <input
                type="radio"
                name="visibility"
                value={option}
                checked={visibility === option}
                aria-labelledby={`visibility-${option}-label`}
                aria-describedby={`visibility-${option}`}
                onChange={() => {
                  setSelected(option);
                  setStatus('');
                  setError('');
                }}
              />
              <span>
                <strong id={`visibility-${option}-label`}>
                  {visibilityText[option].label}
                </strong>
                <span className="field-hint" id={`visibility-${option}`}>
                  {visibilityText[option].detail}
                </span>
              </span>
            </label>
          ))}
        </fieldset>
        {error && <FeedbackMessage error>{error}</FeedbackMessage>}
        {status && <FeedbackMessage>{status}</FeedbackMessage>}
        <Button
          className="button-primary justify-self-start"
          type="submit"
          disabled={visibility === profile.visibility || editor.isPending}
        >
          {editor.isPending ? 'Saving privacy…' : 'Save privacy'}
        </Button>
      </form>
    </section>
  );
}

export function PrivacySettingsPage() {
  const query = useOwnProfile();
  return (
    <div className="page-stack profile-page">
      <header className="page-heading">
        <h1>Privacy settings</h1>
        <p>Choose who can find your profile and view its images and links.</p>
      </header>
      <ProfileQueryData query={query} loading="Loading privacy settings…">
        {(profile) => <PrivacyForm key={profile.id} profile={profile} />}
      </ProfileQueryData>
    </div>
  );
}

function DeactivationDialog({ dismiss }: { dismiss: () => void }) {
  const { store } = useAuth();
  const [password, setPassword] = useState('');
  return (
    <ConfirmationDialog
      title="Deactivate your account?"
      description="Your sessions will end, your profile will be hidden, and you will not be able to sign in or reactivate the account yourself."
      confirmLabel="Deactivate account"
      formatFailure={profileErrorMessage}
      action={async () => {
        await store.authorized((token) => deactivate(token, password));
        setPassword('');
        store.clearLocalSession('Your account has been deactivated.');
      }}
      dismiss={dismiss}
    >
      <label className="staff-field">
        Current password
        <input
          type="password"
          autoComplete="current-password"
          maxLength={256}
          required
          value={password}
          onChange={(event) => setPassword(event.currentTarget.value)}
        />
      </label>
    </ConfirmationDialog>
  );
}

export function AccountSettingsPage() {
  const { state } = useAuth();
  const [confirmation, setConfirmation] = useState(false);
  if (state.status !== 'authenticated') return null;
  const user = state.user;
  return (
    <div className="page-stack profile-page">
      <header className="page-heading">
        <h1>Account management</h1>
        <p>Review your sign-in details and manage access to your account.</p>
      </header>
      <section className="surface" aria-label="Current account">
        <h2>Current account</h2>
        <dl className="data-grid">
          <div>
            <dt>Email</dt>
            <dd>{user.email}</dd>
          </div>
          <div>
            <dt>Username</dt>
            <dd>@{user.username}</dd>
          </div>
        </dl>
        <div className="button-row">
          <Link className="button button-outline" to="/settings/security">
            Manage password
          </Link>
          <Link className="button button-outline" to="/settings/sessions">
            Manage sessions
          </Link>
        </div>
      </section>
      <section className="surface account-deactivation">
        <h2>Deactivate account</h2>
        <p className="muted">
          Deactivation removes your profile from public views and search and
          signs you out on all devices. CreatorHub retains your account data.
          Self-service reactivation is unavailable.
        </p>
        <Button
          className="button-outline justify-self-start"
          onClick={() => setConfirmation(true)}
        >
          Deactivate account
        </Button>
      </section>
      {confirmation && (
        <DeactivationDialog dismiss={() => setConfirmation(false)} />
      )}
    </div>
  );
}
