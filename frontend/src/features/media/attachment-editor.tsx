import { useState } from 'react';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';

import { categoryLabels, type Attachment, type MediaFile } from './media-api';
import { AuthorizedMedia, LibraryThumbnail } from './media-delivery';
import { MediaLibraryResults } from './media-library';
import { formatMediaBytes } from './media-display';
import { MediaUploader } from './media-ui';

const maximumAttachments = 10;

export function AttachmentEditor({
  attachments,
  changed,
  disabled,
  saving,
  error,
  notice,
  onChange,
  onSave,
}: {
  attachments: Attachment[];
  changed: boolean;
  disabled: boolean;
  saving: boolean;
  error: string;
  notice: string;
  onChange: (selection: Attachment[]) => void;
  onSave: () => void;
}) {
  const [picker, setPicker] = useState(false);
  const [preview, setPreview] = useState('');
  const full = attachments.length >= maximumAttachments;

  function attach(media: MediaFile) {
    if (
      full ||
      disabled ||
      attachments.some((item) => item.media.id === media.id)
    )
      return;
    onChange([
      ...attachments,
      { id: media.id, media, caption: '', altText: '' },
    ]);
    setPicker(false);
  }

  function move(index: number, direction: -1 | 1) {
    const selection = [...attachments];
    const [item] = selection.splice(index, 1);
    if (!item) return;
    selection.splice(index + direction, 0, item);
    onChange(selection);
  }

  function update(
    index: number,
    fields: Partial<Pick<Attachment, 'altText' | 'caption'>>,
  ) {
    onChange(
      attachments.map((item, position) =>
        position === index ? { ...item, ...fields } : item,
      ),
    );
  }

  return (
    <section className="surface post-attachments" aria-label="Post attachments">
      <header className="staff-list-heading">
        <h2>Post attachments</h2>
        <span className="muted">
          {attachments.length} / {maximumAttachments} files
        </span>
      </header>
      <p className="field-hint">
        Attach media for one post at a time. Anyone who can read the full post
        can access its files.
      </p>
      {attachments.length > 0 && (
        <ol className="attachment-editor-list">
          {attachments.map(({ media, caption, altText }, index) => (
            <li key={media.id} className="attachment-editor-row">
              <div className="staff-list-heading">
                <h3 className="media-filename">{media.displayName}</h3>
                <span className="muted">
                  {formatMediaBytes(media.sizeBytes)}
                </span>
              </div>
              <div className="button-row">
                <Button
                  className="button-outline"
                  aria-expanded={preview === media.id}
                  aria-label={`Preview ${media.displayName}`}
                  onClick={() =>
                    setPreview(preview === media.id ? '' : media.id)
                  }
                >
                  {preview === media.id ? 'Hide preview' : 'Preview'}
                </Button>
                <Button
                  className="button-outline"
                  aria-label={`Move ${media.displayName} up`}
                  disabled={disabled || index === 0}
                  onClick={() => move(index, -1)}
                >
                  Move up
                </Button>
                <Button
                  className="button-outline"
                  aria-label={`Move ${media.displayName} down`}
                  disabled={disabled || index === attachments.length - 1}
                  onClick={() => move(index, 1)}
                >
                  Move down
                </Button>
                <Button
                  className="button-outline"
                  aria-label={`Remove ${media.displayName}`}
                  disabled={disabled}
                  onClick={() =>
                    onChange(
                      attachments.filter((_, position) => position !== index),
                    )
                  }
                >
                  Remove
                </Button>
              </div>
              {preview === media.id && (
                <AuthorizedMedia
                  file={media}
                  source={{ ownerMediaId: media.id }}
                  altText={altText}
                />
              )}
              <label className="staff-field">
                Caption
                <input
                  maxLength={500}
                  disabled={disabled}
                  value={caption}
                  onChange={(event) =>
                    update(index, { caption: event.currentTarget.value })
                  }
                />
              </label>
              {media.category === 'IMAGE' && (
                <label className="staff-field">
                  Alternative text
                  <input
                    maxLength={250}
                    disabled={disabled}
                    value={altText}
                    onChange={(event) =>
                      update(index, { altText: event.currentTarget.value })
                    }
                  />
                </label>
              )}
            </li>
          ))}
        </ol>
      )}
      {!attachments.length && <p>No attachments added.</p>}
      {error && <FeedbackMessage error>{error}</FeedbackMessage>}
      {notice && <FeedbackMessage>{notice}</FeedbackMessage>}
      <div className="button-row">
        <Button
          className="button-outline"
          aria-expanded={picker}
          disabled={disabled || full}
          onClick={() => setPicker(!picker)}
        >
          {picker ? 'Close media picker' : 'Attach media'}
        </Button>
        <Button
          className="button-primary"
          disabled={disabled || !changed}
          onClick={onSave}
        >
          {saving ? 'Saving attachments…' : 'Save attachments'}
        </Button>
      </div>
      {picker && !full && (
        <section className="media-picker" aria-label="Media picker">
          <h3>Choose existing media</h3>
          <MediaLibraryResults
            show="picker"
            empty="No matching media. Upload a file below."
          >
            {(file) => (
              <article className="media-card">
                <LibraryThumbnail file={file} />
                <p className="media-filename">{file.displayName}</p>
                <p className="field-hint">
                  {categoryLabels[file.category]} ·{' '}
                  {formatMediaBytes(file.sizeBytes)}
                </p>
                <Button
                  className="button-outline"
                  disabled={
                    disabled ||
                    attachments.some((item) => item.media.id === file.id)
                  }
                  aria-label={`Attach ${file.displayName}`}
                  onClick={() => attach(file)}
                >
                  Attach
                </Button>
              </article>
            )}
          </MediaLibraryResults>
          <h3>Upload new media</h3>
          <MediaUploader onUploaded={attach} />
        </section>
      )}
    </section>
  );
}
