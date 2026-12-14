// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
  within,
} from '@testing-library/react';
import { StrictMode } from 'react';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { routes } from '@/app/router';
import type { Account } from '@/features/auth/auth-api';
import { AuthProvider } from '@/features/auth/auth-provider';
import { createAuthStore } from '@/features/auth/auth-store';
import { formatMoney } from '@/features/membership/money';

import type { UserDetail } from './admin-api';
import { toLocalDateTime } from './filter-params';

const actorId = 'c0d117db-183c-4a05-8d85-a316e6eb3aa1';
const targetId = '671b2d8d-afbe-4c8f-afc5-ec9bb556a5aa';
const secondId = 'fb31a96f-af36-4651-9c65-e8551ae8eea3';
const createdAt = '2026-01-15T10:00:00Z';
const staff: Account = {
  id: actorId,
  email: 'alex@example.test',
  username: 'alex_staff',
  displayName: 'Alex Morgan',
  roles: ['USER', 'ADMIN'],
  accountStatus: 'ACTIVE',
  emailVerified: true,
  createdAt,
};
const account: UserDetail = {
  id: targetId,
  username: 'riley_creator',
  displayName: 'Riley Chen',
  roles: ['USER', 'CREATOR'],
  status: 'ACTIVE',
  emailVerified: true,
  createdAt,
  restrictions: [],
};
const detailPath = `/api/v1/admin/users/${targetId}`;

function problem(status: number, code: string, detail = '') {
  return Response.json(
    { type: 'about:blank', code, detail },
    {
      status,
      headers: { 'Content-Type': 'application/problem+json' },
    },
  );
}

type MockRoute = (
  url: URL,
  init: RequestInit,
) => Response | undefined | Promise<Response | undefined>;

function boot(path: string, route: MockRoute, viewer: Account = staff) {
  const fetchCalls = vi.fn(async (input: string, init: RequestInit) => {
    const url = new URL(input, 'http://127.0.0.1:3000');
    const result = await route(url, init);
    if (result) return result;
    if (url.pathname === '/api/v1/auth/csrf')
      return Response.json({ token: 'test-csrf-token' });
    if (url.pathname === '/api/v1/auth/refresh') {
      return Response.json({
        accessToken: 'test-bearer-token',
        expiresIn: 900,
        user: viewer,
      });
    }
    if (url.pathname === '/api/v1/auth/me') return Response.json(viewer);
    throw new Error(`Unexpected request for ${url.pathname}`);
  });
  vi.stubGlobal('fetch', fetchCalls);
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
    store,
    router,
    requests: (path: string) =>
      fetchCalls.mock.calls.filter(([url]) => url.split('?')[0] === path),
  };
}

function pageData(items: unknown[], page = 0, total = items.length, size = 20) {
  return Response.json({ items, page, total, size });
}

