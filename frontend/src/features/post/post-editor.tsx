import { useRef, useState } from 'react';
import { Link } from 'react-router';

import { Button } from '@/components/button';
import { ConfirmationDialog } from '@/components/confirmation-dialog';
import { FeedbackMessage } from '@/components/feedback-message';
import { UnsavedProfileWarning } from '@/components/unsaved-profile-warning';
import { formatMoney } from '@/features/membership/money';
import { useMembershipWorkspace } from '@/features/membership/membership-queries';
import { AttachmentEditor } from '@/features/media/attachment-editor';
import {
  replaceAttachments,
  type Attachment,
} from '@/features/media/media-api';
import { mediaError } from '@/features/media/media-display';
import { ApiError } from '@/shared/api/problem-details';

import { PostActions, PostReadiness } from './post-actions';
import { save, type OwnerPostDetail } from './post-api';
import { postError } from './post-errors';
import {
  audienceLabels,
  audiences,
  characterCount,
  compactDocument,
  documentLimits,
  isAudience,
  postLength,
  safePostLink,
  statusLabels,
  type PostInput,
} from './post-model';
import { usePostWrite } from './post-queries';
import { RichTextEditor } from './rich-text';

type EditorDraft = Omit<PostInput, 'tags' | 'slug'> & {
  tags: string;
  slug: string;
};
const slugPattern = /^[a-z0-9]+(?:-[a-z0-9]+)*$/;
const tagPattern = /^[\p{L}\p{N}\s_-]+$/u;
const studio = '/studio/posts';

function attachmentFields(items: Attachment[]) {
  return items.map(({ media, caption, altText }) => ({
    mediaId: media.id,
    caption: caption.trim(),
    altText: altText.trim(),
  }));
}

function draftFrom(post?: OwnerPostDetail): EditorDraft {
  return {
    title: post?.title ?? '',
    slug: post?.slug ?? '',
    teaser: post?.teaser ?? '',
    audience: post?.audience ?? 'PUBLIC',
    content: post?.content ?? [],
    tierIds: post?.tierIds ?? [],
    tags: post?.tags.join(', ') ?? '',
  };
}

function requestFrom(draft: EditorDraft, current?: OwnerPostDetail): PostInput {
  const title = draft.title.trim();
  const teaser = draft.teaser.trim();
  const slug = draft.slug.trim().toLowerCase();
  const tags = draft.tags
    .split(',')
    .map((tag) =>
      tag.normalize('NFC').trim().replace(/\s+/gu, ' ').toLowerCase(),
    )
    .filter(Boolean);
  const content = compactDocument(draft.content);
  if (!title || characterCount(title) > 150)
    throw new Error('Enter a post title between 1 and 150 characters.');
  if (
    !current?.firstPublishedAt &&
    (slug || current) &&
    (slug.length < 3 || slug.length > 80 || !slugPattern.test(slug))
  ) {
    throw new Error(
      'Enter a slug between 3 and 80 characters using letters, numbers and single hyphens.',
    );
  }
  if (characterCount(teaser) > 500)
    throw new Error('Use at most 500 characters in the public teaser.');
  if (
    tags.length > 10 ||
    tags.some((tag) => characterCount(tag) > 40 || !tagPattern.test(tag))
  ) {
    throw new Error(
      'Use up to ten tags of 40 characters, with letters, numbers, spaces, hyphens or underscores.',
    );
  }
  if (new Set(tags).size !== tags.length)
    throw new Error('Each tag can appear only once.');
  if (
    postLength(content) > documentLimits.characters ||
    content.length > documentLimits.blocks
  ) {
    throw new Error(
      'Use at most 100 content blocks and 40,000 body characters.',
    );
  }
  for (const block of content) {
    const spans =
      'spans' in block
        ? block.spans
        : 'items' in block
          ? block.items.flat()
          : [];
    if (spans.some(({ href }) => href && !safePostLink(href))) {
      throw new Error('Use an absolute HTTPS link without credentials.');
    }
  }
  const input: PostInput = {
    title,
    teaser,
    content,
    audience: draft.audience,
    tierIds: draft.audience === 'SELECTED_TIERS' ? draft.tierIds : [],
    tags,
  };
  if (!current?.firstPublishedAt && slug) input.slug = slug;
  if (
    new TextEncoder().encode(JSON.stringify(input)).length + 64 >
    documentLimits.requestBytes
  ) {
    throw new Error('This draft is too large. Shorten the body and try again.');
  }
  return input;
}

