// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, cleanup, render, screen, waitFor } from '@testing-library/react';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { afterEach, expect, it, vi } from 'vitest';

import { AuthProvider } from '@/features/auth/auth-provider';
import { createAuthStore } from '@/features/auth/auth-store';
import { PublicPostPage } from '@/pages/post-reader-pages';

const date = '2026-03-01T10:00:00Z';
const creator = { slug: 'fixture-creator', displayName: 'Fixture Creator' };
const path = `/c/${creator.slug}/posts/paid-update`;
const endpoint = `/api/v1/creators/${creator.slug}/posts/paid-update`;
const tier = {
  id: '87416aba-420c-47fc-9e7a-810416697279',
  name: 'Inner Circle',
};
const viewer = {
  id: '00cd3a74-2f65-45db-b290-c8418cd9d25a',
  email: 'member@example.test',
  username: 'test_member',
  displayName: 'Test Member',
  roles: ['USER'],
  accountStatus: 'ACTIVE',
  emailVerified: true,
  createdAt: date,
};
const post = {
  id: '892aab9c-a3de-4aad-b382-eea870923aa7',
  title: 'Paid update',
  slug: 'paid-update',
  teaser: 'Public introduction',
  audience: 'SELECTED_TIERS',
  tags: [],
  publishedAt: date,
  creator,
  following: false,
  requiredTiers: [tier],
  content: [{ type: 'paragraph', spans: [{ text: 'Private body' }] }],
  attachments: [
    {
      id: 'attachment',
      media: {
        id: 'private-media',
        displayName: 'Private film',
        sizeBytes: 123,
        category: 'VIDEO',
        contentType: 'video/mp4',
        createdAt: date,
        updatedAt: date,
      },
    },
  ],
};

function renderReader(
  authenticated: boolean,
  postResponse: (authorized: boolean) => Response,
  onMedia = vi.fn(),
  mediaAllowed = false,
) {
  const fetcher = vi.fn(async (input: string, init?: RequestInit) => {
    const url = new URL(input, 'http://127.0.0.1:3000');
    if (url.pathname === '/api/v1/auth/csrf')
      return Response.json({ token: 'test-csrf' });
    if (url.pathname === '/api/v1/auth/refresh') {
      return authenticated
        ? Response.json({
            accessToken: 'test-bearer',
            expiresIn: 900,
            user: viewer,
          })
        : Response.json({ code: 'invalid_session' }, { status: 401 });
    }
    if (url.pathname === '/api/v1/auth/me') return Response.json(viewer);
    if (url.pathname === endpoint)
      return postResponse(new Headers(init?.headers).has('Authorization'));
    if (url.pathname.startsWith(`${endpoint}/media/`)) {
      onMedia();
      return mediaAllowed
        ? Response.json({
            url: `${endpoint}/media/attachment/content`,
            expiresAt: new Date(Date.now() + 90_000).toISOString(),
          })
        : Response.json({ code: 'media_not_found' }, { status: 404 });
    }
    if (url.pathname === '/api/v1/users/me/memberships')
      return Response.json({ items: [], page: 0, size: 1, total: 0 });
    if (url.pathname.endsWith('/tiers')) return Response.json({ tiers: [] });
    return new Response(null, { status: 404 });
  });
  vi.stubGlobal('fetch', fetcher);
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  const store = createAuthStore(() => client.clear());
  const router = createMemoryRouter(
    [{ path: '/c/:creatorSlug/posts/:postSlug', element: <PublicPostPage /> }],
    { initialEntries: [path] },
  );
  render(
    <QueryClientProvider client={client}>
      <AuthProvider store={store}>
        <RouterProvider router={router} />
      </AuthProvider>
    </QueryClientProvider>,
  );
  return { client, store };
}

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

it('shows only a teaser and safe tier names for a locked post and never requests attachments', async () => {
  const media = vi.fn();
  renderReader(
    false,
    () => Response.json({ ...post, access: 'LOCKED' }),
    media,
  );
  await screen.findByRole('heading', { name: 'This post is locked' });
  expect(screen.getByText('Public introduction')).toBeDefined();
  expect(screen.getByText('Inner Circle')).toBeDefined();
  expect(
    screen.getByRole('link', { name: 'Sign in to view' }).getAttribute('href'),
  ).toBe('/login');
  expect(screen.queryByText('Private body')).toBeNull();
  expect(screen.queryByText(/Private film/)).toBeNull();
  expect(screen.queryByRole('button', { name: 'Report post' })).toBeNull();
  expect(media).not.toHaveBeenCalled();
});

it('removes previously authorized content after media denial causes a fresh locked response', async () => {
  let allowed = true;
  const media = vi.fn(() => {
    allowed = false;
  });
  renderReader(
    true,
    () =>
      Response.json({ ...post, access: allowed ? 'FULL_ACCESS' : 'LOCKED' }),
    media,
  );
  await screen.findByRole('heading', { name: 'This post is locked' });
  expect(media).toHaveBeenCalledOnce();
  await waitFor(() =>
    expect(screen.queryByRole('region', { name: 'Attachments' })).toBeNull(),
  );
  expect(screen.queryByText('Private body')).toBeNull();
  expect(screen.queryByText(/Private film/)).toBeNull();
  expect(screen.queryByRole('button', { name: 'Report post' })).toBeNull();
});

it('clears private post bodies from both the page and query cache on sign-out', async () => {
  const pause = vi
    .spyOn(HTMLMediaElement.prototype, 'pause')
    .mockImplementation(() => {});
  vi.spyOn(HTMLMediaElement.prototype, 'load').mockImplementation(() => {});
  const { client, store } = renderReader(
    true,
    (authorized) =>
      Response.json({ ...post, access: authorized ? 'FULL_ACCESS' : 'LOCKED' }),
    vi.fn(),
    true,
  );
  await screen.findByText('Private body');
  expect(screen.getByRole('button', { name: 'Report post' })).toBeTruthy();
  const video = await screen.findByLabelText('Private film');
  expect(video.getAttribute('src')).toBe(
    `${endpoint}/media/attachment/content`,
  );
  act(() => store.clearLocalSession());
  await screen.findByRole('heading', { name: 'This post is locked' });
  expect(screen.queryByText('Private body')).toBeNull();
  expect(screen.queryByLabelText('Private film')).toBeNull();
  expect(video.hasAttribute('src')).toBe(false);
  expect(pause).toHaveBeenCalledOnce();
  const cached = client.getQueriesData({ queryKey: ['post', 'read'] });
  expect(JSON.stringify(cached)).not.toContain('Private body');
});
