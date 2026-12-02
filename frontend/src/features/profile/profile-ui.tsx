import type { UseQueryResult } from '@tanstack/react-query';
import type { ReactNode } from 'react';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';

import { profileErrorMessage } from './profile-errors';
import { ProfileImageView } from './profile-images';
import { platformNames, type Profile } from './profile-model';

const profileDate = new Intl.DateTimeFormat(undefined, { dateStyle: 'long' });

export function ProfileSkeleton({ label }: { label: string }) {
  return (
    <div className="profile-skeleton surface" role="status" aria-busy="true">
      <span className="profile-skeleton-cover" aria-hidden="true" />
      <span className="profile-skeleton-line" aria-hidden="true" />
      <span>{label}</span>
    </div>
  );
}

export function ProfileQueryData<T>({
  query,
  loading,
  children,
}: {
  query: UseQueryResult<T>;
  loading: string;
  children: (data: T) => ReactNode;
}) {
  if (query.isError) {
    return (
      <section className="surface" aria-label="Profile request error">
        <FeedbackMessage error>
          {profileErrorMessage(query.error)}
        </FeedbackMessage>
        <Button
          className="button-outline justify-self-start"
          onClick={() => void query.refetch()}
        >
          Try again
        </Button>
      </section>
    );
  }
  if (!query.isSuccess) return <ProfileSkeleton label={loading} />;
  return children(query.data);
}

export function ProfilePresentation({
  profile,
  joinedAt,
  actions,
}: {
  profile: Profile;
  joinedAt?: string;
  actions?: ReactNode;
}) {
  return (
    <>
      <section
        className="surface profile-card"
        aria-label="Profile information"
      >
        <ProfileImageView
          url={profile.coverUrl}
          purpose="cover"
          name={profile.displayName}
        />
        <div className="profile-intro">
          <div className="profile-intro-row">
            <ProfileImageView
              url={profile.avatarUrl}
              purpose="avatar"
              name={profile.displayName}
            />
            {actions && (
              <div className="button-row profile-actions">{actions}</div>
            )}
          </div>
          <header className="page-heading">
            <h1>{profile.displayName}</h1>
            <p>@{profile.username}</p>
          </header>
          <div className="profile-details muted">
            {profile.location && <span>{profile.location}</span>}
            {joinedAt && (
              <span>
                Joined{' '}
                <time dateTime={joinedAt}>
                  {profileDate.format(new Date(joinedAt))}
                </time>
              </span>
            )}
          </div>
        </div>
      </section>
      <section className="surface">
        <h2>About</h2>
        <p className={profile.bio ? 'profile-bio' : 'muted'}>
          {profile.bio ?? 'No biography yet.'}
        </p>
      </section>
      <section className="surface">
        <h2>Links</h2>
        {profile.socialLinks.length > 0 ? (
          <ul className="profile-links">
            {profile.socialLinks.map((link) => (
              <li key={link.url}>
                <a
                  className="text-link"
                  href={link.url}
                  target="_blank"
                  rel="noopener noreferrer"
                  referrerPolicy="no-referrer"
                >
                  {platformNames[link.platform]}
                  <span className="muted profile-link-domain">
                    {' '}
                    · {new URL(link.url).hostname}
                  </span>
                </a>
              </li>
            ))}
          </ul>
        ) : (
          <p className="muted">No links yet.</p>
        )}
      </section>
    </>
  );
}
