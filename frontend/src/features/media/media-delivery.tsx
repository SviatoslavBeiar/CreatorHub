import { useQuery } from '@tanstack/react-query';
import { useCallback, useRef, useState } from 'react';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import { useAuth } from '@/features/auth/auth-context';
import { ApiError } from '@/shared/api/problem-details';

import {
  categoryLabels,
  mediaSourcePath,
  requestMediaAccess,
  type Attachment,
  type DeliveryVariant,
  type MediaFile,
  type MediaSource,
} from './media-api';
import { formatMediaBytes, mediaError } from './media-display';

function useMediaAccess(
  source: MediaSource,
  variant: DeliveryVariant,
  eager: boolean,
  keepPlaybackAuthorized = false,
  onAccessDenied?: () => void,
) {
  const { state, store } = useAuth();
  const viewer = state.status === 'authenticated' ? state.user.id : undefined;
  const owner = 'ownerMediaId' in source;
  const path = mediaSourcePath(source);
  return useQuery({
    queryKey: ['media', 'access', viewer, path, variant],
    enabled: eager && (owner ? Boolean(viewer) : state.status !== 'loading'),
    gcTime: 0,
    retry: false,
    queryFn: async ({ signal }) => {
      try {
        return await (viewer
          ? store.authorized((token) =>
              requestMediaAccess(path, variant, token, signal),
            )
          : requestMediaAccess(path, variant, undefined, signal));
      } catch (failure) {
        if (
          !signal.aborted &&
          failure instanceof ApiError &&
          [401, 403, 404].includes(failure.status)
        )
          onAccessDenied?.();
        throw failure;
      }
    },
    refetchInterval: (query) => {
      if (
        !keepPlaybackAuthorized ||
        query.state.status !== 'success' ||
        !query.state.data
      )
        return false;
      const expiry = Date.parse(query.state.data.expiresAt);
      const advance = Math.min(
        15000,
        Math.max(0, (expiry - query.state.dataUpdatedAt) / 3),
      );
      return Math.max(500, expiry - Date.now() - advance);
    },
  });
}

function Download({
  source,
  name,
  onAccessDenied,
}: {
  source: MediaSource;
  name: string;
  onAccessDenied?: () => void;
}) {
  const access = useMediaAccess(
    source,
    'content',
    false,
    false,
    onAccessDenied,
  );
  const pending = useRef(false);
  const [error, setError] = useState('');

  async function download() {
    if (pending.current) return;
    pending.current = true;
    setError('');
    try {
      const { data } = await access.refetch({ throwOnError: true });
      if (!data) throw new Error('No authorized download was returned.');
      const link = document.createElement('a');
      link.href = data.url;
      link.download = name;
      link.click();
    } catch (failure) {
      setError(mediaError(failure));
    } finally {
      pending.current = false;
    }
  }

  return (
    <>
      <Button
        className="button-outline"
        disabled={access.isFetching}
        onClick={() => void download()}
      >
        Download {name}
      </Button>
      {error && <FeedbackMessage error>{error}</FeedbackMessage>}
    </>
  );
}

