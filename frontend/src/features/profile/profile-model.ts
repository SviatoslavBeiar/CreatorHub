export const visibilities = ['PUBLIC', 'REGISTERED_USERS', 'PRIVATE'] as const;
export type ProfileVisibility = (typeof visibilities)[number];

export const socialPlatforms = [
  'WEBSITE',
  'GITHUB',
  'INSTAGRAM',
  'YOUTUBE',
  'TIKTOK',
  'TWITCH',
  'LINKEDIN',
  'X',
  'OTHER',
] as const;
export type SocialPlatform = (typeof socialPlatforms)[number];

export type SocialLink = { platform: SocialPlatform; url: string };
export type ProfileImage = 'avatar' | 'cover';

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

export function isSocialPlatform(value: unknown): value is SocialPlatform {
  return socialPlatforms.some((item) => item === value);
}

export function safeSocialUrl(value: string) {
  if (value.length > 2048 || !/^https:\/\//i.test(value)) return undefined;
  try {
    const url = new URL(value);
    if (
      url.protocol === 'https:' &&
      url.hostname &&
      !url.username &&
      !url.password
    ) {
      return url.href;
    }
  } catch {
    return undefined;
  }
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

export const platformNames: Record<SocialPlatform, string> = {
  WEBSITE: 'Website',
  GITHUB: 'GitHub',
  INSTAGRAM: 'Instagram',
  YOUTUBE: 'YouTube',
  TIKTOK: 'TikTok',
  TWITCH: 'Twitch',
  LINKEDIN: 'LinkedIn',
  X: 'X',
  OTHER: 'Other',
};
