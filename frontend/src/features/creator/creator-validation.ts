import {
  safeSocialUrl,
  sameLinks,
  type SocialLink,
} from '@/shared/lib/social-links';

import type { CreatorPatch, OwnerCreator } from './creator-api';

const slugPattern = /^[a-z0-9]+(?:-[a-z0-9]+)*$/;
const reserved = new Set([
  'admin',
  'moderation',
  'support',
  'creatorhub',
  'system',
  'api',
  'dashboard',
  'settings',
  'studio',
  'discover',
  'search',
  'me',
  'media',
  'onboarding',
  'categories',
  'slug-availability',
]);

export type CreatorDraft = {
  displayName: string;
  slug: string;
  tagline: string;
  about: string;
  categorySlugs: string[];
  socialLinks: SocialLink[];
};

export function emptyCreatorDraft(): CreatorDraft {
  return {
    displayName: '',
    slug: '',
    tagline: '',
    about: '',
    categorySlugs: [],
    socialLinks: [],
  };
}

export function creatorDraft(creator: OwnerCreator): CreatorDraft {
  return {
    displayName: creator.displayName,
    slug: creator.slug,
    tagline: creator.tagline ?? '',
    about: creator.about ?? '',
    categorySlugs: creator.categories.map((category) => category.slug),
    socialLinks: creator.socialLinks,
  };
}

export function normalizeSlug(slug: string) {
  return slug.trim().toLowerCase();
}

export function validateIdentity(draft: CreatorDraft, needsTagline: boolean) {
  const name = draft.displayName.trim();
  const slug = normalizeSlug(draft.slug);
  if (!name || name.length > 80)
    return 'Enter a creator display name from 1 to 80 characters.';
  if (slug.length < 3 || slug.length > 50 || !slugPattern.test(slug)) {
    return 'Use 3 to 50 letters, numbers, or single hyphens between words for the creator slug.';
  }
  if (reserved.has(slug))
    return 'This creator slug is reserved. Choose another.';
  const tagline = draft.tagline.trim();
  if (tagline.length > 160 || (needsTagline && !tagline)) {
    return needsTagline
      ? 'Enter a tagline from 1 to 160 characters.'
      : 'Use at most 160 characters for your tagline.';
  }
}

export function validateDetails(draft: CreatorDraft, needsAbout: boolean) {
  if (draft.categorySlugs.length < 1 || draft.categorySlugs.length > 3)
    return 'Choose one to three categories.';
  const about = draft.about.trim();
  if (about.length > 3000 || (needsAbout && !about)) {
    return needsAbout
      ? 'Enter an about description from 1 to 3,000 characters.'
      : 'Use at most 3,000 characters in your about description.';
  }
}

function sameCategories(left: string[], right: string[]) {
  return (
    left.length === right.length && left.every((item) => right.includes(item))
  );
}

export function creatorDraftUnchanged(
  draft: CreatorDraft,
  saved: CreatorDraft,
) {
  return (
    draft.displayName === saved.displayName &&
    draft.slug === saved.slug &&
    draft.tagline === saved.tagline &&
    draft.about === saved.about &&
    sameCategories(draft.categorySlugs, saved.categorySlugs) &&
    sameLinks(draft.socialLinks, saved.socialLinks)
  );
}

export function creatorPatch(
  draft: CreatorDraft,
  saved: CreatorDraft,
): { error: string } | { patch: CreatorPatch } {
  const links: SocialLink[] = [];
  for (const link of draft.socialLinks) {
    const url = safeSocialUrl(link.url.trim());
    if (!url)
      return {
        error:
          'Use a full HTTPS URL without credentials for every social link.',
      };
    if (links.some((item) => item.url === url))
      return { error: 'Use each social link URL only once.' };
    links.push({ platform: link.platform, url });
  }
  const patch: CreatorPatch = {};
  const displayName = draft.displayName.trim();
  const slug = normalizeSlug(draft.slug);
  const tagline = draft.tagline.trim();
  const about = draft.about.trim();
  if (displayName !== saved.displayName) patch.displayName = displayName;
  if (slug !== saved.slug) patch.slug = slug;
  if (tagline !== saved.tagline) patch.tagline = tagline || null;
  if (about !== saved.about) patch.about = about || null;
  if (!sameCategories(draft.categorySlugs, saved.categorySlugs))
    patch.categorySlugs = draft.categorySlugs;
  if (!sameLinks(links, saved.socialLinks)) patch.socialLinks = links;
  return { patch };
}
