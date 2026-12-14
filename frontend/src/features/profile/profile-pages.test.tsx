// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { StrictMode } from 'react';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { routes } from '@/app/router';
import type { Account } from '@/features/auth/auth-api';
import { AuthProvider } from '@/features/auth/auth-provider';
import { createAuthStore } from '@/features/auth/auth-store';

import type { OwnProfile } from './profile-model';

const userId = 'c0d117db-183c-4a05-8d85-a316e6eb3aa1';
const secondId = 'fb31a96f-af36-4651-9c65-e8551ae8eea3';
const avatarUrl = '/api/v1/users/media/ce3ef394-cd07-469b-866a-25443d5a7194';
const coverUrl = '/api/v1/users/media/b7f8e71e-7263-4385-9a5c-04d2c054a829';
const createdAt = '2026-01-15T10:00:00Z';
const account: Account = {
  id: userId,
  email: 'alex@example.test',
  username: 'alex_studio',
  displayName: 'Alex Morgan',
  roles: ['USER'],
  accountStatus: 'ACTIVE',
  emailVerified: true,
  createdAt,
};
const ownerProfile: OwnProfile = {
  id: userId,
  email: account.email,
  username: account.username,
  displayName: account.displayName,
  bio: 'A new biography.',
  location: 'Warsaw',
  visibility: 'PRIVATE',
  createdAt,
  updatedAt: createdAt,
  socialLinks: [],
};
const base = '/api/v1/users';
const me = `${base}/me`;
const profilePath = `${base}/by-username/${account.username}`;
const createUrl = vi.fn();
const revokeUrl = vi.fn();

function problem(status: number, code: string, detail = '') {
  return Response.json(
    { type: 'about:blank', code, detail },
    {
      status,
      headers: { 'Content-Type': 'application/problem+json' },
    },
  );
}

function signedIn(user: Account) {
  return Response.json({ accessToken: 'test-bearer', expiresIn: 900, user });
}

type MockRoute = (
  url: URL,
  init: RequestInit,
) => Response | undefined | Promise<Response | undefined>;

function boot(
  path: string,
  route: MockRoute,
  viewer: Account | null = account,
) {
  const requests = vi.fn(async (input: string, init: RequestInit) => {
    const url = new URL(input, 'http://127.0.0.1:3000');
    const result = await route(url, init);
    if (result) return result;
    if (url.pathname === '/api/v1/auth/csrf')
      return Response.json({ token: 'test-csrf' });
    if (url.pathname === '/api/v1/auth/refresh') {
      return viewer ? signedIn(viewer) : problem(401, 'invalid_session');
    }
    if (url.pathname === '/api/v1/auth/me' && viewer)
      return Response.json(viewer);
    if (url.pathname === me && viewer) return Response.json(ownerProfile);
    throw new Error(`Unexpected request for ${url.pathname}`);
  });
  vi.stubGlobal('fetch', requests);
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  const store = createAuthStore(() => client.clear());
  const router = createMemoryRouter(routes, { initialEntries: [path] });
  render(
    <StrictMode>
      <QueryClientProvider client={client}>
        <AuthProvider store={store}>
          <RouterProvider router={router} />
        </AuthProvider>
      </QueryClientProvider>
    </StrictMode>,
  );
  return {
    client,
    router,
    store,
    requests: (endpoint: string) =>
      requests.mock.calls.filter(([url]) => url.split('?')[0] === endpoint),
  };
}

function click(name: string) {
  fireEvent.click(screen.getByRole('button', { name }));
}

function fill(label: string, value: string) {
  fireEvent.change(screen.getByLabelText(label, { exact: true }), {
    target: { value },
  });
}

function chooseFile(label: string, file: File) {
  fireEvent.change(screen.getByLabelText(label), { target: { files: [file] } });
}

