import type { SocialLink } from '@/shared/lib/social-links';

export const visibilities = ['PUBLIC', 'REGISTERED_USERS', 'PRIVATE'] as const;
export type ProfileVisibility = (typeof visibilities)[number];

export type { ProfileImage } from '@/shared/api/profile-media';

export type Profile = {
  username: string;
  displayName: string;
  bio?: string;
  location?: string;
  avatarUrl?: string;
  coverUrl?: string;
  socialLinks: SocialLink[];
};

export type OwnProfile = Profile & {
  id: string;
  email: string;
  visibility: ProfileVisibility;
  createdAt: string;
  updatedAt: string;
};

export type ProfilePatch = {
  username?: string;
  displayName?: string;
  bio?: string | null;
  location?: string | null;
  visibility?: ProfileVisibility;
  socialLinks?: SocialLink[];
};

export type DiscoveryItem = Pick<
  Profile,
  'username' | 'displayName' | 'bio' | 'avatarUrl'
>;

export function isProfileVisibility(
  value: unknown,
): value is ProfileVisibility {
  return visibilities.some((item) => item === value);
}

export const visibilityText: Record<
  ProfileVisibility,
  { label: string; detail: string }
> = {
  PUBLIC: {
    label: 'Public',
    detail: 'Anyone can view your profile and find it in people search.',
  },
  REGISTERED_USERS: {
    label: 'Registered users',
    detail: 'Signed-in CreatorHub accounts can view and find your profile.',
  },
  PRIVATE: {
    label: 'Private',
    detail: 'Only you can see your profile. It is hidden from people search.',
  },
};
