// @vitest-environment jsdom
import {
  QueryClient,
  QueryClientProvider,
  focusManager,
} from '@tanstack/react-query';
import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, expect, it, vi } from 'vitest';

import type { Account } from '@/features/auth/auth-api';
import { useAuth } from '@/features/auth/auth-context';
import { AuthProvider } from '@/features/auth/auth-provider';
import { createAuthStore } from '@/features/auth/auth-store';
import {
  NotificationCenterPage,
  NotificationSettingsPage,
} from '@/pages/notification-pages';
import { ApiError } from '@/shared/api/problem-details';
import { safeNotificationTarget } from './notification-api';
import { NotificationBell } from './notification-bell';
import { retryUntil } from './notification-queries';

const inbox = '/api/v1/users/me/notifications';
const preferences = '/api/v1/users/me/notification-preferences';
const firstId = '87416aba-420c-47fc-9e7a-810416697279';
const secondId = '2badacbd-420c-47fc-9e7a-810416697279';
const happened = '2026-03-01T10:00:00Z';
const viewer: Account = {
  id: '00cd3a74-2f65-45db-b290-c8418cd9d25a',
  email: 'member@example.test',
  username: 'test_member',
  displayName: 'Test Member',
  roles: ['USER'],
  accountStatus: 'ACTIVE',
  emailVerified: true,
  createdAt: happened,
};
const another = {
  ...viewer,
  id: 'aa5bd5ab-420c-47fc-9e7a-810416697279',
  username: 'different_member',
};
const comment = {
  id: firstId,
  kind: 'COMMENT_CREATED',
  category: 'COMMUNITY',
  message: 'A reader commented on your post.',
  targetPath: '/c/studio/posts/journal#post-discussion',
  createdAt: happened,
  readAt: null as string | null,
};
const payment = {
  id: secondId,
  kind: 'PAYMENT_FAILED',
  category: 'BILLING',
  message: 'A membership payment needs your attention.',
  targetPath: null,
  createdAt: happened,
  readAt: happened,
};

function pageOf(items: unknown[] = []) {
  return Response.json({ items, page: 0, size: 20, total: items.length });
}

function SessionSurface({ show }: { show: 'bell' | 'center' | 'settings' }) {
  const { state } = useAuth();
  if (state.status !== 'authenticated') return <p>Signed out</p>;
  return (
    <div key={state.user.id}>
      <NotificationBell />
      {show === 'center' && <NotificationCenterPage />}
      {show === 'settings' && <NotificationSettingsPage />}
    </div>
  );
}

function mount(
  show: 'bell' | 'center' | 'settings',
  handle: (url: URL, init?: RequestInit) => Response | Promise<Response>,
) {
  const fetcher = vi.fn(async (input: string, init?: RequestInit) => {
    const url = new URL(input, 'http://127.0.0.1:3000');
    if (url.pathname === '/api/v1/auth/csrf')
      return Response.json({ token: 'test-csrf' });
    if (url.pathname === '/api/v1/auth/refresh') {
      return Response.json({
        accessToken: 'test-a',
        expiresIn: 900,
        user: viewer,
      });
    }
    if (url.pathname === '/api/v1/auth/login') {
      return Response.json({
        accessToken: 'test-b',
        expiresIn: 900,
        user: another,
      });
    }
    if (url.pathname === '/api/v1/auth/logout')
      return new Response(null, { status: 204 });
    return handle(url, init);
  });
  vi.stubGlobal('fetch', fetcher);
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  const store = createAuthStore(() => client.clear());
  render(
    <QueryClientProvider client={client}>
      <AuthProvider store={store}>
        <MemoryRouter>
          <SessionSurface show={show} />
        </MemoryRouter>
      </AuthProvider>
    </QueryClientProvider>,
  );
  return { client, fetcher, store };
}