beforeEach(() => {
  let serial = 0;
  createUrl.mockReset().mockImplementation(() => `blob:test-${++serial}`);
  revokeUrl.mockReset();
  Object.assign(URL, {
    createObjectURL: createUrl,
    revokeObjectURL: revokeUrl,
  });
  Object.assign(HTMLDialogElement.prototype, {
    showModal(this: HTMLDialogElement) {
      this.open = true;
    },
    close(this: HTMLDialogElement) {
      this.open = false;
    },
  });
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe('profile presentation and access', () => {
  it('submits a report for a readable profile and keeps the receipt account-scoped', async () => {
    const viewer = { ...account, id: secondId, username: 'other_viewer' };
    const endpoint = '/api/v1/reports';
    const publicProfile = {
      username: account.username,
      displayName: account.displayName,
      socialLinks: [],
    };
    const receipt = {
      id: 'a0f26c7d-b6d6-4a43-92d2-b055d68f9a7c',
      targetType: 'USER',
      submittedAt: createdAt,
      status: 'IN_REVIEW',
      targetId: userId,
      reporterId: secondId,
      explanation: 'A private explanation',
    };
    const { client, router, requests, store } = boot(
      `/u/${account.username}`,
      (url, init) => {
        if (url.pathname === profilePath) return Response.json(publicProfile);
        if (url.pathname === endpoint) {
          return init.method === 'POST'
            ? Response.json(receipt, { status: 201 })
            : Response.json({ items: [receipt], page: 0, size: 20, total: 1 });
        }
        if (url.pathname === `${me}/notifications/unread-count`)
          return Response.json({ count: 0 });
      },
      viewer,
    );

    fireEvent.click(
      await screen.findByRole('button', { name: 'Report profile' }),
    );
    const dialog = await screen.findByRole('dialog', {
      name: 'Report profile',
    });
    const submit = within(dialog).getByRole<HTMLButtonElement>('button', {
      name: 'Submit report',
    });
    expect(submit.disabled).toBe(true);
    fireEvent.change(within(dialog).getByLabelText('Reason for reporting'), {
      target: { value: 'IMPERSONATION' },
    });
    fireEvent.change(within(dialog).getByLabelText('Explanation (optional)'), {
      target: { value: '  A private explanation  ' },
    });
    fireEvent.click(submit);
    const history = await screen.findByRole('link', {
      name: 'View my reports',
    });
    expect(history.getAttribute('href')).toBe('/reports');
    const [, sent] = requests(endpoint)[0] ?? [];
    expect(sent?.method).toBe('POST');
    expect(new Headers(sent?.headers).get('Authorization')).toBe(
      'Bearer test-bearer',
    );
    expect(new Headers(sent?.headers).get('X-XSRF-TOKEN')).toBe('test-csrf');
    expect(JSON.parse(String(sent?.body))).toEqual({
      targetType: 'USER',
      targetUsername: account.username,
      category: 'IMPERSONATION',
      explanation: 'A private explanation',
    });

    await act(() => router.navigate('/reports'));
    await screen.findByRole('heading', { name: 'Profile report' });
    expect(screen.getByText('In review')).toBeTruthy();
    expect(screen.queryByText('A private explanation')).toBeNull();
    expect(screen.queryByText(userId)).toBeNull();
    expect(
      client.getQueriesData({ queryKey: ['my-reports', secondId] }),
    ).toHaveLength(1);
    await act(() => store.clearLocalSession());
    await screen.findByRole('heading', { name: 'Sign in' });
    expect(
      client.getQueriesData({ queryKey: ['my-reports', secondId] }),
    ).toHaveLength(0);
  });

  it('does not offer reporting to a guest viewing a readable profile', async () => {
    const { requests } = boot(
      `/u/${account.username}`,
      (url) =>
        url.pathname === profilePath ? Response.json(ownerProfile) : undefined,
      null,
    );
    await screen.findByRole('heading', { name: account.displayName });
    expect(screen.queryByRole('button', { name: 'Report profile' })).toBeNull();
    expect(requests('/api/v1/reports')).toHaveLength(0);
  });

  it('renders the personal profile with owner visibility and real profile details', async () => {
    let reply!: (result: Response) => void;
    const data = new Promise<Response>((resolve) => {
      reply = resolve;
    });
    boot('/profile', (url) =>
      url.pathname === me
        ? data.then((response) => response.clone())
        : undefined,
    );

    await screen.findByText('Loading your profile…');
    reply(Response.json(ownerProfile));
    await screen.findByRole('heading', { name: account.displayName });
    expect(screen.getByText('A new biography.')).toBeTruthy();
    expect(screen.getByText('Warsaw')).toBeTruthy();
    expect(screen.getByRole('img', { name: 'Default cover' })).toBeTruthy();
    expect(screen.getByText('Private')).toBeTruthy();
    expect(
      screen.queryByRole('link', { name: 'Preview public profile' }),
    ).toBeNull();
    expect(
      screen.getByRole('link', { name: 'Edit profile' }).getAttribute('href'),
    ).toBe('/settings/profile');
  });

  it('allows anonymous public reads, renders plain text and filters unsafe links and fields', async () => {
    const { requests } = boot(
      `/u/${account.username}`,
      (url) => {
        if (url.pathname === profilePath)
          return Response.json({
            ...ownerProfile,
            bio: '<b>Text only</b>',
            socialLinks: [
              { platform: 'GITHUB', url: 'https://github.com/alex' },
              { platform: 'OTHER', url: 'javascript:alert(1)' },
            ],
          });
      },
      null,
    );
    await screen.findByRole('heading', { name: account.displayName });
    expect(screen.getByText('<b>Text only</b>').tagName).toBe('P');
    const link = screen.getByRole('link', { name: /GitHub/ });
    expect(link.getAttribute('href')).toBe('https://github.com/alex');
    expect(link.getAttribute('rel')).toBe('noopener noreferrer');
    expect(screen.queryByText(ownerProfile.email)).toBeNull();
    expect(screen.queryByRole('link', { name: /Other/ })).toBeNull();
    expect(screen.queryByRole('link', { name: 'Edit profile' })).toBeNull();
    expect(
      new Headers(requests(profilePath).at(-1)?.[1].headers).has(
        'Authorization',
      ),
    ).toBe(false);
  });

  it('conceals unavailable public profiles behind a single response and requires a session for settings', async () => {
    const { router, requests } = boot(
      `/u/${account.username}`,
      (url) => {
        if (url.pathname === profilePath)
          return problem(404, 'profile_not_found', 'Private');
      },
      null,
    );
    await screen.findByRole('heading', { name: 'Profile unavailable' });
    expect(screen.queryByText('Private')).toBeNull();
    await act(() => router.navigate('/settings/profile'));
    await screen.findByRole('heading', { name: 'Sign in' });
    expect(requests(me)).toHaveLength(0);
  });

  it('refetches scoped data after signing out and revokes authenticated image objects', async () => {
    const other = {
      ...account,
      id: secondId,
      username: 'other_member',
      displayName: 'Other Member',
    };
    const { client, store, router, requests } = boot(
      `/u/${account.username}`,
      (url, init) => {
        if (url.pathname === profilePath) {
          return new Headers(init.headers).has('Authorization') &&
            !client.getQueryData(['profile', 'own', secondId])
            ? Response.json({ ...ownerProfile, avatarUrl })
            : problem(404, 'profile_not_found');
        }
        if (url.pathname === avatarUrl)
          return new Response('jpeg', {
            headers: { 'Content-Type': 'image/jpeg' },
          });
        if (url.pathname === '/api/v1/auth/login') return signedIn(other);
        if (
          url.pathname === me &&
          store.snapshot().status === 'authenticated'
        ) {
          const current = store.snapshot();
          return Response.json(
            current.status === 'authenticated' && current.user.id === secondId
              ? {
                  ...ownerProfile,
                  id: secondId,
                  username: other.username,
                  displayName: other.displayName,
                }
              : ownerProfile,
          );
        }
      },
    );
    await screen.findByRole('img', { name: 'Profile avatar' });
    const lastImage = screen
      .getByRole('img', { name: 'Profile avatar' })
      .getAttribute('src');
    expect(
      new Headers(requests(avatarUrl).at(-1)?.[1].headers).get('Authorization'),
    ).toBe('Bearer test-bearer');
    expect(
      client.getQueriesData({ queryKey: ['profile', 'public', userId] }),
    ).toHaveLength(1);
    await act(() => store.clearLocalSession());
    await screen.findByRole('heading', { name: 'Profile unavailable' });
    expect(revokeUrl).toHaveBeenCalledWith(lastImage);
    expect(
      client.getQueriesData({ queryKey: ['profile', 'public', userId] }),
    ).toHaveLength(0);
    await act(() =>
      store.signIn({ email: other.email, password: 'a test passphrase' }),
    );
    await act(() => router.navigate('/profile'));
    await screen.findByRole('heading', { name: other.displayName });
    expect(client.getQueryData(['profile', 'own', userId])).toBeUndefined();
  });
});

describe('editing profile settings', () => {
  it('validates username and social links, saves only changed fields, and refreshes the shell identity', async () => {
    const changed = {
      ...account,
      username: 'sam_morgan',
      displayName: 'Sam Morgan',
    };
    let saved = false;
    const { requests, router } = boot('/settings/profile', (url) => {
      if (url.pathname === `${me}/profile`) {
        saved = true;
        return Response.json({
          ...ownerProfile,
          username: changed.username,
          displayName: changed.displayName,
          bio: null,
          socialLinks: [{ platform: 'GITHUB', url: 'https://github.com/sam' }],
        });
      }
      if (url.pathname === '/api/v1/auth/me' && saved)
        return Response.json(changed);
    });
    await screen.findByLabelText('Display name', { exact: true });
    expect(
      screen.getByRole<HTMLButtonElement>('button', { name: 'Save profile' })
        .disabled,
    ).toBe(true);
    fill('Username', 'admin');
    click('Save profile');
    expect((await screen.findByRole('alert')).textContent).toContain(
      'reserved',
    );
    fill('Username', 'SAM_MORGAN');
    fill('Display name', 'Sam Morgan');
    fill('Biography', '');
    click('Add social link');
    fireEvent.change(screen.getByLabelText('Platform 1'), {
      target: { value: 'GITHUB' },
    });
    fill('URL 1', 'http://github.com/sam');
    click('Save profile');
    expect((await screen.findByRole('alert')).textContent).toContain('HTTPS');
    expect(requests(`${me}/profile`)).toHaveLength(0);
    fill('URL 1', 'https://github.com/sam');
    click('Save profile');
    await screen.findByText('Profile saved.');
    const write = requests(`${me}/profile`).at(-1)?.[1];
    expect(write?.method).toBe('PATCH');
    expect(new Headers(write?.headers).get('X-XSRF-TOKEN')).toBe('test-csrf');
    expect(JSON.parse(String(write?.body))).toEqual({
      username: 'sam_morgan',
      displayName: 'Sam Morgan',
      bio: null,
      socialLinks: [{ platform: 'GITHUB', url: 'https://github.com/sam' }],
    });
    expect(
      within(screen.getByRole('button', { name: 'Account menu' })).getByText(
        'Sam Morgan',
      ),
    ).toBeTruthy();
    await act(() => router.navigate('/dashboard'));
    await screen.findByRole('heading', { name: 'Welcome, Sam Morgan' });
  });

  it('allows dismissing the unsaved changes prompt and discarding explicitly', async () => {
    const { router, requests } = boot('/settings/profile', () => undefined);
    await screen.findByLabelText('Display name', { exact: true });
    fill('Display name', 'Unsaved name');
    await act(() => router.navigate('/profile'));
    let dialog = await screen.findByRole('dialog');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    expect(screen.getByLabelText<HTMLInputElement>('Display name').value).toBe(
      'Unsaved name',
    );
    await act(() => router.navigate('/profile'));
    dialog = await screen.findByRole('dialog');
    fireEvent.click(
      within(dialog).getByRole('button', { name: 'Discard changes' }),
    );
    await screen.findByRole('heading', { name: account.displayName });
    expect(requests(`${me}/profile`)).toHaveLength(0);
  });

  it('uses the returned visibility after saving and sends no other private fields', async () => {
    let profile = ownerProfile;
    const { requests, router } = boot('/settings/privacy', (url) => {
      if (url.pathname === me) return Response.json(profile);
      if (url.pathname === `${me}/profile`) {
        profile = { ...ownerProfile, visibility: 'REGISTERED_USERS' };
        return Response.json(profile);
      }
    });
    const registered = await screen.findByRole('radio', {
      name: 'Registered users',
    });
    fireEvent.click(registered);
    click('Save privacy');
    await screen.findByText('Privacy settings saved.');
    expect(requests(`${me}/profile`).at(-1)?.[1].body).toBe(
      JSON.stringify({ visibility: 'REGISTERED_USERS' }),
    );
    await act(() => router.navigate('/profile'));
    const preview = await screen.findByRole('link', {
      name: 'Preview public profile',
    });
    expect(preview.getAttribute('href')).toBe(`/u/${account.username}`);
  });
});

describe('profile images', () => {
  it('uploads with CSRF and bearer headers and synchronizes the account avatar', async () => {
    let profile = ownerProfile;
    const { requests, router } = boot('/settings/profile', (url) => {
      if (url.pathname === me) return Response.json(profile);
      if (url.pathname === '/api/v1/auth/me') {
        return Response.json({ ...account, avatarUrl: profile.avatarUrl });
      }
      if (url.pathname === `${me}/avatar`) {
        profile = { ...profile, avatarUrl };
        return Response.json({ url: avatarUrl });
      }
      if (url.pathname === avatarUrl)
        return new Response('jpeg', {
          headers: { 'Content-Type': 'image/jpeg' },
        });
    });
    const avatar = await screen.findByRole('region', {
      name: 'Avatar settings',
    });
    chooseFile(
      'Avatar image',
      new File(['animated'], 'avatar.gif', { type: 'image/gif' }),
    );
    await within(avatar).findByText('Choose a non-empty JPEG or PNG image.');
    expect(requests(`${me}/avatar`)).toHaveLength(0);
    chooseFile(
      'Avatar image',
      new File(['png'], 'avatar.png', { type: 'image/png' }),
    );
    const preview = await screen.findByRole('img', { name: 'Avatar preview' });
    const objectUrl = preview.getAttribute('src');
    click('Upload avatar');
    await screen.findByText('Avatar updated.');
    await within(avatar).findByRole('img', { name: 'Profile avatar' });
    const request = requests(`${me}/avatar`).at(-1)?.[1];
    expect(request?.method).toBe('POST');
    expect(request?.body).toBeInstanceOf(FormData);
    const file = (request?.body as FormData).get('file');
    expect(file).toBeInstanceOf(File);
    expect((file as File).name).toBe('avatar.png');
    const headers = new Headers(request?.headers);
    expect(headers.get('Authorization')).toBe('Bearer test-bearer');
    expect(headers.get('X-XSRF-TOKEN')).toBe('test-csrf');
    expect(headers.has('Content-Type')).toBe(false);
    expect(revokeUrl).toHaveBeenCalledWith(objectUrl);
    const menu = screen.getByRole('button', { name: 'Account menu' });
    await waitFor(() =>
      expect(menu.querySelector('img')?.src).toMatch(/^blob:/),
    );
    await act(() => router.navigate('/dashboard'));
    const dashboard = await screen.findByRole('region', {
      name: 'Account information',
    });
    expect(dashboard.querySelector('img')?.src).toMatch(/^blob:/);
    expect(
      requests(avatarUrl).filter(([, options]) => !options.signal?.aborted),
    ).toHaveLength(1);
  });

  it('keeps the cover preview on server rejection, then uploads and removes the persisted image', async () => {
    let profile = ownerProfile;
    let blocked = true;
    const { requests } = boot('/settings/profile', (url, init) => {
      if (url.pathname === me) return Response.json(profile);
      if (url.pathname === `${me}/cover`) {
        if (init.method === 'DELETE') {
          profile = { ...profile, coverUrl: undefined };
          return new Response(null, { status: 204 });
        }
        if (blocked) return problem(413, 'file_too_large');
        profile = { ...profile, coverUrl };
        return Response.json({ url: coverUrl });
      }
      if (url.pathname === coverUrl)
        return new Response('jpeg', {
          headers: { 'Content-Type': 'image/jpeg' },
        });
    });
    const cover = await screen.findByRole('region', { name: 'Cover settings' });
    chooseFile(
      'Cover image',
      new File(['jpeg'], 'cover.jpg', { type: 'image/jpeg' }),
    );
    await within(cover).findByRole('img', { name: 'Cover preview' });
    click('Upload cover');
    await within(cover).findByText(
      'This file is larger than the upload limit.',
    );
    expect(
      within(cover).getByRole('img', { name: 'Cover preview' }),
    ).toBeTruthy();
    blocked = false;
    click('Upload cover');
    await within(cover).findByRole('img', { name: 'Profile cover' });
    click('Remove cover');
    const dialog = screen.getByRole('dialog');
    fireEvent.click(
      within(dialog).getByRole('button', { name: 'Remove cover' }),
    );
    await within(cover).findByRole('img', { name: 'Default cover' });
    expect(requests(`${me}/cover`).at(-1)?.[1].method).toBe('DELETE');
  });
});

describe('discovery and deactivation', () => {
  it('validates discovery terms and paginates results with the query intact', async () => {
    let pageAvailable!: (result: Response) => void;
    const firstPage = new Promise<Response>((resolve) => {
      pageAvailable = resolve;
    });
    const searchPath = `${base}/search`;
    const { requests } = boot(
      '/discover',
      (url) => {
        if (url.pathname === searchPath) {
          if (url.searchParams.get('page') === '0')
            return firstPage.then((response) => response.clone());
          return Response.json({ items: [], total: 40, size: 20, page: 1 });
        }
      },
      null,
    );
    await screen.findByRole('heading', { name: 'Discover people' });
    expect(
      screen.getByText('Enter a name or username to get started.'),
    ).toBeTruthy();
    fill('Search people', 'a');
    click('Search');
    expect(screen.getByRole('alert').textContent).toContain('2 to 100');
    expect(requests(searchPath)).toHaveLength(0);
    fill('Search people', 'alex');
    click('Search');
    await screen.findByText('Searching people…');
    pageAvailable(
      Response.json({
        items: [
          {
            username: ownerProfile.username,
            displayName: ownerProfile.displayName,
            bio: 'Preview biography',
          },
        ],
        total: 40,
        size: 20,
        page: 0,
      }),
    );
    expect(
      (await screen.findByRole('link', { name: /Alex Morgan/ })).getAttribute(
        'href',
      ),
    ).toBe(`/u/${ownerProfile.username}`);
    expect(screen.getByText('Preview biography')).toBeTruthy();
    click('Next');
    await screen.findByText('No profiles found.');
    expect(requests(searchPath).at(-1)?.[0]).toContain('q=alex&page=1');
  });

  it('does not expose server internals on a search failure and permits a retry', async () => {
    let available = false;
    boot(
      '/discover?q=alex',
      (url) => {
        if (url.pathname === `${base}/search`) {
          return available
            ? Response.json({ items: [], total: 0, size: 20, page: 0 })
            : problem(503, 'unavailable', 'Private server log');
        }
      },
      null,
    );
    expect((await screen.findByRole('alert')).textContent).not.toContain(
      'Private server log',
    );
    available = true;
    click('Try again');
    await screen.findByText('No profiles found.');
  });

  it('requires explicit current-password confirmation and clears the account session and cache on success', async () => {
    const password = '🔐'.repeat(96);
    const { client, router, requests } = boot('/profile', (url, init) => {
      if (url.pathname === `${me}/deactivate`) {
        const data = JSON.parse(String(init.body));
        if (data.currentPassword === password)
          return new Response(null, { status: 204 });
        return problem(401, 'invalid_current_password');
      }
    });
    await screen.findByRole('heading', { name: account.displayName });
    expect(client.getQueryData(['profile', 'own', userId])).toBeDefined();
    await act(() => router.navigate('/settings/account'));
    click('Deactivate account');
    let dialog = screen.getByRole('dialog');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    expect(requests(`${me}/deactivate`)).toHaveLength(0);
    click('Deactivate account');
    dialog = screen.getByRole('dialog');
    expect(
      within(dialog).getByLabelText<HTMLInputElement>('Current password')
        .maxLength,
    ).toBe(256);
    fill('Current password', 'an incorrect test password');
    fireEvent.click(
      within(dialog).getByRole('button', { name: 'Deactivate account' }),
    );
    await within(dialog).findByText('Your current password did not match.');
    expect(requests('/api/v1/auth/refresh')).toHaveLength(1);
    fill('Current password', password);
    fireEvent.click(
      within(dialog).getByRole('button', { name: 'Deactivate account' }),
    );
    await screen.findByRole('heading', { name: 'Sign in' });
    await screen.findByText('Your account has been deactivated.');
    expect(client.getQueryData(['profile', 'own', userId])).toBeUndefined();
    await waitFor(() =>
      expect(requests(`${me}/deactivate`).at(-1)?.[1].body).toBe(
        JSON.stringify({
          currentPassword: password,
          confirmed: true,
        }),
      ),
    );
  });
});
