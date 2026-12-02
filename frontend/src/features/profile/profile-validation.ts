import {
  safeSocialUrl,
  type OwnProfile,
  type ProfilePatch,
  type SocialLink,
} from './profile-model';

const usernamePattern = /^[a-z0-9_]{3,32}$/;
const reservedUsernames = new Set([
  'admin',
  'administrator',
  'moderator',
  'support',
  'creatorhub',
  'system',
  'api',
  'login',
  'register',
  'settings',
  'dashboard',
  'null',
  'undefined',
  'me',
  'search',
  'media',
  'username-availability',
  'by-username',
]);

export type ProfileDraft = {
  displayName: string;
  username: string;
  bio: string;
  location: string;
  socialLinks: SocialLink[];
};

export function draftFrom(profile: OwnProfile): ProfileDraft {
  return {
    displayName: profile.displayName,
    username: profile.username,
    bio: profile.bio ?? '',
    location: profile.location ?? '',
    socialLinks: profile.socialLinks,
  };
}

function sameLinks(left: SocialLink[], right: SocialLink[]) {
  return (
    left.length === right.length &&
    left.every(
      (item, index) =>
        item.platform === right[index]?.platform &&
        item.url === right[index]?.url,
    )
  );
}

export function unchangedDraft(draft: ProfileDraft, saved: ProfileDraft) {
  return (
    draft.displayName === saved.displayName &&
    draft.username === saved.username &&
    draft.bio === saved.bio &&
    draft.location === saved.location &&
    sameLinks(draft.socialLinks, saved.socialLinks)
  );
}

type Validation =
  { patch: ProfilePatch } | { error: string; field: keyof ProfileDraft };

export function profilePatch(
  draft: ProfileDraft,
  saved: ProfileDraft,
): Validation {
  const displayName = draft.displayName.trim();
  const username = draft.username.trim().toLowerCase();
  const bio = draft.bio.trim();
  const location = draft.location.trim();
  if (!displayName || displayName.length > 100) {
    return {
      error: 'Enter a display name from 1 to 100 characters.',
      field: 'displayName',
    };
  }
  if (
    username !== saved.username.toLowerCase() &&
    !usernamePattern.test(username)
  ) {
    return {
      error: 'Use 3 to 32 letters, numbers, or underscores for your username.',
      field: 'username',
    };
  }
  if (
    username !== saved.username.toLowerCase() &&
    reservedUsernames.has(username)
  ) {
    return {
      error: 'This username is reserved. Choose another.',
      field: 'username',
    };
  }
  if (bio.length > 1000)
    return {
      error: 'Use at most 1,000 characters for your biography.',
      field: 'bio',
    };
  if (location.length > 100)
    return {
      error: 'Use at most 100 characters for your location.',
      field: 'location',
    };

  const links: SocialLink[] = [];
  for (const item of draft.socialLinks) {
    const url = safeSocialUrl(item.url.trim());
    if (!url)
      return {
        error:
          'Use a full HTTPS URL without credentials for every social link.',
        field: 'socialLinks',
      };
    if (links.some((link) => link.url === url))
      return {
        error: 'Use each social link URL only once.',
        field: 'socialLinks',
      };
    links.push({ platform: item.platform, url });
  }

  const patch: ProfilePatch = {};
  if (displayName !== saved.displayName) patch.displayName = displayName;
  if (username !== saved.username.toLowerCase()) patch.username = username;
  if (bio !== saved.bio) patch.bio = bio || null;
  if (location !== saved.location) patch.location = location || null;
  if (!sameLinks(links, saved.socialLinks)) patch.socialLinks = links;
  return { patch };
}