function TierPicker({
  selected,
  update,
}: {
  selected: string[];
  update: (ids: string[]) => void;
}) {
  const workspace = useMembershipWorkspace();
  if (workspace.isError)
    return (
      <div>
        <FeedbackMessage error>
          Could not load membership tiers.
        </FeedbackMessage>
        <Button
          className="button-outline"
          onClick={() => void workspace.refetch()}
        >
          Retry tiers
        </Button>
      </div>
    );
  if (!workspace.isSuccess)
    return <p role="status">Loading membership tiers…</p>;
  const eligible = workspace.data.tiers.filter(
    (tier) => tier.status === 'PUBLISHED',
  );
  const historical = selected.filter(
    (id) => !eligible.some((tier) => tier.id === id),
  );
  return (
    <fieldset className="post-editor-fieldset">
      <legend>Membership tiers</legend>
      {eligible.length === 0 && (
        <p>
          No published membership tiers are available.{' '}
          <Link className="text-link" to="/studio/memberships">
            Manage memberships
          </Link>
        </p>
      )}
      {eligible.map((tier) => (
        <label className="post-tier-option" key={tier.id}>
          <input
            type="checkbox"
            checked={selected.includes(tier.id)}
            onChange={(event) =>
              update(
                event.currentTarget.checked
                  ? [...selected, tier.id]
                  : selected.filter((id) => id !== tier.id),
              )
            }
          />
          <span>
            {tier.name}
            {tier.monthlyPrice && (
              <small>{formatMoney(tier.monthlyPrice)} per month</small>
            )}
            {tier.yearlyPrice && (
              <small>{formatMoney(tier.yearlyPrice)} per year</small>
            )}
          </span>
        </label>
      ))}
      {historical.length > 0 && (
        <>
          <p>
            These previously selected tiers are currently unavailable. Replace
            them before publishing.
          </p>
          {historical.map((id) => {
            const label =
              workspace.data.tiers.find((tier) => tier.id === id)?.name ??
              'Unavailable tier';
            return (
              <Button
                key={id}
                className="button-outline justify-self-start"
                onClick={() => update(selected.filter((saved) => saved !== id))}
              >
                Remove {label}
              </Button>
            );
          })}
        </>
      )}
    </fieldset>
  );
}

