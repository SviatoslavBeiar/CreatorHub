// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import {
  cleanup,
  fireEvent,
  render,
  screen,
  within,
} from '@testing-library/react';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { routes } from '@/app/router';
import type { Account } from '@/features/auth/auth-api';
import { AuthProvider } from '@/features/auth/auth-provider';
import { createAuthStore } from '@/features/auth/auth-store';
import { readImageUrl } from '@/shared/api/profile-media';

import { emptyCreatorDraft, validateIdentity } from './creator-validation';

const root = '/api/v1/creators';
const viewer: Account = {
  id: '00cd3a74-2f65-45db-b290-c8418cd9d25a',
  email: 'viewer@example.test',
  username: 'test_viewer',
  displayName: 'Test Viewer',
  roles: ['USER'],
  accountStatus: 'ACTIVE',
  emailVerified: true,
  createdAt: '2026-01-15T10:00:00Z',
};
const page = {
  id: '7d07cd33-7beb-443c-aa04-590781850fa8',
  slug: 'creator-fixture',
  displayName: 'Creator Fixture',
  tagline: 'Working on something new.',
  about: 'A creator page for audience tests.',
  categories: [],
  socialLinks: [],
  publishedAt: '2026-02-01T10:00:00Z',
};

function problem(status: number, code: string) {
  return Response.json(
    { code, detail: 'Unavailable.' },
    {
      status,
      headers: { 'Content-Type': 'application/problem+json' },
    },
  );
}