afterEach(() => {
  cleanup();
  focusManager.setFocused(undefined);
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

it('links report decisions to private history and keeps platform restriction notices linkless', async () => {
  const resolved = 'Staff finished reviewing your report.';
  const restricted =
    'Staff restricted the visibility of one of your resources.';
  mount('center', (url) =>
    url.pathname.endsWith('/unread-count')
      ? Response.json({ count: 2 })
      : pageOf([
          {
            ...comment,
            kind: 'REPORT_RESOLVED',
            category: 'ACCOUNT',
            message: resolved,
            targetPath: '/reports',
          },
          {
            ...payment,
            kind: 'PLATFORM_CONTENT_HIDDEN',
            category: 'CONTENT',
            message: restricted,
            targetPath: '/c/studio/posts/journal',
          },
        ]),
  );
  const report = (await screen.findByText(resolved)).closest('li');
  const moderation = (await screen.findByText(restricted)).closest('li');
  if (!report || !moderation)
    throw new Error('Moderation notifications were not in the timeline.');
  expect(
    within(report).getByRole('link', { name: 'Open' }).getAttribute('href'),
  ).toBe('/reports');
  expect(within(moderation).queryByRole('link')).toBeNull();
  expect(within(moderation).queryByText('Resource unavailable')).toBeNull();
});

it('caps the unread badge and lets a keyboard user inspect and close recent notifications', async () => {
  let release!: (response: Response) => void;
  const pending = new Promise<Response>((resolve) => {
    release = resolve;
  });
  const { fetcher } = mount('bell', (url) =>
    url.pathname.endsWith('/unread-count')
      ? Response.json({ count: 125 })
      : pending,
  );
  const bell = await screen.findByRole('button', {
    name: 'Notifications',
    description: '125 unread',
  });
  expect(bell.textContent).toContain('99+');
  expect(fetcher.mock.calls.some(([url]) => url.includes('?page='))).toBe(
    false,
  );
  fireEvent.click(bell);
  const region = screen.getByRole('region', { name: 'Recent notifications' });
  expect(within(region).getByRole('status').textContent).toBe(
    'Loading recent notifications…',
  );
  release(pageOf([comment]));
  expect(await within(region).findByText(comment.message)).not.toBeNull();
  expect(
    within(region)
      .getByRole('link', { name: 'View all notifications' })
      .getAttribute('href'),
  ).toBe('/notifications');
  fireEvent.keyDown(region, { key: 'Escape' });
  expect(
    screen.queryByRole('region', { name: 'Recent notifications' }),
  ).toBeNull();
  expect(document.activeElement).toBe(bell);
});

it('combines unread and category filters and reconciles individual read and unread mutations', async () => {
  let draft = { ...comment };
  const inputs = vi.fn();
  const actions = vi.fn();
  mount('center', (url, init) => {
    if (url.pathname.endsWith('/unread-count'))
      return Response.json({ count: draft.readAt ? 0 : 1 });
    if (init?.method === 'PATCH') {
      actions(url.pathname, new Headers(init.headers).get('X-XSRF-TOKEN'));
      draft = {
        ...draft,
        readAt: url.pathname.endsWith('/read') ? happened : null,
      };
      return new Response(null, { status: 204 });
    }
    inputs(url.searchParams.toString());
    return pageOf(
      [draft, payment].filter(
        (item) =>
          (!url.searchParams.has('category') ||
            item.category === url.searchParams.get('category')) &&
          (url.searchParams.get('unread') !== 'true' || item.readAt === null),
      ),
    );
  });
  await screen.findByText(comment.message);
  fireEvent.change(screen.getByLabelText('Category'), {
    target: { value: 'COMMUNITY' },
  });
  fireEvent.click(screen.getByRole('checkbox', { name: 'Unread only' }));
  await waitFor(() =>
    expect(inputs).toHaveBeenCalledWith(
      'page=0&size=20&unread=true&category=COMMUNITY',
    ),
  );
  fireEvent.click(await screen.findByRole('button', { name: 'Mark as read' }));
  await screen.findByText('No unread notifications.');
  expect(actions).toHaveBeenCalledWith(`${inbox}/${firstId}/read`, 'test-csrf');
  fireEvent.click(screen.getByRole('checkbox', { name: 'Unread only' }));
  fireEvent.click(
    await screen.findByRole('button', { name: 'Mark as unread' }),
  );
  await screen.findByRole('button', {
    name: 'Notifications',
    description: '1 unread',
  });
  expect(actions).toHaveBeenCalledWith(
    `${inbox}/${firstId}/unread`,
    'test-csrf',
  );
  expect(screen.queryByText(payment.message)).toBeNull();
});

it('preserves unread state on mark-all failure and supports a successful retry', async () => {
  let attempts = 0;
  mount('center', (url) => {
    if (url.pathname.endsWith('/read-all')) {
      attempts++;
      return new Response(null, { status: attempts === 1 ? 500 : 204 });
    }
    if (url.pathname.endsWith('/unread-count'))
      return Response.json({ count: attempts >= 2 ? 0 : 1 });
    return pageOf([{ ...comment, readAt: attempts >= 2 ? happened : null }]);
  });
  await screen.findByText(comment.message);
  const markAll = screen.getByRole('button', { name: 'Mark all as read' });
  fireEvent.click(markAll);
  await screen.findByRole('alert');
  expect(screen.getByText('Unread')).not.toBeNull();
  fireEvent.click(markAll);
  await screen.findByRole('button', {
    name: 'Notifications',
    description: '0 unread',
  });
  expect(screen.queryByText('Unread')).toBeNull();
  expect(attempts).toBe(2);
});

it('keeps state intact and disables another mutation during a Retry-After window', async () => {
  const writes = vi.fn();
  mount('center', (url, init) => {
    if (url.pathname.endsWith('/unread-count'))
      return Response.json({ count: 1 });
    if (init?.method === 'PATCH') {
      writes();
      return Response.json(
        { code: 'rate_limited' },
        {
          status: 429,
          headers: {
            'Retry-After': '12',
            'Content-Type': 'application/problem+json',
          },
        },
      );
    }
    return pageOf([comment]);
  });
  const action = await screen.findByRole<HTMLButtonElement>('button', {
    name: 'Mark as read',
  });
  fireEvent.click(action);
  await screen.findByRole('alert');
  expect(action.disabled).toBe(true);
  fireEvent.click(action);
  expect(writes).toHaveBeenCalledOnce();
  expect(screen.getByText('Unread')).not.toBeNull();
});

it('sends only changed supported preference controls and confirms the saved values', async () => {
  const list = [
    { kind: 'COMMENT_CREATED', channel: 'IN_APP', enabled: true },
    { kind: 'PAYMENT_FAILED', channel: 'EMAIL', enabled: false },
  ];
  const sent = vi.fn();
  mount('settings', (url, init) => {
    if (url.pathname === preferences && init?.method === 'PATCH') {
      sent(JSON.parse(String(init.body)));
      return Response.json([list[0], { ...list[1], enabled: true }]);
    }
    return url.pathname === preferences
      ? Response.json(list)
      : Response.json({ count: 0 });
  });
  const failEmail = await screen.findByRole<HTMLInputElement>('checkbox', {
    name: 'Failed payments Email',
  });
  expect(failEmail.checked).toBe(false);
  expect(
    screen.queryByRole('checkbox', { name: 'New comments Email' }),
  ).toBeNull();
  fireEvent.click(failEmail);
  fireEvent.click(screen.getByRole('button', { name: 'Save preferences' }));
  await screen.findByText('Notification preferences saved.');
  expect(sent).toHaveBeenCalledWith({
    preferences: [{ kind: 'PAYMENT_FAILED', channel: 'EMAIL', enabled: true }],
  });
  expect(failEmail.checked).toBe(true);
});

it('renders an unavailable target without a link and does not render injected content fields', async () => {
  mount('center', (url) =>
    url.pathname.endsWith('/unread-count')
      ? Response.json({ count: 1 })
      : pageOf([
          {
            ...comment,
            targetPath: '//invalid.test/secret',
            privateBody: 'Private post body',
            message: '<img src=x onerror=alert(1)>',
          },
        ]),
  );
  expect(
    await screen.findByText('<img src=x onerror=alert(1)>'),
  ).not.toBeNull();
  expect(screen.getByText('Resource unavailable')).not.toBeNull();
  expect(screen.queryByText('Private post body')).toBeNull();
  expect(screen.queryByRole('link', { name: 'Open' })).toBeNull();
  expect(document.querySelector('img')).toBeNull();
  for (const candidate of [
    'https://invalid.test/',
    '//invalid.test',
    '/c/a/%2f..',
    '/settings/account?redirect=//invalid.test',
    '/c/example/posts/../settings/account',
    '/c/example/posts/aa\r\n',
  ]) {
    expect(safeNotificationTarget(candidate)).toBeNull();
  }
});

it('clears private results on logout and keeps a late previous-account response out of the new inbox', async () => {
  let release!: (response: Response) => void;
  const pending = new Promise<Response>((resolve) => {
    release = resolve;
  });
  const priorRead = vi.fn();
  const { client, store } = mount('bell', (url, init) => {
    const isFirst =
      new Headers(init?.headers).get('Authorization') === 'Bearer test-a';
    if (url.pathname.endsWith('/unread-count'))
      return Response.json({ count: isFirst ? 21 : 0 });
    if (isFirst) {
      priorRead();
      return pending;
    }
    return pageOf();
  });
  fireEvent.click(
    await screen.findByRole('button', {
      name: 'Notifications',
      description: '21 unread',
    }),
  );
  await waitFor(() => expect(priorRead).toHaveBeenCalledOnce());
  await act(() => store.signOut());
  expect(screen.queryByRole('button', { name: 'Notifications' })).toBeNull();
  expect(
    client.getQueriesData({ queryKey: ['notifications', viewer.id] }),
  ).toHaveLength(0);
  await act(() => store.signIn({ email: another.email, password: 'test' }));
  fireEvent.click(
    await screen.findByRole('button', {
      name: 'Notifications',
      description: '0 unread',
    }),
  );
  expect(
    await screen.findByText('You have no notifications yet.'),
  ).not.toBeNull();
  await act(async () => {
    release(pageOf([comment]));
  });
  expect(screen.queryByText(comment.message)).toBeNull();
  expect(
    client.getQueriesData({ queryKey: ['notifications', viewer.id] }),
  ).toHaveLength(0);
});

it('polls only when visible and respects Retry-After on both interval and focus', async () => {
  vi.useFakeTimers();
  focusManager.setFocused(true);
  const calls = vi.fn();
  const { store } = mount('bell', () => {
    calls();
    return calls.mock.calls.length === 1
      ? new Response(null, { status: 429, headers: { 'Retry-After': '45' } })
      : Response.json({ count: 0 });
  });
  await act(() => vi.advanceTimersByTimeAsync(1));
  expect(calls).toHaveBeenCalledTimes(1);
  focusManager.setFocused(false);
  focusManager.setFocused(true);
  await act(() => vi.advanceTimersByTimeAsync(30_000));
  expect(calls).toHaveBeenCalledTimes(1);
  await act(() => vi.advanceTimersByTimeAsync(16_000));
  expect(calls).toHaveBeenCalledTimes(2);
  focusManager.setFocused(false);
  await act(() => vi.advanceTimersByTimeAsync(30_000));
  expect(calls).toHaveBeenCalledTimes(2);
  await act(() => store.signOut());
  focusManager.setFocused(true);
  await act(() => vi.advanceTimersByTimeAsync(30_000));
  expect(calls).toHaveBeenCalledTimes(2);
  expect(
    retryUntil(
      new ApiError(503, undefined, 'Thu, 01 Jan 1970 00:01:00 GMT'),
      5,
    ),
  ).toBe(60_000);
});
