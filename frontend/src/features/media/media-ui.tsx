import { useEffect, useRef, useState } from 'react';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import type { UploadProgress } from '@/shared/api/multipart-upload';

import {
  categoryLabels,
  isMediaCategory,
  mediaCategories,
  mediaExtensions,
  type MediaCategory,
  type MediaFile,
} from './media-api';
import { useMediaQuota, useMediaUpload } from './media-queries';
import { formatMediaBytes, mediaError } from './media-display';

export function MediaUploader({
  onUploaded,
}: {
  onUploaded?: (file: MediaFile) => void;
}) {
  const quota = useMediaQuota();
  const upload = useMediaUpload();
  const [category, setCategory] = useState<MediaCategory>('IMAGE');
  const [file, setFile] = useState<File>();
  const [progress, setProgress] = useState<UploadProgress>();
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [dragged, setDragged] = useState(false);
  const active = useRef<AbortController | null>(null);
  const selection = useRef<HTMLInputElement>(null);
  useEffect(() => () => active.current?.abort(), []);

  const limit = quota.data?.limits[category];
  const busy = upload.isPending;
  const waitingForValidation = progress && progress.sent >= progress.total;

  function choose(candidate?: File) {
    if (active.current) return;
    setError('');
    setNotice('');
    setFile(candidate);
  }

  async function send() {
    if (active.current || !file || limit === undefined) return;
    setError('');
    setNotice('');
    if (file.size === 0 || file.size > limit) {
      setError(
        `Choose a file larger than zero and at most ${formatMediaBytes(limit)}.`,
      );
      return;
    }
    if (
      !mediaExtensions[category]
        .split(',')
        .some((extension) => file.name.toLowerCase().endsWith(extension))
    ) {
      setError(
        `Choose a supported ${categoryLabels[category].toLowerCase()} file.`,
      );
      return;
    }
    const request = new AbortController();
    active.current = request;
    setProgress(undefined);
    try {
      const uploaded = await upload.mutateAsync({
        file,
        category,
        options: { signal: request.signal, onProgress: setProgress },
      });
      if (request.signal.aborted) return;
      setNotice(`${uploaded.displayName} is ready.`);
      setFile(undefined);
      if (selection.current) selection.current.value = '';
      onUploaded?.(uploaded);
    } catch (failure) {
      if (!request.signal.aborted) setError(mediaError(failure));
    } finally {
      active.current = null;
      setProgress(undefined);
    }
  }

  return (
    <section className="media-upload" aria-label="Upload media">
      <label className="staff-field">
        Media category
        <select
          value={category}
          disabled={busy}
          onChange={(event) => {
            const value = event.currentTarget.value;
            if (isMediaCategory(value)) setCategory(value);
          }}
        >
          {mediaCategories.map((value) => (
            <option key={value} value={value}>
              {categoryLabels[value]}
            </option>
          ))}
        </select>
      </label>
      <div
        className={dragged ? 'media-drop media-drop-active' : 'media-drop'}
        onDragOver={(event) => {
          event.preventDefault();
          if (!busy) setDragged(true);
        }}
        onDragLeave={() => setDragged(false)}
        onDrop={(event) => {
          event.preventDefault();
          setDragged(false);
          if (busy) return;
          if (event.dataTransfer.files.length > 1) {
            setNotice('');
            setError('Upload one file at a time.');
            return;
          }
          if (selection.current) selection.current.value = '';
          choose(event.dataTransfer.files[0]);
        }}
      >
        <label className="staff-field">
          Choose media file
          <input
            ref={selection}
            type="file"
            accept={mediaExtensions[category]}
            disabled={busy}
            onChange={(event) => choose(event.currentTarget.files?.[0])}
          />
        </label>
        <p className="field-hint">
          Drop one file here
          {limit !== undefined && ` · ${formatMediaBytes(limit)} maximum`}
        </p>
      </div>
      {file && (
        <p className="media-filename">
          {file.name} · {formatMediaBytes(file.size)}
        </p>
      )}
      {quota.isError && (
        <FeedbackMessage error>
          Could not load upload limits.{' '}
          <Button className="button-quiet" onClick={() => void quota.refetch()}>
            Retry
          </Button>
        </FeedbackMessage>
      )}
      {error && <FeedbackMessage error>{error}</FeedbackMessage>}
      {notice && <FeedbackMessage>{notice}</FeedbackMessage>}
      {busy && (
        <div className="media-progress">
          <progress
            aria-label="Upload progress"
            max={progress?.total || undefined}
            value={progress?.sent}
          />
          <span role="status">
            {waitingForValidation
              ? 'Validating and storing file…'
              : progress && progress.total > 0
                ? `Uploading ${Math.floor((progress.sent * 100) / progress.total)}%`
                : 'Preparing upload…'}
          </span>
        </div>
      )}
      <div className="button-row">
        <Button
          className="button-primary"
          disabled={busy || !file || limit === undefined}
          onClick={() => void send()}
        >
          Upload file
        </Button>
        {busy && (
          <Button
            className="button-outline"
            onClick={() => {
              active.current?.abort();
              setNotice('Upload canceled.');
            }}
          >
            Cancel upload
          </Button>
        )}
      </div>
    </section>
  );
}
