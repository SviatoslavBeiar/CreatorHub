import { useQuery } from '@tanstack/react-query';
import { useEffect, useRef } from 'react';

import { Avatar } from '@/components/avatar';
import { useAuth } from '@/features/auth/auth-context';

import { profileImage } from './profile-api';
import type { ProfileImage } from './profile-model';

function ImageFallback({
  purpose,
  name,
}: {
  purpose: ProfileImage;
  name: string;
}) {
  return purpose === 'avatar' ? (
    <Avatar name={name} />
  ) : (
    <span
      className="profile-cover-fallback"
      aria-label="Default cover"
      role="img"
    />
  );
}

function BlobImage({ blob, alt }: { blob: Blob; alt: string }) {
  const image = useRef<HTMLImageElement>(null);
  useEffect(() => {
    const element = image.current;
    if (!element) return;
    const url = URL.createObjectURL(blob);
    element.src = url;
    return () => {
      element.removeAttribute('src');
      URL.revokeObjectURL(url);
    };
  }, [blob]);
  return <img ref={image} alt={alt} />;
}

export function ProfileImageView({
  url,
  purpose,
  name,
  decorative = false,
}: {
  url?: string;
  purpose: ProfileImage;
  name: string;
  decorative?: boolean;
}) {
  const { state, store } = useAuth();
  const viewer = state.status === 'authenticated' ? state.user.id : undefined;
  const ready = state.status !== 'loading';
  const image = useQuery({
    queryKey: ['profile-image', viewer, url],
    enabled: ready && Boolean(url),
    gcTime: 0,
    staleTime: Infinity,
    queryFn: ({ signal }) => {
      if (!url) throw new Error('Missing profile image URL.');
      const load = (token?: string) => profileImage(url, token, signal);
      return viewer ? store.authorized(load) : load();
    },
  });
  const alt = decorative
    ? ''
    : purpose === 'avatar'
      ? 'Profile avatar'
      : 'Profile cover';

  return (
    <span className={`profile-image profile-image-${purpose}`}>
      {ready && image.isSuccess ? (
        <BlobImage blob={image.data} alt={alt} />
      ) : (
        <ImageFallback purpose={purpose} name={name} />
      )}
    </span>
  );
}
