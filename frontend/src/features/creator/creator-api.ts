import { writeWithCsrf } from '@/features/auth/auth-api';
import { requestJson } from '@/shared/api/http-client';
import { readImageUrl, type ProfileImage } from '@/shared/api/profile-media';
import { isInstant, isRecord } from '@/shared/api/response-values';
import { readSocialLinks, type SocialLink } from '@/shared/lib/social-links';

const root = '/v1/creators';

export type Category = {
  id: string;
  slug: string;
  name: string;
  description?: string;
};
export type PublicationStatus = 'DRAFT' | 'PUBLISHED' | 'UNPUBLISHED';
export type MissingField = 'tagline' | 'about' | 'categorySlugs';
export type Overview = {
  publicationStatus: PublicationStatus;
  publishedAt?: string;
  followerCount: number;
  missingFields: MissingField[];
};
export type CreatorSummary = {
  id: string;
  slug: string;
  displayName: string;
  tagline?: string;
  avatarUrl?: string;
  coverUrl?: string;
  categories: Category[];
  followerCount: number;
  publishedAt?: string;
};
export type PublicCreator = CreatorSummary & {
  about?: string;
  socialLinks: SocialLink[];
  following: boolean;
};
export type OwnerCreator = CreatorSummary &
  Overview & {
    about?: string;
    socialLinks: SocialLink[];
    createdAt: string;
    updatedAt: string;
  };
export type CreatorPatch = {
  slug?: string;
  displayName?: string;
  tagline?: string | null;
  about?: string | null;
  categorySlugs?: string[];
  socialLinks?: SocialLink[];
};
export type OnboardingStatus = {
  state: 'ELIGIBLE' | 'COMPLETED';
  rulesVersion: string;
};
export type Onboarding = {
  slug: string;
  displayName: string;
  tagline: string;
  about?: string;
  categorySlugs: string[];
  acceptRules: true;
  rulesVersion: string;
};
export type CreatorSort = 'recent' | 'name' | 'followers';
export type CreatorFilters = {
  q?: string;
  category?: string;
  sort: CreatorSort;
  page: number;
};
type CreatorPage = {
  items: CreatorSummary[];
  page: number;
  size: number;
  total: number;
};

function text(value: unknown) {
  return typeof value === 'string' ? value : undefined;
}

function count(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}

function readCategory(value: unknown): Category {
  if (
    !isRecord(value) ||
    typeof value.id !== 'string' ||
    typeof value.slug !== 'string' ||
    typeof value.name !== 'string'
  )
    throw new Error('Unexpected creator category response.');
  return {
    id: value.id,
    slug: value.slug,
    name: value.name,
    description: text(value.description),
  };
}

function readSummary(value: unknown): CreatorSummary {
  if (
    !isRecord(value) ||
    typeof value.id !== 'string' ||
    typeof value.slug !== 'string' ||
    typeof value.displayName !== 'string' ||
    !count(value.followerCount) ||
    !Array.isArray(value.categories)
  )
    throw new Error('Unexpected creator response.');
  return {
    id: value.id,
    slug: value.slug,
    displayName: value.displayName,
    tagline: text(value.tagline),
    avatarUrl: readImageUrl(value.avatarUrl, 'creators'),
    coverUrl: readImageUrl(value.coverUrl, 'creators'),
    categories: value.categories.map(readCategory),
    followerCount: value.followerCount,
    publishedAt: isInstant(value.publishedAt) ? value.publishedAt : undefined,
  };
}

function missingField(value: unknown): value is MissingField {
  return value === 'tagline' || value === 'about' || value === 'categorySlugs';
}

function publicationStatus(value: unknown): value is PublicationStatus {
  return value === 'DRAFT' || value === 'PUBLISHED' || value === 'UNPUBLISHED';
}

function readOverview(value: unknown): Overview {
  if (
    !isRecord(value) ||
    !publicationStatus(value.publicationStatus) ||
    !count(value.followerCount) ||
    !Array.isArray(value.missingFields) ||
    !value.missingFields.every(missingField)
  ) {
    throw new Error('Unexpected creator overview response.');
  }
  return {
    publicationStatus: value.publicationStatus,
    publishedAt: isInstant(value.publishedAt) ? value.publishedAt : undefined,
    followerCount: value.followerCount,
    missingFields: value.missingFields,
  };
}

