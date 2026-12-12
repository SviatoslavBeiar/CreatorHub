import type { ReactNode } from 'react';
import { Link } from 'react-router';

import { Button } from '@/components/button';
import { ProfileImageView } from '@/components/profile-image-view';
import { SocialLinks } from '@/components/social-links';

import type {
  Category,
  CreatorSummary,
  MissingField,
  PublicationStatus,
} from './creator-api';
import { normalizeSlug, type CreatorDraft } from './creator-validation';

const publicationLabels: Record<PublicationStatus, string> = {
  DRAFT: 'Draft',
  PUBLISHED: 'Published',
  UNPUBLISHED: 'Unpublished',
};

const readinessLabels: Record<MissingField, string> = {
  tagline: 'Add a short tagline.',
  about: 'Add an about description.',
  categorySlugs: 'Select at least one active category.',
};

export function PublicationBadge({ status }: { status: PublicationStatus }) {
  return <span className="badge">{publicationLabels[status]}</span>;
}

export function PublicationChecklist({ missing }: { missing: MissingField[] }) {
  return (
    <section className="surface" aria-label="Publication checklist">
      <h2>Publication checklist</h2>
      {missing.length > 0 ? (
        <ul className="creator-checklist">
          {missing.map((field) => (
            <li key={field}>{readinessLabels[field]}</li>
          ))}
        </ul>
      ) : (
        <p className="muted">Your creator page is ready to publish.</p>
      )}
    </section>
  );
}

export function CreatorIdentityFields({
  draft,
  update,
  lockSlug = false,
}: {
  draft: CreatorDraft;
  update: (patch: Partial<CreatorDraft>) => void;
  lockSlug?: boolean;
}) {
  const slug = normalizeSlug(draft.slug);
  return (
    <div className="profile-form">
      <label className="staff-field">
        Creator display name
        <input
          value={draft.displayName}
          maxLength={80}
          required
          onChange={(event) =>
            update({ displayName: event.currentTarget.value })
          }
        />
      </label>
      <label className="staff-field">
        Creator slug
        <input
          value={draft.slug}
          maxLength={50}
          required
          disabled={lockSlug}
          aria-describedby="creator-slug-hint"
          autoCapitalize="none"
          spellCheck={false}
          onChange={(event) => update({ slug: event.currentTarget.value })}
        />
      </label>
      <p className="field-hint" id="creator-slug-hint">
        {lockSlug
          ? 'Your creator URL is locked after first publication.'
          : 'Use letters, numbers, and single hyphens between words.'}{' '}
        Public URL <code>/c/{slug || 'your-creator-slug'}</code>
      </p>
      <label className="staff-field">
        Tagline
        <input
          value={draft.tagline}
          maxLength={160}
          aria-describedby="creator-tagline-count"
          onChange={(event) => update({ tagline: event.currentTarget.value })}
        />
      </label>
      <p className="field-hint" id="creator-tagline-count">
        {draft.tagline.length} / 160 characters
      </p>
    </div>
  );
}

export function CategoryPicker({
  categories,
  selected,
  update,
}: {
  categories: Category[];
  selected: string[];
  update: (slugs: string[]) => void;
}) {
  return (
    <fieldset className="creator-categories">
      <legend>Categories</legend>
      <p className="field-hint" aria-live="polite">
        Choose one to three categories. {selected.length} selected.
      </p>
      <div className="creator-category-options">
        {categories.map((category) => {
          const checked = selected.includes(category.slug);
          const labelId = `creator-category-${category.slug}`;
          return (
            <label key={category.id} className="creator-category-option">
              <input
                type="checkbox"
                checked={checked}
                disabled={selected.length >= 3 && !checked}
                aria-labelledby={labelId}
                onChange={() =>
                  update(
                    checked
                      ? selected.filter((item) => item !== category.slug)
                      : [...selected, category.slug],
                  )
                }
              />
              <span id={labelId}>{category.name}</span>
            </label>
          );
        })}
      </div>
    </fieldset>
  );
}

