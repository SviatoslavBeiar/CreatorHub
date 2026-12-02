import { useQuery } from '@tanstack/react-query';
import { useEffect, useRef } from 'react';

import { Avatar } from '@/components/avatar';
import { useAuth } from '@/features/auth/auth-context';

import { profileImage, type ProfileImage } from '@/shared/api/profile-media';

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
  context = 'Profile',
}: {
  url?: string;
  purpose: ProfileImage;
  name: string;
  decorative?: boolean;
  context?: 'Profile' | 'Creator';
}) {
  const { state, store } = useAuth();
  const viewer = state.status === 'authenticated' ? state.user.id : undefined;
  const ready = state.status !== 'loading';
  const creatorImage = url?.startsWith('/api/v1/creators/');
  const image = useQuery({
    queryKey: ['profile-image', viewer, url],
    enabled: ready && Boolean(url),
    gcTime: 0,
    staleTime: creatorImage ? 10_000 : Infinity,
    refetchOnWindowFocus: creatorImage ? 'always' : undefined,
    refetchOnReconnect: creatorImage ? 'always' : undefined,
    queryFn: ({ signal }) => {
      if (!url) throw new Error('Missing profile image URL.');
      const load = (token?: string) => profileImage(url, token, signal);
      return viewer ? store.authorized(load) : load();
    },
  });
  const alt = decorative ? '' : `${context} ${purpose}`;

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
