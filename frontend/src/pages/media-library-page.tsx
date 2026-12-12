import { useState } from 'react';

import { Button } from '@/components/button';
import { ConfirmationDialog } from '@/components/confirmation-dialog';
import { categoryLabels, type MediaFile } from '@/features/media/media-api';
import {
  AuthorizedMedia,
  LibraryThumbnail,
} from '@/features/media/media-delivery';
import { formatMediaBytes, mediaError } from '@/features/media/media-display';
import { MediaLibraryResults } from '@/features/media/media-library';
import {
  useMediaDelete,
  useMediaQuota,
  useMediaRename,
} from '@/features/media/media-queries';
import { MediaUploader } from '@/features/media/media-ui';
import { PostDate } from '@/features/post/post-cards';
import { ProfileQueryData } from '@/features/profile/profile-ui';

function StorageUsage() {
  const quota = useMediaQuota();
  return (
    <section className="surface" aria-label="Storage quota">
      <h2>Storage usage</h2>
      <ProfileQueryData
        query={quota}
        loading="Checking quota…"
        formatFailure={mediaError}
      >
        {(usage) => (
          <div className="media-quota">
            <p>
              {formatMediaBytes(usage.usedBytes)} used of{' '}
              {formatMediaBytes(usage.maximumBytes)}
            </p>
            <meter
              min={0}
              max={usage.maximumBytes || 1}
              value={Math.min(
                usage.usedBytes + usage.reservedBytes,
                usage.maximumBytes,
              )}
              aria-label="Used and reserved storage"
            />
            <p>
              {formatMediaBytes(usage.availableBytes)} available
              {usage.reservedBytes > 0 &&
                ` · ${formatMediaBytes(usage.reservedBytes)} reserved`}
            </p>
          </div>
        )}
      </ProfileQueryData>
    </section>
  );
}

function LibraryCard({ file }: { file: MediaFile }) {
  const [preview, setPreview] = useState(false);
  const [dialog, setDialog] = useState<'rename' | 'delete'>();
  const [name, setName] = useState(file.displayName);
  const remove = useMediaDelete();
  const rename = useMediaRename();
  return (
    <article className="surface media-card" aria-label={file.displayName}>
      <LibraryThumbnail file={file} />
      <h3 className="media-filename">{file.displayName}</h3>
      <p className="field-hint">
        {categoryLabels[file.category]} · {formatMediaBytes(file.sizeBytes)} ·{' '}
        <PostDate value={file.createdAt} />
      </p>
      <div className="button-row">
        <Button
          className="button-outline"
          aria-expanded={preview}
          aria-label={`${preview ? 'Hide preview for' : 'Preview'} ${file.displayName}`}
          onClick={() => setPreview(!preview)}
        >
          {preview ? 'Hide preview' : 'Preview'}
        </Button>
        <Button
          className="button-outline"
          aria-label={`Rename ${file.displayName}`}
          onClick={() => {
            setName(file.displayName);
            setDialog('rename');
          }}
        >
          Rename
        </Button>
        <Button
          className="button-outline"
          aria-label={`Delete ${file.displayName}`}
          onClick={() => setDialog('delete')}
        >
          Delete
        </Button>
      </div>
      {preview && (
        <AuthorizedMedia file={file} source={{ ownerMediaId: file.id }} />
      )}
      {dialog === 'rename' && (
        <ConfirmationDialog
          title="Rename media"
          description="Change the display filename."
          confirmLabel="Save filename"
          dismiss={() => setDialog(undefined)}
          formatFailure={mediaError}
          action={async () => {
            await rename.mutateAsync({ file, displayName: name.trim() });
          }}
        >
          <label className="staff-field">
            Display filename
            <input
              maxLength={180}
              required
              value={name}
              onChange={(event) => setName(event.currentTarget.value)}
            />
          </label>
        </ConfirmationDialog>
      )}
      {dialog === 'delete' && (
        <ConfirmationDialog
          title="Delete media?"
          confirmLabel="Delete media"
          description="Detach this file from its post before deleting it. Deletion removes the stored file."
          dismiss={() => setDialog(undefined)}
          formatFailure={mediaError}
          action={async () => {
            await remove.mutateAsync(file.id);
          }}
        />
      )}
    </article>
  );
}

export function MediaLibraryPage() {
  return (
    <>
      <header className="page-heading">
        <h1>Media Library</h1>
        <p>Upload and organize the files you attach to posts.</p>
      </header>
      <div className="studio-media-controls">
        <section className="surface">
          <h2>Upload a file</h2>
          <MediaUploader />
        </section>
        <StorageUsage />
      </div>
      <section className="studio-library-results" aria-label="Your files">
        <h2>Your files</h2>
        <MediaLibraryResults
          show="grid"
          empty="No media matches these filters."
        >
          {(file) => <LibraryCard file={file} />}
        </MediaLibraryResults>
      </section>
    </>
  );
}
