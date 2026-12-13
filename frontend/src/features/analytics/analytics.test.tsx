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
import { createMemoryRouter, RouterProvider } from 'react-router';
import { afterEach, expect, it, vi } from 'vitest';

import { routes } from '@/app/router';
import type { Account } from '@/features/auth/auth-api';
import { AuthProvider } from '@/features/auth/auth-provider';
import { createAuthStore } from '@/features/auth/auth-store';
import { formatMoney } from '@/features/membership/money';
import type { AnalyticsOverview } from './analytics-api';
import { chartCoordinates } from './analytics-format';

const instant = '2024-02-29T13:00:00Z';
const viewer: Account = {
  id: '00cd3a74-2f65-45db-b290-c8418cd9d25a',
  email: 'creator@example.test',
  username: 'test_creator',
  displayName: 'Test Creator',
  accountStatus: 'ACTIVE',
  roles: ['USER', 'CREATOR'],
  emailVerified: true,
  createdAt: instant,
};
const another = {
  ...viewer,
  id: 'aa5bd5ab-420c-47fc-9e7a-810416697279',
  username: 'other_creator',
};

function overview(tier = 'Supporters'): AnalyticsOverview {
  return {
    generatedAt: instant,
    financialHistoryStatus: 'CURRENT',
    range: {
      start: '2024-02-28T00:00:00Z',
      endExclusive: '2024-03-01T00:00:00Z',
      startDate: '2024-02-28',
      endDate: '2024-02-29',
      timezone: 'UTC',
      bucketDays: 1,
    },
    currencies: ['PLN', 'USD'],
    revenue: [
      {
        currency: 'PLN',
        grossMinor: '22000',
        platformFeesMinor: '2200',
        afterPlatformFeesMinor: '19800',
        payments: 2,
        renewals: 0,
        recurring: {
          activeMembers: 2,
          mrrMinor: '3667',
          arrMinor: '44000',
          arpuMinor: '1833',
        },
        series: [
          {
            date: '2024-02-28',
            grossMinor: '2000',
            payments: 1,
            newPaidMembers: 1,
          },
          {
            date: '2024-02-29',
            grossMinor: '20000',
            payments: 1,
            newPaidMembers: 1,
          },
        ],
      },
      {
        currency: 'USD',
        grossMinor: '1000',
        platformFeesMinor: null,
        afterPlatformFeesMinor: null,
        payments: 1,
        renewals: 0,
        recurring: {
          activeMembers: 1,
          mrrMinor: '1000',
          arrMinor: '12000',
          arpuMinor: '1000',
        },
        series: [],
      },
    ],
    members: {
      active: 3,
      monthly: 2,
      yearly: 1,
      scheduledCancellations: 1,
      expiredAccess: 0,
      paymentProblems: 0,
      newPaidMembers: 3,
      endedMemberships: 0,
      snapshotStatus: 'CURRENT',
      churnPercent: null,
      oldestLifecycleObservationAt: instant,
    },
    audience: {
      followers: 4,
      newSurvivingFollows: 1,
      paidFollowers: 1,
      uniqueCurrentAudience: 6,
    },
    tiers: [
      {
        id: 'supporters',
        name: tier,
        status: 'PUBLISHED',
        activeMembers: 2,
        monthlyMembers: 1,
        yearlyMembers: 1,
        revenue: [
          {
            currency: 'PLN',
            grossMinor: '22000',
            payments: 2,
            mrrMinor: '3667',
          },
        ],
      },
    ],
    tiersTruncated: false,
    content: {
      publishedPosts: 1,
      draftPosts: 0,
      likes: 1,
      undatedLikes: 3,
      comments: 1,
      replies: 2,
      topPosts: [
        {
          id: 'first-post',
          title: 'An owner’s post',
          status: 'PUBLISHED',
          likes: 1,
          undatedLikes: 3,
          comments: 1,
          replies: 2,
        },
      ],
    },
    activity: [{ kind: 'PAYMENT_COLLECTED', occurredAt: instant, label: tier }],
  };
}