function Player({
  source,
  file,
  alt,
  variant,
  onAccessDenied,
}: {
  source: MediaSource;
  file: MediaFile;
  alt: string;
  variant: DeliveryVariant;
  onAccessDenied?: () => void;
}) {
  const access = useMediaAccess(
    source,
    variant,
    true,
    file.category === 'VIDEO' || file.category === 'AUDIO',
    onAccessDenied,
  );
  const [attempt, setAttempt] = useState(0);
  const [recovering, setRecovering] = useState(false);
  const [failed, setFailed] = useState(false);
  const retried = useRef(false);
  const position = useRef(0);
  const player = useRef<HTMLMediaElement | null>(null);
  const connectPlayer = useCallback((element: HTMLMediaElement | null) => {
    const previous = player.current;
    player.current = element;
    if (previous && previous !== element) {
      queueMicrotask(() => {
        if (player.current === previous) return;
        previous.pause();
        previous.removeAttribute('src');
        previous.load();
      });
    }
  }, []);

  async function recover(manual = false) {
    if (!manual && retried.current) {
      setFailed(true);
      return;
    }
    retried.current = true;
    setFailed(false);
    setRecovering(true);
    try {
      await access.refetch({ throwOnError: true });
      setAttempt((value) => value + 1);
    } catch {
      setFailed(true);
    } finally {
      setRecovering(false);
    }
  }

  if (access.isError || failed) {
    if (variant === 'thumbnail')
      return (
        <span className="media-kind">{categoryLabels[file.category]}</span>
      );
    return (
      <>
        <FeedbackMessage error>
          {access.isError
            ? mediaError(access.error)
            : 'This browser could not load or play the media.'}
        </FeedbackMessage>
        <Button className="button-outline" onClick={() => void recover(true)}>
          Retry media
        </Button>
      </>
    );
  }
  if (!access.data || recovering)
    return (
      <p className="media-kind" role="status">
        Loading {variant === 'thumbnail' ? 'thumbnail' : 'media'}…
      </p>
    );

  const mediaProps = {
    src: access.data.url,
    onError: () => void recover(),
  };
  if (file.category === 'IMAGE') {
    return (
      <img
        key={attempt}
        className="media-image"
        {...mediaProps}
        alt={alt}
        loading="lazy"
        width={variant === 'content' ? (file.width ?? undefined) : undefined}
        height={variant === 'content' ? (file.height ?? undefined) : undefined}
      />
    );
  }

  const playable = {
    ...mediaProps,
    ref: connectPlayer,
    controls: true,
    preload: 'metadata' as const,
    'aria-label': file.displayName,
    onTimeUpdate: (event: React.SyntheticEvent<HTMLMediaElement>) => {
      position.current = event.currentTarget.currentTime;
    },
    onLoadedMetadata: (event: React.SyntheticEvent<HTMLMediaElement>) => {
      if (position.current > 0) {
        event.currentTarget.currentTime = Math.min(
          position.current,
          event.currentTarget.duration || position.current,
        );
      }
    },
  };
  return file.category === 'VIDEO' ? (
    <video key={attempt} className="media-video" {...playable} playsInline />
  ) : (
    <audio key={attempt} className="media-audio" {...playable} />
  );
}

export function LibraryThumbnail({ file }: { file: MediaFile }) {
  return (
    <div className="media-thumb">
      {file.category === 'IMAGE' && file.hasThumbnail ? (
        <Player
          source={{ ownerMediaId: file.id }}
          file={file}
          variant="thumbnail"
          alt=""
        />
      ) : (
        <span className="media-kind">{categoryLabels[file.category]}</span>
      )}
    </div>
  );
}

export function AuthorizedMedia({
  source,
  file,
  altText,
  onAccessDenied,
}: {
  source: MediaSource;
  file: MediaFile;
  altText?: string;
  onAccessDenied?: () => void;
}) {
  if (file.category === 'DOCUMENT')
    return (
      <Download
        source={source}
        name={file.displayName}
        onAccessDenied={onAccessDenied}
      />
    );
  return (
    <Player
      source={source}
      file={file}
      variant="content"
      alt={altText || file.displayName}
      onAccessDenied={onAccessDenied}
    />
  );
}

export function PostAttachments({
  attachments,
  publicPost,
  onAccessDenied,
}: {
  attachments: Attachment[];
  publicPost?: { creatorSlug: string; postSlug: string };
  onAccessDenied?: () => void;
}) {
  if (!attachments.length) return null;
  return (
    <section className="post-attachments" aria-label="Attachments">
      <h2>Attachments</h2>
      {attachments.map(({ id, media, caption, altText }) => (
        <figure key={id} className="media-attachment">
          <AuthorizedMedia
            source={
              publicPost
                ? { ...publicPost, attachmentId: id }
                : { ownerMediaId: media.id }
            }
            file={media}
            altText={altText}
            onAccessDenied={onAccessDenied}
          />
          <figcaption className="media-filename">
            {media.displayName} · {formatMediaBytes(media.sizeBytes)}
            {caption && <p>{caption}</p>}
          </figcaption>
        </figure>
      ))}
    </section>
  );
}