beforeEach(() => {
  Object.assign(HTMLDialogElement.prototype, {
    showModal(this: HTMLDialogElement) {
      this.setAttribute('open', '');
    },
    close(this: HTMLDialogElement) {
      this.removeAttribute('open');
    },
  });
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

describe('authorization routes', () => {
  it('keeps financial data out of a moderator session', async () => {
    const { requests } = boot('/admin/finance', () => undefined, {
      ...staff,
      roles: ['USER', 'MODERATOR'],
    });
    await vi.dynamicImportSettled();
    await screen.findByRole('heading', { name: 'Access denied' });
    expect(requests('/api/v1/admin/financial-overview')).toHaveLength(0);
    expect(
      screen.queryByRole('link', { name: 'Financial overview' }),
    ).toBeNull();
  });

  it('keeps administration hidden for a creator who attempts to open a staff route', async () => {
    const { requests } = boot('/admin', () => undefined, {
      ...staff,
      roles: ['USER', 'CREATOR'],
    });

    await screen.findByRole('heading', { name: 'Access denied' });
    expect(
      screen
        .getByRole('link', { name: 'Back to dashboard' })
        .getAttribute('href'),
    ).toBe('/dashboard');
    expect(screen.queryByRole('link', { name: 'Administration' })).toBeNull();
    expect(
      screen.queryByRole('link', { name: 'Account moderation' }),
    ).toBeNull();
    expect(requests('/api/v1/admin/overview')).toHaveLength(0);
  });

  it('uses the moderator workspace for a moderator with multiple directly assigned roles', async () => {
    const { router } = boot(
      '/moderation',
      (url) =>
        url.pathname === '/api/v1/moderation/users'
          ? pageData([{ ...account, roles: ['USER'] }])
          : undefined,
      { ...staff, roles: ['USER', 'MODERATOR', 'CREATOR'] },
    );

    await screen.findByRole('heading', { name: 'Account moderation' });
    await screen.findByRole('link', { name: account.displayName });
    expect(
      screen.getByRole('link', { name: 'Account moderation' }),
    ).toBeTruthy();
    expect(screen.queryByRole('link', { name: 'User management' })).toBeNull();
    expect(screen.queryByLabelText('Role', { exact: true })).toBeNull();
    await act(() => router.navigate('/admin/audit-logs'));
    await screen.findByRole('heading', { name: 'Access denied' });
  });

  it('waits for live workspace authorization before loading privileged data', async () => {
    let respond!: (result: Response) => void;
    const check = new Promise<Response>((resolve) => {
      respond = resolve;
    });
    const { requests } = boot('/admin', (url) => {
      if (url.pathname === '/api/v1/auth/me') return check;
      if (url.pathname === '/api/v1/admin/overview') {
        return Response.json({
          total: 4,
          active: 2,
          pendingVerification: 1,
          restricted: 1,
          recentActivity: [],
        });
      }
    });

    await screen.findByText('Checking workspace access…');
    expect(requests('/api/v1/admin/overview')).toHaveLength(0);
    expect(screen.queryByText('Total accounts')).toBeNull();
    respond(Response.json(staff));
    await screen.findByText('Total accounts');
    expect(screen.getByRole('link', { name: 'Administration' })).toBeTruthy();
    expect(
      screen.getByRole('link', { name: 'Account moderation' }),
    ).toBeTruthy();
  });

  it('removes workspace data and navigation when live assigned roles change', async () => {
    let current = staff;
    const { client, store } = boot('/admin/users', (url) => {
      if (url.pathname === '/api/v1/auth/me') return Response.json(current);
      if (url.pathname === '/api/v1/admin/users') return pageData([account]);
    });
    await screen.findByRole('link', { name: account.displayName });
    expect(
      client.getQueriesData({ queryKey: ['workspace-data'] }),
    ).toHaveLength(1);

    current = { ...staff, roles: ['USER'] };
    await act(async () => {
      await store.reconcile();
    });

    await screen.findByRole('heading', { name: 'Access denied' });
    expect(
      screen.queryByRole('link', { name: account.displayName }),
    ).toBeNull();
    expect(screen.queryByRole('link', { name: 'Administration' })).toBeNull();
    expect(
      client.getQueriesData({ queryKey: ['workspace-data'] }),
    ).toHaveLength(0);
  });

  it('purges privileged data on a forbidden reload without refreshing the session', async () => {
    let deny = false;
    const { client, requests } = boot('/admin/users', (url) => {
      if (url.pathname === '/api/v1/admin/users') {
        return deny ? problem(403, 'access_denied') : pageData([account]);
      }
    });
    await screen.findByRole('link', { name: account.displayName });
    deny = true;
    await act(() => client.invalidateQueries({ queryKey: ['workspace-data'] }));

    await screen.findByRole('heading', { name: 'Access denied' });
    expect(
      screen.queryByRole('link', { name: account.displayName }),
    ).toBeNull();
    expect(
      client.getQueriesData({ queryKey: ['workspace-data'] }),
    ).toHaveLength(0);
    expect(requests('/api/v1/auth/refresh')).toHaveLength(1);
  });

  it('redirects after administrative session revocation and clears cached accounts', async () => {
    let revoked = false;
    const { client, requests } = boot('/admin/users', (url) => {
      if (url.pathname === '/api/v1/admin/users') {
        return revoked ? problem(401, 'invalid_session') : pageData([account]);
      }
      if (revoked && url.pathname === '/api/v1/auth/refresh') {
        return problem(401, 'invalid_session');
      }
    });
    await screen.findByRole('link', { name: account.displayName });
    revoked = true;
    await act(() => client.invalidateQueries({ queryKey: ['workspace-data'] }));

    await screen.findByRole('heading', { name: 'Sign in' });
    expect(screen.queryByText(account.displayName)).toBeNull();
    expect(
      client.getQueriesData({ queryKey: ['workspace-data'] }),
    ).toHaveLength(0);
    expect(requests('/api/v1/auth/refresh')).toHaveLength(2);
  });
});

describe('platform moderation and finance', () => {
  it('filters cases and sends only a confirmed permitted content action', async () => {
    const queue = '/api/v1/moderation/cases';
    const id = 'a0f26c7d-b6d6-4a43-92d2-b055d68f9a7c';
    const detail = `${queue}/${id}`;
    const summary = {
      id,
      targetType: 'POST',
      targetId,
      ownerId: secondId,
      assigneeId: staff.id,
      status: 'IN_REVIEW',
      createdAt,
      reportCount: 1,
      platformRestricted: false,
    };
    const result = () => ({
      summary,
      reports: { items: [], page: 0, size: 20, total: 0 },
      actions: [],
      allowedActions: summary.platformRestricted
        ? ['RESTORE']
        : ['HIDE', 'DISMISS'],
    });
    const { requests } = boot(
      '/moderation/cases',
      (url) => {
        if (url.pathname === queue) return pageData([summary]);
        if (url.pathname === detail) return Response.json(result());
        if (url.pathname === `${detail}/resolve`) {
          summary.platformRestricted = true;
          summary.status = 'RESOLVED';
          return Response.json(result());
        }
      },
      { ...staff, roles: ['USER', 'MODERATOR'] },
    );
    await vi.dynamicImportSettled();
    fireEvent.change(await screen.findByLabelText('Status'), {
      target: { value: 'IN_REVIEW' },
    });
    fireEvent.change(screen.getByLabelText('Case, target, or owner ID'), {
      target: { value: id },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Apply filters' }));
    await vi.dynamicImportSettled();
    const link = await screen.findByRole('link', { name: `View case ${id}` });
    const [request] = requests(queue).at(-1) ?? [];
    expect(
      new URL(request ?? '', 'http://127.0.0.1:3000').searchParams.get('query'),
    ).toBe(id);
    expect(
      new URL(request ?? '', 'http://127.0.0.1:3000').searchParams.get(
        'status',
      ),
    ).toBe('IN_REVIEW');
    fireEvent.click(link);
    await vi.dynamicImportSettled();
    expect(screen.queryByRole('button', { name: 'Assign case' })).toBeNull();
    fireEvent.click(
      await screen.findByRole('button', { name: 'Resolve and hide content' }),
    );
    const dialog = screen.getByRole('dialog', {
      name: 'Resolve and hide content',
    });
    const confirm = within(dialog).getByRole<HTMLButtonElement>('button', {
      name: 'Resolve and hide content',
    });
    expect(confirm.disabled).toBe(true);
    expect(requests(`${detail}/resolve`)).toHaveLength(0);
    fireEvent.change(within(dialog).getByLabelText(/Decision reason/), {
      target: { value: 'Violation was confirmed.' },
    });
    fireEvent.click(confirm);
    await screen.findByText('Hidden by platform moderation');
    expect(
      screen.getByRole('button', { name: 'Restore content' }),
    ).toBeTruthy();
    const [, write] = requests(`${detail}/resolve`)[0] ?? [];
    expect(new Headers(write?.headers).get('X-XSRF-TOKEN')).toBe(
      'test-csrf-token',
    );
    expect(JSON.parse(String(write?.body))).toEqual({
      reason: 'Violation was confirmed.',
      action: 'HIDE',
    });
  });

  it('shows exact totals in separate currencies and missing amounts as unavailable', async () => {
    const gross = '900719925474099313';
    boot('/admin/finance?from=2026-01-01&to=2026-01-21', (url) => {
      if (url.pathname !== '/api/v1/admin/financial-overview') return;
      expect(url.searchParams.get('from')).toBe('2026-01-01');
      expect(url.searchParams.get('to')).toBe('2026-01-21');
      return Response.json({
        from: '2026-01-01',
        to: '2026-01-21',
        availability: 'PARTIAL',
        membershipAvailability: 'CURRENT',
        currencies: [
          {
            currency: 'PLN',
            grossMinor: gross,
            payments: 8,
            activePaidMemberships: 3,
          },
          {
            currency: 'USD',
            grossMinor: '2500',
            platformFeesMinor: '200',
            afterPlatformFeesMinor: '2300',
            payments: 1,
            activePaidMemberships: 0,
          },
        ],
      });
    });
    await vi.dynamicImportSettled();
    const pln = await screen.findByRole('region', {
      name: 'PLN financial overview',
    });
    const usd = screen.getByRole('region', { name: 'USD financial overview' });
    const formatted = (amountMinor: string, currency: 'USD' | 'PLN') =>
      formatMoney({ amountMinor, currency }).replace(/\s/gu, ' ');
    expect(within(pln).getByText(formatted(gross, 'PLN'))).toBeTruthy();
    expect(within(pln).getAllByText('Unavailable')).toHaveLength(2);
    expect(within(usd).getByText(formatted('2300', 'USD'))).toBeTruthy();
    expect(within(usd).getByText('0')).toBeTruthy();
  });
});

describe('administrative screens', () => {
  it('searches and filters users and paginates without dropping filters', async () => {
    const { requests } = boot('/admin/users', (url) => {
      if (url.pathname !== '/api/v1/admin/users') return;
      if (!url.searchParams.get('query')) return pageData([account]);
      const current = Number(url.searchParams.get('page'));
      return pageData(
        [
          current === 0
            ? account
            : { ...account, id: secondId, displayName: 'Riley Reed' },
        ],
        current,
        2,
        1,
      );
    });
    await screen.findByRole('link', { name: account.displayName });
    fireEvent.change(screen.getByLabelText('Search accounts'), {
      target: { value: 'Riley' },
    });
    fireEvent.change(screen.getByLabelText('Role', { exact: true }), {
      target: { value: 'CREATOR' },
    });
    fireEvent.change(screen.getByLabelText('Status', { exact: true }), {
      target: { value: 'ACTIVE' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Apply filters' }));
    await screen.findByText('Page 1 of 2');
    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    await screen.findByRole('link', { name: 'Riley Reed' });
    const request = requests('/api/v1/admin/users').at(-1)?.[0];
    expect(
      Object.fromEntries(new URLSearchParams(request?.split('?')[1])),
    ).toEqual({
      page: '1',
      query: 'Riley',
      status: 'ACTIVE',
      role: 'CREATOR',
    });
  });

  it('shows a loading state then permits retry and displays the empty results state', async () => {
    let respond!: (value: Response) => void;
    const pending = new Promise<Response>((resolve) => {
      respond = resolve;
    });
    let recover = false;
    boot('/admin/users', (url) => {
      if (url.pathname === '/api/v1/admin/users') {
        return recover
          ? pageData([])
          : pending.then((response) => response.clone());
      }
    });
    await screen.findByText('Loading accounts…');
    respond(problem(500, 'internal_error', 'Internal details'));
    expect((await screen.findByRole('alert')).textContent).not.toContain(
      'Internal details',
    );
    recover = true;
    fireEvent.click(screen.getByRole('button', { name: 'Try again' }));
    await screen.findByText('No accounts found on this page.');
  });

  it('confirms role replacement and preserves direct USER and CREATOR assignments', async () => {
    let profile = account;
    const { requests } = boot(`/admin/users/${targetId}`, (url) => {
      if (url.pathname === detailPath) return Response.json(profile);
      if (url.pathname === `${detailPath}/roles`) {
        profile = { ...account, roles: ['USER', 'CREATOR', 'MODERATOR'] };
        return Response.json(profile);
      }
    });
    await screen.findByRole('heading', { name: account.displayName });
    expect(screen.getByText('Verified')).toBeTruthy();
    const action = screen.getByRole('button', { name: 'Edit roles' });
    fireEvent.click(action);
    const opened = screen.getByRole('dialog');
    fireEvent.click(within(opened).getByRole('button', { name: 'Cancel' }));
    expect(requests(`${detailPath}/roles`)).toHaveLength(0);

    fireEvent.click(action);
    const dialog = screen.getByRole('dialog');
    const user = within(dialog).getByRole<HTMLInputElement>('checkbox', {
      name: 'USER',
    });
    expect(user.disabled && user.checked).toBe(true);
    fireEvent.click(
      within(dialog).getByRole('checkbox', { name: 'MODERATOR' }),
    );
    fireEvent.click(within(dialog).getByRole('button', { name: 'Save roles' }));

    await screen.findByText('Assigned roles updated.');
    expect(screen.queryByRole('dialog')).toBeNull();
    const request = requests(`${detailPath}/roles`).at(0)?.[1];
    expect(request?.method).toBe('PUT');
    expect(new Headers(request?.headers).get('Authorization')).toBe(
      'Bearer test-bearer-token',
    );
    expect(new Headers(request?.headers).get('X-XSRF-TOKEN')).toBe(
      'test-csrf-token',
    );
    expect(request?.body).toBe(
      JSON.stringify({ roles: ['USER', 'CREATOR', 'MODERATOR'] }),
    );
  });

  it('requires a valid suspension reason and expiry and shows the returned restriction', async () => {
    let profile = account;
    const { requests } = boot(`/admin/users/${targetId}`, (url) => {
      if (url.pathname === detailPath) return Response.json(profile);
      if (url.pathname === `${detailPath}/suspend`) {
        profile = {
          ...account,
          status: 'SUSPENDED',
          restrictions: [
            {
              id: 'suspension-id',
              type: 'SUSPENSION',
              state: 'ACTIVE',
              reason: 'Reviewed for abuse',
              createdBy: actorId,
              createdAt,
              expiresAt: '2026-02-01T10:00:00Z',
            },
          ],
        };
        return Response.json(profile);
      }
    });
    fireEvent.click(
      await screen.findByRole('button', { name: 'Suspend account' }),
    );
    const dialog = screen.getByRole('dialog');
    const reason = within(dialog).getByLabelText('Reason');
    const expiry = within(dialog).getByLabelText('Expires at');
    const submit = within(dialog).getByRole('button', {
      name: 'Suspend account',
    });
    fireEvent.change(reason, { target: { value: 'Too short' } });
    fireEvent.click(submit);
    await within(dialog).findByText('Enter a reason of 10 to 500 characters.');
    fireEvent.change(reason, { target: { value: 'Reviewed for abuse' } });
    fireEvent.change(expiry, { target: { value: '2000-01-01T00:00' } });
    fireEvent.click(submit);
    await within(dialog).findByText(
      'Choose an expiry within the next 90 days.',
    );
    expect(requests(`${detailPath}/suspend`)).toHaveLength(0);
    fireEvent.change(expiry, {
      target: {
        value: toLocalDateTime(new Date(Date.now() + 86_400_000).toISOString()),
      },
    });
    fireEvent.click(submit);
    await screen.findByText('Account suspended.');
    expect(screen.getByText('Reviewed for abuse')).toBeTruthy();
    expect(
      screen.getByRole('button', { name: 'Restore account' }),
    ).toBeTruthy();
  });

  it('denies a workspace when a mutation is forbidden even if reconciliation is offline', async () => {
    let denied = false;
    const { client, requests } = boot(`/admin/users/${targetId}`, (url) => {
      if (url.pathname === detailPath) return Response.json(account);
      if (url.pathname === `${detailPath}/roles`) {
        denied = true;
        return problem(403, 'access_denied');
      }
      if (denied && url.pathname === '/api/v1/auth/me')
        return problem(503, 'unavailable');
    });
    fireEvent.click(await screen.findByRole('button', { name: 'Edit roles' }));
    fireEvent.click(
      within(screen.getByRole('dialog')).getByRole('button', {
        name: 'Save roles',
      }),
    );

    await screen.findByRole('heading', { name: 'Access denied' });
    expect(
      screen.queryByRole('heading', { name: account.displayName }),
    ).toBeNull();
    expect(
      client.getQueriesData({ queryKey: ['workspace-data'] }),
    ).toHaveLength(0);
    expect(requests('/api/v1/auth/refresh')).toHaveLength(1);
  });

  it('filters audit events and reveals only supported metadata fields', async () => {
    const { requests } = boot('/admin/audit-logs', (url) => {
      if (url.pathname !== '/api/v1/admin/audit-logs') return;
      if (!url.searchParams.has('action')) return pageData([]);
      return pageData([
        {
          id: 'event-id',
          actorId,
          targetId,
          action: 'USER_SUSPENDED',
          createdAt,
          metadata: {
            reason: 'Reviewed for abuse',
            revokedSessions: 2,
            unknownField: 'Hidden value',
          },
        },
      ]);
    });

    await screen.findByText('No audit events match these filters.');
    fireEvent.change(screen.getByLabelText('Action'), {
      target: { value: 'USER_SUSPENDED' },
    });
    fireEvent.change(screen.getByLabelText('Target ID'), {
      target: { value: targetId },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Apply filters' }));
    await screen.findByRole('heading', { name: 'Account suspended' });
    fireEvent.click(screen.getByText('Event details', { exact: true }));
    expect(screen.getByText('Reviewed for abuse')).toBeTruthy();
    expect(screen.queryByText('Hidden value')).toBeNull();
    expect(requests('/api/v1/admin/audit-logs').at(-1)?.[0]).toContain(
      `action=USER_SUSPENDED&targetId=${targetId}`,
    );
  });
});