function mount(
  handle: (url: URL, init?: RequestInit) => Response | Promise<Response>,
  path = '/studio/analytics',
  account = viewer,
) {
  const fetcher = vi.fn(async (input: string, init?: RequestInit) => {
    const url = new URL(input, 'http://127.0.0.1:3000');
    const other =
      new Headers(init?.headers).get('Authorization') === 'Bearer token-b';
    if (url.pathname === '/api/v1/auth/csrf')
      return Response.json({ token: 'test-csrf' });
    if (url.pathname === '/api/v1/auth/refresh')
      return Response.json({
        accessToken: 'token-a',
        expiresIn: 900,
        user: account,
      });
    if (url.pathname === '/api/v1/auth/login')
      return Response.json({
        accessToken: 'token-b',
        expiresIn: 900,
        user: another,
      });
    if (url.pathname === '/api/v1/auth/logout')
      return new Response(null, { status: 204 });
    if (url.pathname === '/api/v1/creators/me')
      return Response.json({
        id: other
          ? 'a663223d-8093-4fcb-b67d-84a85f6aa702'
          : '5e4dbe2b-79d9-4ad3-992c-01beb4ba2c3f',
        slug: other ? 'other' : 'studio',
        displayName: other ? 'Other studio' : 'Test studio',
        categories: [],
        socialLinks: [],
        publicationStatus: 'PUBLISHED',
        publishedAt: instant,
        followerCount: 4,
        missingFields: [],
        createdAt: instant,
        updatedAt: instant,
      });
    if (!url.pathname.includes('/analytics/'))
      return new Response(null, { status: 404 });
    return handle(url, init);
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
  return { fetcher, client, store, router };
}

function money(amountMinor: string, currency: 'PLN' | 'USD') {
  return formatMoney({ amountMinor, currency });
}
function fetchesFor(
  fetcher: ReturnType<typeof mount>['fetcher'],
  fragment: string,
) {
  return fetcher.mock.calls
    .map(([url]) => url)
    .filter((url) => url.includes(fragment));
}
const apply = () =>
  fireEvent.click(screen.getByRole('button', { name: 'Apply filters' }));

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

it('navigates through Creator Studio and shows separate currency metrics and accessible real charts', async () => {
  const { router } = mount(() => Response.json(overview()), '/studio/profile');
  await vi.dynamicImportSettled();
  const nav = await screen.findByRole('navigation', { name: 'Creator Studio' });
  const link = within(nav).getByRole('link', { name: 'Analytics' });
  expect(link.getAttribute('href')).toBe('/studio/analytics');
  fireEvent.click(link);
  await vi.dynamicImportSettled();
  await screen.findByRole('heading', { name: 'Creator analytics' });
  expect(router.state.location.pathname).toBe('/studio/analytics');
  expect(
    within(nav)
      .getByRole('link', { name: 'Analytics' })
      .getAttribute('aria-current'),
  ).toBe('page');
  const pln = await screen.findByRole('region', { name: 'PLN revenue' });
  const sections = screen.getByRole('navigation', {
    name: 'Analytics sections',
  });
  for (const section of within(sections).getAllByRole('link')) {
    const target = section.getAttribute('href')?.slice(1) ?? '';
    expect(document.getElementById(target)?.tagName).toBe('H2');
  }
  expect(
    within(pln).getByText(money('44000', 'PLN').replace(/\s/gu, ' ')),
  ).toBeTruthy();
  expect(
    within(pln).getByText(money('3667', 'PLN').replace(/\s/gu, ' ')),
  ).toBeTruthy();
  expect(
    within(pln).queryByText(money('1000', 'USD').replace(/\s/gu, ' ')),
  ).toBeNull();
  const usd = screen.getByRole('region', { name: 'USD revenue' });
  expect(within(usd).getAllByText('Unavailable')).toHaveLength(2);
  const trend = within(pln).getByRole('figure', {
    name: 'Revenue trend (PLN)',
  });
  const points = within(trend).getByRole('slider');
  expect(points.getAttribute('aria-valuetext')).toContain(
    money('20000', 'PLN'),
  );
  fireEvent.change(points, { target: { value: '0' } });
  expect(points.getAttribute('aria-valuetext')).toContain(money('2000', 'PLN'));
  expect(
    screen.getByRole('figure', { name: 'Membership tier distribution' }),
  ).toBeTruthy();
  const tiers = screen.getByRole('region', { name: 'Membership tier summary' });
  expect(within(tiers).getByRole('table').tagName).toBe('TABLE');
});

it('validates custom dates and isolates date and currency requests from snapshot values', async () => {
  const { fetcher } = mount((url) => {
    const data = overview();
    if (url.searchParams.get('currency') === 'USD')
      data.revenue = data.revenue.filter((group) => group.currency === 'USD');
    return Response.json(data);
  });
  await screen.findByRole('region', { name: 'PLN revenue' });
  fireEvent.change(screen.getByLabelText('Date range'), {
    target: { value: 'custom' },
  });
  fireEvent.change(screen.getByLabelText('Start date'), {
    target: { value: '2024-02-29' },
  });
  fireEvent.change(screen.getByLabelText('End date'), {
    target: { value: '2024-02-28' },
  });
  apply();
  expect(screen.getByRole('alert').textContent).toContain('on or before');
  expect(fetchesFor(fetcher, '/analytics/overview')).toHaveLength(1);
  fireEvent.change(screen.getByLabelText('End date'), {
    target: { value: '2024-03-01' },
  });
  fireEvent.change(screen.getByLabelText('Reporting timezone'), {
    target: { value: 'Europe/Warsaw' },
  });
  fireEvent.change(screen.getByLabelText('Currency'), {
    target: { value: 'USD' },
  });
  apply();
  await screen.findByRole('region', { name: 'USD revenue' });
  expect(screen.queryByRole('region', { name: 'PLN revenue' })).toBeNull();
  expect(
    screen.getByText('Active paid members').nextElementSibling?.textContent,
  ).toBe('3');
  const request = fetchesFor(fetcher, '/analytics/overview').at(-1);
  expect(request).toContain('timezone=Europe%2FWarsaw');
  expect(request).toContain('start=2024-02-29&end=2024-03-01&currency=USD');
});

it('separates unavailable financial metrics from empty data and retries only on deliberate refresh', async () => {
  let failed = false;
  const { fetcher } = mount(() => {
    const data = overview();
    if (!failed) {
      failed = true;
      return new Response(null, { status: 503 });
    }
    data.financialHistoryStatus = 'UNAVAILABLE';
    data.members.snapshotStatus = 'UNAVAILABLE';
    data.revenue = [];
    data.tiers = [];
    return Response.json(data);
  });
  expect((await screen.findByRole('alert')).textContent).toContain(
    'could not be loaded',
  );
  expect(fetchesFor(fetcher, '/analytics/overview')).toHaveLength(1);
  fireEvent.click(screen.getByRole('button', { name: 'Refresh' }));
  await screen.findByText(
    'Financial history is unavailable for the configured billing environment.',
  );
  expect(
    screen.queryByText('No verified collections in the selected range.'),
  ).toBeNull();
  expect(screen.getByText('No membership tiers yet.')).toBeTruthy();
  expect(
    screen.getByText('Active paid members').nextElementSibling?.textContent,
  ).toBe('Unavailable');
});

it('exports the selected report with bearer authorization and a fixed safe filename', async () => {
  const create = vi.fn(() => 'blob:http://localhost/analytics');
  const revoke = vi.fn();
  vi.stubGlobal(
    'URL',
    Object.assign(class extends URL {}, {
      createObjectURL: create,
      revokeObjectURL: revoke,
    }),
  );
  let name = '';
  vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (
    this: HTMLAnchorElement,
  ) {
    name = this.download;
  });
  const { fetcher } = mount((url, init) => {
    if (url.pathname.endsWith('/export')) {
      expect(new Headers(init?.headers).get('Authorization')).toBe(
        'Bearer token-a',
      );
      expect(new Headers(init?.headers).get('Accept')).toContain('text/csv');
      expect(url.searchParams.get('report')).toBe('content');
      return new Response('post,likes\r\n', {
        headers: { 'Content-Type': 'text/csv; charset=utf-8' },
      });
    }
    return Response.json(overview());
  });
  fireEvent.change(await screen.findByLabelText('Export report'), {
    target: { value: 'content' },
  });
  fireEvent.click(screen.getByRole('button', { name: 'Download CSV' }));
  await waitFor(() => expect(name).toBe('creator-analytics-content.csv'));
  expect(fetchesFor(fetcher, '/analytics/export')).toHaveLength(1);
  expect(create).toHaveBeenCalledOnce();
});

it('clears private results on logout and ignores an earlier account response after a switch', async () => {
  let finish!: (response: Response) => void;
  const earlier = new Promise<Response>((resolve) => {
    finish = resolve;
  });
  const { fetcher, client, store, router } = mount((url, init) => {
    const other =
      new Headers(init?.headers).get('Authorization') === 'Bearer token-b';
    if (!other && url.searchParams.get('days') === '7') return earlier;
    return Response.json(
      overview(other ? 'New account tier' : 'Old account tier'),
    );
  });
  await screen.findByRole('rowheader', { name: /Old account tier/ });
  fireEvent.change(screen.getByLabelText('Date range'), {
    target: { value: '7' },
  });
  apply();
  await waitFor(() => expect(fetchesFor(fetcher, 'days=7')).toHaveLength(1));
  await act(() => store.signOut());
  await screen.findByRole('heading', { name: 'Sign in' });
  expect(client.getQueriesData({ queryKey: ['creator-analytics'] })).toEqual(
    [],
  );
  await act(() =>
    store.signIn({ email: another.email, password: 'isolated test password' }),
  );
  await act(() => router.navigate('/studio/analytics'));
  await screen.findByRole('rowheader', { name: /New account tier/ });
  await act(() => finish(Response.json(overview('Late private result'))));
  expect(screen.queryByText('Late private result')).toBeNull();
  expect(screen.queryByText('Old account tier')).toBeNull();
});

it('does not request creator analytics for a signed-in non-creator', async () => {
  const { fetcher } = mount(
    () => Response.json(overview()),
    '/studio/analytics',
    { ...viewer, roles: ['USER'] },
  );
  await screen.findByRole('heading', { name: 'Creator Studio' });
  expect(
    screen.queryByRole('heading', { name: 'Creator analytics' }),
  ).toBeNull();
  expect(fetchesFor(fetcher, '/analytics/')).toEqual([]);
});

it('scales large chart values without rounding financial display', () => {
  const large = 10n ** 28n;
  expect(chartCoordinates([0n, large / 2n, large]).points).toEqual([
    { x: 0, y: 100 },
    { x: 50, y: 50 },
    { x: 100, y: 0 },
  ]);
  expect(money('900719925474099313', 'USD')).toMatch(/13\b/);
  expect(money('-5', 'USD')).toContain('-');
});
