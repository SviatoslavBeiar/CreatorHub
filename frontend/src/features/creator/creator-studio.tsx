import { useRef, useState } from 'react';
import { Link } from 'react-router';

import { Button } from '@/components/button';
import { ConfirmationDialog } from '@/components/confirmation-dialog';
import { FeedbackMessage } from '@/components/feedback-message';
import { ImageEditor } from '@/components/image-editor';
import { SocialLinkFields } from '@/components/social-link-fields';
import { UnsavedProfileWarning } from '@/components/unsaved-profile-warning';
import { ProfileQueryData } from '@/features/profile/profile-ui';
import type { ProfileImage } from '@/shared/api/profile-media';

import type { Category, OwnerCreator } from './creator-api';
import { creatorErrorMessage } from './creator-errors';
import {
  useCreatorCategories,
  useCreatorImageEditor,
  useCreatorPublication,
  useEditCreator,
} from './creator-queries';
import {
  CategoryPicker,
  CreatorAboutField,
  CreatorIdentityFields,
} from './creator-ui';
import {
  creatorDraft,
  creatorDraftUnchanged,
  creatorPatch,
  validateDetails,
  validateIdentity,
  type CreatorDraft,
} from './creator-validation';

export function PublicationControls({ creator }: { creator: OwnerCreator }) {
  const [dialog, setDialog] = useState(false);
  const [feedback, setFeedback] = useState('');
  const update = useCreatorPublication();
  const published = creator.publicationStatus === 'PUBLISHED';
  const label = published ? 'Unpublish creator page' : 'Publish creator page';
  return (
    <div className="creator-publication-actions">
      <div className="button-row">
        <Button
          className={published ? 'button-outline' : 'button-primary'}
          disabled={
            update.isPending || (!published && creator.missingFields.length > 0)
          }
          onClick={() => setDialog(true)}
        >
          {label}
        </Button>
        {published && (
          <Link
            className="text-link"
            to={`/c/${encodeURIComponent(creator.slug)}`}
          >
            View public creator page
          </Link>
        )}
      </div>
      {feedback && <FeedbackMessage>{feedback}</FeedbackMessage>}
      {dialog && (
        <ConfirmationDialog
          title={`${label}?`}
          description={
            published
              ? 'Your page and images will be hidden from public views and discovery. Your draft content and followers are kept.'
              : 'Your creator page will be visible to anyone and can appear in creator discovery.'
          }
          confirmLabel={label}
          formatFailure={creatorErrorMessage}
          action={async () => {
            await update.mutateAsync(published ? 'unpublish' : 'publish');
            setFeedback(
              published
                ? 'Creator page unpublished.'
                : 'Creator page published.',
            );
          }}
          dismiss={() => setDialog(false)}
        />
      )}
    </div>
  );
}

function CreatorEditor({
  creator,
  categories,
}: {
  creator: OwnerCreator;
  categories: Category[];
}) {
  const [saved, setSaved] = useState(() => creatorDraft(creator));
  const [draft, setDraft] = useState(saved);
  const [error, setError] = useState('');
  const [feedback, setFeedback] = useState('');
  const submitting = useRef(false);
  const edit = useEditCreator();
  const dirty = !creatorDraftUnchanged(draft, saved);
  const published = creator.publicationStatus === 'PUBLISHED';

  function update(patch: Partial<CreatorDraft>) {
    setDraft((current) => ({ ...current, ...patch }));
    setError('');
    setFeedback('');
  }

  async function submit() {
    if (!dirty || submitting.current) return;
    setError('');
    setFeedback('');
    const invalid =
      validateIdentity(draft, published) || validateDetails(draft, published);
    if (invalid) {
      setError(invalid);
      return;
    }
    const result = creatorPatch(draft, saved);
    if ('error' in result) {
      setError(result.error);
      return;
    }
    if (Object.keys(result.patch).length === 0) {
      setDraft(saved);
      return;
    }
    submitting.current = true;
    try {
      const current = creatorDraft(await edit.mutateAsync(result.patch));
      setSaved(current);
      setDraft(current);
      setFeedback('Creator page saved.');
    } catch (failure) {
      setError(creatorErrorMessage(failure));
    } finally {
      submitting.current = false;
    }
  }

  return (
    <section
      className="surface creator-editor-form"
      aria-label="Creator page details"
    >
      <h2>Page details</h2>
      <form
        className="profile-form"
        noValidate
        onSubmit={(event) => {
          event.preventDefault();
          void submit();
        }}
      >
        <fieldset className="profile-form" disabled={edit.isPending}>
          <CreatorIdentityFields
            draft={draft}
            update={update}
            lockSlug={creator.publicationStatus !== 'DRAFT'}
          />
          <CreatorAboutField
            value={draft.about}
            update={(about) => update({ about })}
          />
          <CategoryPicker
            categories={categories}
            selected={draft.categorySlugs}
            update={(categorySlugs) => update({ categorySlugs })}
          />
          <SocialLinkFields
            links={draft.socialLinks}
            invalid={false}
            update={(socialLinks) => update({ socialLinks })}
          />
          <div className="button-row">
            <Button
              className="button-primary"
              type="submit"
              disabled={!dirty || edit.isPending}
            >
              {edit.isPending ? 'Saving creator page…' : 'Save creator page'}
            </Button>
            <Button
              className="button-outline"
              disabled={!dirty}
              onClick={() => {
                setDraft(saved);
                setError('');
                setFeedback('');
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

function CreatorMediaEditor({
  creator,
  purpose,
}: {
  creator: OwnerCreator;
  purpose: ProfileImage;
}) {
  const editor = useCreatorImageEditor(purpose);
  return (
    <ImageEditor
      context="Creator"
      displayName={creator.displayName}
      url={purpose === 'avatar' ? creator.avatarUrl : creator.coverUrl}
      purpose={purpose}
      pending={editor.isPending}
      change={editor.mutateAsync}
      formatFailure={creatorErrorMessage}
    />
  );
}

export function CreatorEditorSections({ creator }: { creator: OwnerCreator }) {
  const categories = useCreatorCategories();
  return (
    <>
      <ProfileQueryData
        query={categories}
        loading="Loading creator categories…"
        formatFailure={creatorErrorMessage}
      >
        {(items) => (
          <CreatorEditor
            key={creator.id}
            creator={creator}
            categories={items}
          />
        )}
      </ProfileQueryData>
      <div className="profile-media-settings">
        <CreatorMediaEditor creator={creator} purpose="avatar" />
        <CreatorMediaEditor creator={creator} purpose="cover" />
      </div>
    </>
  );
}