function boot(
  path: string,
  account: Account | null,
  route: (url: URL, init?: RequestInit) => Response,
) {
  const fetcher = vi.fn(async (input: string, init?: RequestInit) => {
    const url = new URL(input, 'http://127.0.0.1:3000');
    if (url.pathname === '/api/v1/auth/csrf')
      return Response.json({ token: 'test-csrf' });
    if (url.pathname === '/api/v1/auth/refresh') {
      return account
        ? Response.json({
            accessToken: 'test-bearer',
            expiresIn: 900,
            user: account,
          })
        : problem(401, 'invalid_session');
    }
    if (url.pathname === '/api/v1/auth/me' && account)
      return Response.json(account);
    return route(url, init);
  });
  vi.stubGlobal('fetch', fetcher);
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  const store = createAuthStore(() => client.clear());
  const router = createMemoryRouter(routes, { initialEntries: [path] });
  render(
    <QueryClientProvider client={client}>
      <AuthProvider store={store}>
        <RouterProvider router={router} />
      </AuthProvider>
    </QueryClientProvider>,
  );
  return fetcher;
}

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe('creator routes', () => {
  it('conceals an unavailable page to guests', async () => {
    boot('/c/creator-fixture', null, () => problem(404, 'creator_not_found'));
    await screen.findByRole('heading', { name: 'Creator page unavailable' });
    expect(screen.queryByRole('button', { name: 'Follow' })).toBeNull();
  });

  it('keeps ordinary accounts out of the protected creator workspace', async () => {
    const fetcher = boot('/studio/preview', viewer, () => {
      throw new Error('An ordinary viewer attempted a creator owner request.');
    });
    await screen.findByText('Set up your creator page to open the studio.');
    expect(
      fetcher.mock.calls.some(([url]) => url.includes('/creators/me')),
    ).toBe(false);
  });

  it('opens the Studio preview directly with the restored creator session', async () => {
    const fetcher = boot(
      '/studio/preview',
      { ...viewer, roles: ['USER', 'CREATOR'] },
      (url) => {
        if (url.pathname === `${root}/me`)
          return Response.json({
            ...page,
            followerCount: 0,
            publicationStatus: 'DRAFT',
            missingFields: [],
            createdAt: viewer.createdAt,
            updatedAt: viewer.createdAt,
          });
        if (url.pathname === '/api/v1/users/me/notifications/unread-count')
          return Response.json({ count: 0 });
        return problem(404, 'not_found');
      },
    );

    await screen.findByRole('heading', { name: 'Creator page preview' });
    expect(
      screen.getByRole('heading', { name: page.displayName }),
    ).toBeTruthy();
    expect(
      screen
        .getByRole('link', { name: 'Preview' })
        .getAttribute('aria-current'),
    ).toBe('page');
    const ownerRequests = fetcher.mock.calls.filter(([url]) =>
      url.endsWith(`${root}/me`),
    );
    expect(ownerRequests).toHaveLength(1);
    expect(
      new Headers(ownerRequests[0]?.[1]?.headers).get('Authorization'),
    ).toBe('Bearer test-bearer');
  });

  it('requires sign-in to follow a public creator', async () => {
    boot('/c/creator-fixture', null, () =>
      Response.json({ ...page, following: false, followerCount: 0 }),
    );
    await screen.findByRole('heading', { name: 'Creator Fixture' });
    expect(
      screen
        .getByRole('link', { name: 'Sign in to follow' })
        .getAttribute('href'),
    ).toBe('/login');
  });

  it('links the storefront navigation to visible sections', async () => {
    boot('/c/creator-fixture', null, (url) => {
      if (url.pathname.endsWith('/tiers')) return Response.json({ tiers: [] });
      if (url.pathname.endsWith('/posts')) {
        return Response.json({ items: [], page: 0, size: 12, total: 0 });
      }
      return Response.json({ ...page, following: false, followerCount: 0 });
    });
    const navigation = await screen.findByRole('navigation', {
      name: 'Creator page sections',
    });
    for (const [label, target] of [
      ['About', 'creator-about-section'],
      ['Membership tiers', 'creator-memberships'],
      ['Recent posts', 'creator-recent-posts'],
    ] as const) {
      expect(
        within(navigation)
          .getByRole('link', { name: label })
          .getAttribute('href'),
      ).toBe(`#${target}`);
      expect(document.getElementById(target)).not.toBeNull();
    }
  });

  it('offers to clear an empty discovery search', async () => {
    boot('/discover/creators?q=unknown', null, (url) => {
      if (url.pathname.endsWith('/categories')) return Response.json([]);
      const items = url.searchParams.has('q')
        ? []
        : [{ ...page, followerCount: 0 }];
      return Response.json({ items, page: 0, size: 12, total: items.length });
    });
    await screen.findByRole('heading', {
      name: 'No creators match these filters.',
    });
    fireEvent.click(screen.getByRole('link', { name: 'Clear filters' }));
    await screen.findByRole('heading', { name: 'Creator Fixture' });
    expect(
      screen.getByRole<HTMLInputElement>('searchbox', {
        name: 'Search creators',
      }).value,
    ).toBe('');
  });

  it('toggles following using a bearer token and CSRF header', async () => {
    let following = false;
    const fetcher = boot('/c/creator-fixture', viewer, (url, init) => {
      if (url.pathname === `${root}/creator-fixture/follow`) {
        following = init?.method === 'PUT';
        return new Response(null, { status: 204 });
      }
      return Response.json({
        ...page,
        following,
        followerCount: following ? 1 : 0,
      });
    });
    fireEvent.click(await screen.findByRole('button', { name: 'Follow' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Unfollow' }));
    await screen.findByRole('button', { name: 'Follow' });
    const writes = fetcher.mock.calls.filter(([url]) =>
      url.endsWith('/creator-fixture/follow'),
    );
    expect(writes.map(([, settings]) => settings?.method)).toEqual([
      'PUT',
      'DELETE',
    ]);
    for (const [, settings] of writes) {
      const headers = new Headers(settings?.headers);
      expect(headers.get('Authorization')).toBe('Bearer test-bearer');
      expect(headers.get('X-XSRF-TOKEN')).toBe('test-csrf');
    }
  });
});

describe('creator inputs', () => {
  it('validates creator identity and keeps media URLs on the app origin', () => {
    const draft = {
      ...emptyCreatorDraft(),
      displayName: 'Creator Fixture',
      tagline: 'Projects',
    };
    expect(validateIdentity({ ...draft, slug: 'studio' }, true)).toBeTruthy();
    expect(
      validateIdentity({ ...draft, slug: 'creator-fixture' }, true),
    ).toBeFalsy();
    expect(
      readImageUrl('https://outside.example/image.jpg', 'creators'),
    ).toBeUndefined();
    expect(
      readImageUrl(
        '/api/v1/creators/media/7d07cd33-7beb-443c-aa04-590781850fa8',
        'creators',
      ),
    ).toBe('/api/v1/creators/media/7d07cd33-7beb-443c-aa04-590781850fa8');
  });
});
