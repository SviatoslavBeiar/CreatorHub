import { isRecord } from '@/shared/api/response-values';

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
    )
      return url.href;
  } catch {
    return undefined;
  }
}

export function readSocialLinks(value: unknown) {
  if (!Array.isArray(value))
    throw new Error('Unexpected social links response.');
  const links: SocialLink[] = [];
  for (const link of value) {
    if (
      isRecord(link) &&
      isSocialPlatform(link.platform) &&
      typeof link.url === 'string'
    ) {
      const url = safeSocialUrl(link.url);
      if (url) links.push({ platform: link.platform, url });
    }
  }
  return links;
}

export function sameLinks(left: SocialLink[], right: SocialLink[]) {
  return (
    left.length === right.length &&
    left.every(
      (item, index) =>
        item.platform === right[index]?.platform &&
        item.url === right[index]?.url,
    )
  );
}