export function CreatorAboutField({
  value,
  update,
}: {
  value: string;
  update: (value: string) => void;
}) {
  return (
    <div className="staff-field">
      <label htmlFor="creator-about">About</label>
      <textarea
        id="creator-about"
        rows={6}
        value={value}
        maxLength={3000}
        aria-describedby="creator-about-count"
        onChange={(event) => update(event.currentTarget.value)}
      />
      <span className="field-hint" id="creator-about-count">
        {value.length} / 3,000 characters
      </span>
    </div>
  );
}

function CategoryBadges({ categories }: { categories: Category[] }) {
  return (
    <ul className="badge-list" aria-label="Creator categories">
      {categories.map((category) => (
        <li key={category.id} className="badge badge-neutral">
          {category.name}
        </li>
      ))}
    </ul>
  );
}

function FollowerCount({ count }: { count: number }) {
  return (
    <span className="muted">
      {count.toLocaleString()} {count === 1 ? 'follower' : 'followers'}
    </span>
  );
}

export function CreatorCard({
  creator,
  action,
}: {
  creator: CreatorSummary;
  action?: ReactNode;
}) {
  return (
    <article className="surface creator-card">
      <ProfileImageView
        url={creator.coverUrl}
        name={creator.displayName}
        purpose="cover"
        context="Creator"
        decorative
      />
      <div className="creator-card-body">
        <Link
          className="creator-card-link"
          to={`/c/${encodeURIComponent(creator.slug)}`}
        >
          <ProfileImageView
            url={creator.avatarUrl}
            name={creator.displayName}
            purpose="avatar"
            context="Creator"
            decorative
          />
          <h2>{creator.displayName}</h2>
        </Link>
        {creator.tagline && (
          <p className="creator-card-tagline">{creator.tagline}</p>
        )}
        <CategoryBadges categories={creator.categories} />
        <div className="page-actions">
          <FollowerCount count={creator.followerCount} />
          {action}
        </div>
      </div>
    </article>
  );
}

export function CreatorPresentation({
  creator,
  actions,
  navigation,
}: {
  creator: CreatorSummary & {
    about?: string;
    socialLinks: Parameters<typeof SocialLinks>[0]['links'];
  };
  actions?: ReactNode;
  navigation?: ReactNode;
}) {
  return (
    <>
      <section className="surface profile-card" aria-label="Creator page">
        <ProfileImageView
          url={creator.coverUrl}
          name={creator.displayName}
          purpose="cover"
          context="Creator"
        />
        <div className="profile-intro">
          <div className="profile-intro-row">
            <ProfileImageView
              url={creator.avatarUrl}
              name={creator.displayName}
              purpose="avatar"
              context="Creator"
            />
            {actions && (
              <div className="button-row profile-actions">{actions}</div>
            )}
          </div>
          <header className="page-heading">
            <h1>{creator.displayName}</h1>
            {creator.tagline && <p>{creator.tagline}</p>}
          </header>
          <CategoryBadges categories={creator.categories} />
          <FollowerCount count={creator.followerCount} />
        </div>
      </section>
      {navigation}
      <section
        className="surface creator-about"
        id={navigation ? 'creator-about-section' : undefined}
      >
        <h2>About</h2>
        <p className={creator.about ? 'profile-bio' : 'muted'}>
          {creator.about || 'No description yet.'}
        </p>
      </section>
      <section className="surface creator-links">
        <h2>Links</h2>
        <SocialLinks links={creator.socialLinks} />
      </section>
    </>
  );
}

export function CreatorPagination({
  page,
  size,
  total,
  update,
  label = 'Creator results pages',
}: {
  page: number;
  size: number;
  total: number;
  update: (page: number) => void;
  label?: string;
}) {
  const count = Math.max(1, Math.ceil(total / size));
  if (count < 2 && page === 0) return null;
  return (
    <nav className="staff-pagination" aria-label={label}>
      <Button
        className="button-outline"
        disabled={page === 0}
        onClick={() => update(page - 1)}
      >
        Previous
      </Button>
      <span>
        Page {page + 1} of {count}
      </span>
      <Button
        className="button-outline"
        disabled={page + 1 >= count}
        onClick={() => update(page + 1)}
      >
        Next
      </Button>
    </nav>
  );
}