function readOwner(value: unknown): OwnerCreator {
  if (
    !isRecord(value) ||
    !isInstant(value.createdAt) ||
    !isInstant(value.updatedAt)
  ) {
    throw new Error('Unexpected creator studio response.');
  }
  return {
    ...readSummary(value),
    ...readOverview(value),
    about: text(value.about),
    socialLinks: readSocialLinks(value.socialLinks),
    createdAt: value.createdAt,
    updatedAt: value.updatedAt,
  };
}

function readPage(value: unknown): CreatorPage {
  if (
    !isRecord(value) ||
    !Array.isArray(value.items) ||
    !count(value.page) ||
    !count(value.size) ||
    value.size < 1 ||
    !count(value.total)
  )
    throw new Error('Unexpected creator page response.');
  return {
    items: value.items.map(readSummary),
    page: value.page,
    size: value.size,
    total: value.total,
  };
}

function read(path: `/${string}`, token?: string, signal?: AbortSignal) {
  return requestJson(path, {
    headers: token ? { Authorization: `Bearer ${token}` } : undefined,
    signal,
  });
}

export async function categories(signal?: AbortSignal) {
  const value = await read(`${root}/categories`, undefined, signal);
  if (!Array.isArray(value))
    throw new Error('Unexpected creator categories response.');
  return value.map(readCategory);
}

export async function creator(
  slug: string,
  token?: string,
  signal?: AbortSignal,
): Promise<PublicCreator> {
  const value = await read(
    `${root}/${encodeURIComponent(slug)}`,
    token,
    signal,
  );
  if (!isRecord(value) || typeof value.following !== 'boolean')
    throw new Error('Unexpected public creator response.');
  return {
    ...readSummary(value),
    about: text(value.about),
    socialLinks: readSocialLinks(value.socialLinks),
    following: value.following,
  };
}

export async function discover(
  { q, category, sort, page }: CreatorFilters,
  signal?: AbortSignal,
) {
  const params = new URLSearchParams({ sort, page: String(page) });
  if (q) params.set('q', q);
  if (category) params.set('category', category);
  return readPage(await read(`${root}?${params}`, undefined, signal));
}

export async function following(
  token: string,
  page: number,
  signal?: AbortSignal,
) {
  return readPage(
    await read(`/v1/users/me/following?page=${page}`, token, signal),
  );
}

export async function onboardingStatus(
  token: string,
  signal?: AbortSignal,
): Promise<OnboardingStatus> {
  const value = await read(`${root}/me/onboarding-status`, token, signal);
  if (
    !isRecord(value) ||
    (value.state !== 'ELIGIBLE' && value.state !== 'COMPLETED') ||
    typeof value.rulesVersion !== 'string'
  )
    throw new Error('Unexpected creator onboarding status.');
  return { state: value.state, rulesVersion: value.rulesVersion };
}

export async function onboard(token: string, payload: Onboarding) {
  return readOwner(
    await writeWithCsrf(`${root}/onboarding`, { token, payload }),
  );
}

export async function owner(token: string, signal?: AbortSignal) {
  return readOwner(await read(`${root}/me`, token, signal));
}

export async function overview(token: string, signal?: AbortSignal) {
  return readOverview(await read(`${root}/me/overview`, token, signal));
}

export async function edit(token: string, payload: CreatorPatch) {
  return readOwner(
    await writeWithCsrf(`${root}/me`, { method: 'PATCH', token, payload }),
  );
}

export async function publication(
  token: string,
  action: 'publish' | 'unpublish',
) {
  return readOwner(await writeWithCsrf(`${root}/me/${action}`, { token }));
}

export async function image(
  token: string,
  purpose: ProfileImage,
  file: File | null,
) {
  if (!file) {
    await writeWithCsrf(`${root}/me/${purpose}`, { method: 'DELETE', token });
    return undefined;
  }
  const payload = new FormData();
  payload.set('file', file);
  const value = await writeWithCsrf(`${root}/me/${purpose}`, {
    token,
    payload,
  });
  const url = isRecord(value) ? readImageUrl(value.url, 'creators') : undefined;
  if (!url) throw new Error('Unexpected creator image response.');
  return url;
}

export async function follow(token: string, slug: string, value: boolean) {
  await writeWithCsrf(`${root}/${encodeURIComponent(slug)}/follow`, {
    method: value ? 'PUT' : 'DELETE',
    token,
  });
}