export function PostEditor({
  initial,
  creatorSlug,
  onDelete,
  reload,
}: {
  initial?: OwnerPostDetail;
  creatorSlug: string;
  onDelete?: () => void;
  reload?: () => Promise<OwnerPostDetail>;
}) {
  const [current, setCurrent] = useState(initial);
  const [draft, setDraft] = useState(() => draftFrom(initial));
  const [created, setCreated] = useState(false);
  const [feedback, setFeedback] = useState('');
  const [error, setError] = useState('');
  const [conflict, setConflict] = useState(false);
  const [confirmReload, setConfirmReload] = useState(false);
  const [pendingAttachments, setPendingAttachments] = useState<Attachment[]>();
  const [attachmentError, setAttachmentError] = useState('');
  const [attachmentNotice, setAttachmentNotice] = useState('');
  const submitting = useRef(false);
  const textDirty =
    JSON.stringify(draft) !== JSON.stringify(draftFrom(current));
  const savedAttachments = current?.attachments ?? [];
  const attachments = pendingAttachments ?? savedAttachments;
  const attachmentsDirty =
    Boolean(pendingAttachments) &&
    JSON.stringify(attachmentFields(attachments)) !==
      JSON.stringify(attachmentFields(savedAttachments));
  const dirty = textDirty || attachmentsDirty;
  const write = usePostWrite((token, input: Partial<PostInput>) =>
    save(token, input, current),
  );
  const attachmentWrite = usePostWrite(
    async (
      token,
      input: {
        post: OwnerPostDetail;
        attachments: Attachment[];
      },
    ) => ({
      ...input.post,
      ...(await replaceAttachments(
        token,
        input.post.id,
        input.post.version,
        attachmentFields(input.attachments),
      )),
    }),
  );

  function markSaved(post: OwnerPostDetail) {
    setCurrent(post);
    setDraft(draftFrom(post));
    setConflict(false);
  }

  function showVersionConflict(failure: unknown) {
    if (
      failure instanceof ApiError &&
      failure.status === 409 &&
      /stale|version|changed/i.test(
        `${failure.problem?.code ?? ''} ${failure.problem?.detail ?? ''}`,
      )
    )
      setConflict(true);
  }

  async function submit() {
    if (submitting.current || !textDirty || created || conflict) return;
    setFeedback('');
    setError('');
    let input: Partial<PostInput>;
    try {
      input = requestFrom(draft, current);
    } catch (failure) {
      setError(
        failure instanceof Error ? failure.message : 'Check your post fields.',
      );
      return;
    }
    if (
      current &&
      JSON.stringify(current.tierIds) === JSON.stringify(input.tierIds)
    )
      delete input.tierIds;
    submitting.current = true;
    try {
      const post = await write.mutateAsync(input);
      if (!post) throw new Error('The saved post was not returned.');
      markSaved(post);
      if (!initial) setCreated(true);
      else setFeedback('Post saved.');
    } catch (failure) {
      setError(postError(failure));
      showVersionConflict(failure);
    } finally {
      submitting.current = false;
    }
  }

  async function saveAttachments() {
    if (submitting.current || !current || !attachmentsDirty || conflict) return;
    submitting.current = true;
    setAttachmentError('');
    setAttachmentNotice('');
    try {
      const post = await attachmentWrite.mutateAsync({
        post: current,
        attachments,
      });
      if (!post) throw new Error('The saved attachments were not returned.');
      setCurrent(post);
      setPendingAttachments(undefined);
      setAttachmentNotice('Attachments saved.');
    } catch (failure) {
      setAttachmentError(mediaError(failure));
      showVersionConflict(failure);
    } finally {
      submitting.current = false;
    }
  }

  const links = current && (
    <div className="button-row">
      {created && (
        <Link
          className="button button-outline"
          to={`${studio}/${current.id}/edit`}
        >
          Continue editing
        </Link>
      )}
      <Link
        className="button button-outline"
        to={`${studio}/${current.id}/preview`}
      >
        Preview post
      </Link>
      {current.status === 'PUBLISHED' && (
        <Link
          className="button button-outline"
          to={`/c/${encodeURIComponent(creatorSlug)}/posts/${encodeURIComponent(current.slug)}`}
        >
          View public post
        </Link>
      )}
    </div>
  );

  if (created && current)
    return (
      <>
        <section className="surface">
          <FeedbackMessage>Post draft created.</FeedbackMessage>
          <h2>{current.title}</h2>
          {links}
          <PostActions
            post={current}
            onChange={markSaved}
            onDelete={onDelete}
          />
        </section>
        <PostReadiness missing={current.readiness} />
      </>
    );

  if (current?.status === 'ARCHIVED')
    return (
      <section className="surface">
        <h2>This post is archived</h2>
        <p>Open the private preview to see its saved content.</p>
        {links}
      </section>
    );

  const restricted = draft.audience !== 'PUBLIC';
  return (
    <>
      <UnsavedProfileWarning dirty={dirty} context="post" />
      <form
        className="surface post-editor"
        onSubmit={(event) => {
          event.preventDefault();
          void submit();
        }}
      >
        <fieldset
          className="post-editor-fieldset"
          disabled={write.isPending || attachmentWrite.isPending}
        >
          <label className="staff-field">
            Post title
            <input
              maxLength={300}
              required
              value={draft.title}
              onChange={(event) =>
                setDraft({ ...draft, title: event.currentTarget.value })
              }
            />
          </label>
          <label className="staff-field">
            Post slug
            <input
              maxLength={80}
              value={draft.slug}
              readOnly={Boolean(current?.firstPublishedAt)}
              autoCapitalize="none"
              spellCheck={false}
              aria-describedby="post-slug-hint"
              onChange={(event) =>
                setDraft({ ...draft, slug: event.currentTarget.value })
              }
            />
          </label>
          <p className="field-hint" id="post-slug-hint">
            {current?.firstPublishedAt
              ? 'The URL is fixed after first publication.'
              : current
                ? 'The URL becomes fixed on first publication.'
                : 'Leave this blank to generate the URL from the title.'}{' '}
            <code>
              /c/{creatorSlug}/posts/{draft.slug.trim() || 'post-slug'}
            </code>
          </p>
          <label className="staff-field">
            Audience
            <select
              value={draft.audience}
              onChange={(event) => {
                const next = event.currentTarget.value;
                if (isAudience(next))
                  setDraft({
                    ...draft,
                    audience: next,
                    tierIds: next === 'SELECTED_TIERS' ? draft.tierIds : [],
                  });
              }}
            >
              {audiences.map((audience) => (
                <option value={audience} key={audience}>
                  {audienceLabels[audience]}
                </option>
              ))}
            </select>
          </label>
          {draft.audience === 'PUBLIC' && (
            <p className="field-hint">
              Anyone can read the full post once it and your creator page are
              published.
            </p>
          )}
          {draft.audience === 'FOLLOWERS_ONLY' && (
            <p className="field-hint">
              Signed-in followers can read the body. The title and teaser may
              still appear publicly.
            </p>
          )}
          {draft.audience === 'MEMBERS_ONLY' && (
            <p className="field-hint">
              Paid members of your creator page can read this post while their
              verified paid coverage is current. The title and teaser are
              public.
            </p>
          )}
          {draft.audience === 'SELECTED_TIERS' && (
            <p className="field-hint">
              Members need current paid coverage in a selected tier.
              Higher-priced tiers do not inherit access. An existing membership
              can still qualify through a previously selected archived tier.
            </p>
          )}
          {draft.audience === 'SELECTED_TIERS' && (
            <TierPicker
              selected={draft.tierIds}
              update={(tierIds) => setDraft({ ...draft, tierIds })}
            />
          )}
          <label className="staff-field">
            Public teaser
            <textarea
              rows={3}
              maxLength={1000}
              value={draft.teaser}
              aria-describedby="post-teaser-hint"
              onChange={(event) =>
                setDraft({ ...draft, teaser: event.currentTarget.value })
              }
            />
          </label>
          <p className="field-hint" id="post-teaser-hint">
            {restricted
              ? 'A public teaser is required to publish this restricted post. '
              : ''}
            People may see this text even if they cannot read the body.{' '}
            {characterCount(draft.teaser)} / 500 characters.
          </p>
          <RichTextEditor
            content={draft.content}
            onChange={(content) => setDraft({ ...draft, content })}
          />
          <label className="staff-field">
            Tags
            <input
              value={draft.tags}
              maxLength={419}
              aria-describedby="post-tags-hint"
              onChange={(event) =>
                setDraft({ ...draft, tags: event.currentTarget.value })
              }
            />
          </label>
          <p className="field-hint" id="post-tags-hint">
            Separate up to ten tags with commas.
          </p>
          {error && <FeedbackMessage error>{error}</FeedbackMessage>}
          {feedback && <FeedbackMessage>{feedback}</FeedbackMessage>}
          <p className="field-hint" aria-live="polite">
            {dirty
              ? 'Unsaved changes'
              : current
                ? `Saved · ${statusLabels[current.status]}`
                : ''}
          </p>
          <div className="button-row">
            <Button
              type="submit"
              className="button-primary"
              disabled={!textDirty || conflict}
            >
              {write.isPending
                ? 'Saving…'
                : current?.status === 'PUBLISHED'
                  ? 'Save changes'
                  : 'Save draft'}
            </Button>
            {conflict && reload && (
              <Button
                className="button-outline"
                onClick={() => setConfirmReload(true)}
              >
                Reload latest version
              </Button>
            )}
            <Link className="button button-outline" to={studio}>
              Cancel
            </Link>
          </div>
        </fieldset>
      </form>
      {current ? (
        <AttachmentEditor
          attachments={attachments}
          changed={attachmentsDirty}
          disabled={write.isPending || attachmentWrite.isPending || conflict}
          saving={attachmentWrite.isPending}
          error={attachmentError}
          notice={attachmentNotice}
          onChange={(selection) => {
            setPendingAttachments(selection);
            setAttachmentNotice('');
          }}
          onSave={() => void saveAttachments()}
        />
      ) : (
        <p className="surface field-hint">Save the draft to attach files.</p>
      )}
      {confirmReload && reload && (
        <ConfirmationDialog
          title="Discard edits and reload?"
          description="This loads the latest saved version. Your current edits will be discarded."
          confirmLabel="Reload latest version"
          dismiss={() => setConfirmReload(false)}
          formatFailure={postError}
          action={async () => {
            markSaved(await reload());
            setPendingAttachments(undefined);
            setAttachmentError('');
            setAttachmentNotice('');
            setError('');
            setFeedback('Latest version loaded.');
          }}
        />
      )}
      {current && !dirty && (
        <>
          <section className="surface">
            {links}
            <PostActions
              post={current}
              onChange={markSaved}
              onDelete={onDelete}
            />
          </section>
          <PostReadiness missing={current.readiness} />
        </>
      )}
    </>
  );
}
