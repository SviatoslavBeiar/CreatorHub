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
import { afterEach, describe, expect, it, vi } from 'vitest';

import { routes } from '@/app/router';
import type { Account } from '@/features/auth/auth-api';
import { AuthProvider } from '@/features/auth/auth-provider';
import { createAuthStore } from '@/features/auth/auth-store';

import {
  UnsafeStripeLink,
  validateStripeLink,
  visitStripe,
  type Monetization,
} from './monetization-api';

vi.mock(import('./monetization-api'), async (load) => ({
  ...(await load()),
  visitStripe: vi.fn(),
}));

const studio = '/studio/monetization';
const api = '/api/v1/creators/me/monetization';
const when = '2026-01-15T10:00:00Z';
const creator: Account = {
  id: '00cd3a74-2f65-45db-b290-c8418cd9d25a',
  email: 'creator@example.test',
  username: 'test_creator',
  displayName: 'Test Creator',
  roles: ['USER', 'CREATOR'],
  accountStatus: 'ACTIVE',
  emailVerified: true,
  createdAt: when,
};
const creatorPage = {
  id: '7d07cd33-7beb-443c-aa04-590781850fa8',
  slug: 'creator-fixture',
  displayName: 'Creator Fixture',
  categories: [],
  socialLinks: [],
  publicationStatus: 'DRAFT',
  followerCount: 0,
  missingFields: [],
  createdAt: when,
  updatedAt: when,
};
const unconnected: Monetization = {
  enabled: true,
  sandbox: true,
  status: 'NOT_CONNECTED',
  country: null,
  supportedCountries: ['PL'],
  detailsSubmitted: false,
  paymentReady: false,
  payoutReady: false,
  requirements: { currentlyDue: 0, pastDue: 0, pendingVerification: 0 },
  fresh: false,
  lastSyncedAt: null,
  actions: {
    connect: true,
    refresh: false,
    onboarding: false,
    dashboard: false,
  },
  checkoutAvailable: false,
  checkoutEnabled: false,
};
const onboarding: Monetization = {
  ...unconnected,
  status: 'ONBOARDING_REQUIRED',
  country: 'PL',
  fresh: true,
  lastSyncedAt: when,
  requirements: { currentlyDue: 3, pastDue: 0, pendingVerification: 0 },
  actions: {
    connect: false,
    refresh: true,
    onboarding: true,
    dashboard: false,
  },
};

const ready: Monetization = {
  ...onboarding,
  status: 'READY',
  detailsSubmitted: true,
  paymentReady: true,
  payoutReady: true,
  requirements: unconnected.requirements,
  actions: { ...onboarding.actions, onboarding: false, dashboard: true },
};

function problem(status: number, code: string) {
  return Response.json(
    { code },
    {
      status,
      headers: { 'Content-Type': 'application/problem+json' },
    },
  );
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  const pending = new Promise<T>((settle) => {
    resolve = settle;
  });
  return { pending, resolve };
}

function boot(
  endpoint: (url: URL, init?: RequestInit) => Response | Promise<Response>,
  path = studio,
  user: Account | null = creator,
) {
  const fetcher = vi.fn(async (input: string, init?: RequestInit) => {
    const url = new URL(input, 'http://127.0.0.1:3000');
    if (url.pathname === '/api/v1/auth/csrf') {
      return Response.json({ token: 'test-csrf' });
    }
    if (url.pathname === '/api/v1/auth/refresh') {
      return user
        ? Response.json({ accessToken: 'test-bearer', expiresIn: 900, user })
        : problem(401, 'invalid_session');
    }
    if (url.pathname === '/api/v1/auth/login') {
      return Response.json({
        accessToken: 'test-bearer',
        expiresIn: 900,
        user: creator,
      });
    }
    if (url.pathname === '/api/v1/auth/me')
      return Response.json(user ?? creator);
    if (url.pathname === '/api/v1/creators/me')
      return Response.json(creatorPage);
    if (url.pathname.startsWith(api)) return endpoint(url, init);
    return problem(404, 'not_found');
  });
  vi.stubGlobal('fetch', fetcher);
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
  return { client, fetcher, router, store };
}

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  vi.clearAllMocks();
});

describe('creator monetization', () => {
  it('does not request monetization data for a non-creator account', async () => {
    const endpoint = vi.fn(() => problem(403, 'access_denied'));
    boot(endpoint, studio, { ...creator, roles: ['USER', 'ADMIN'] });
    await screen.findByText(
      'Set up your creator page to open the studio.',
      {},
      { timeout: 5000 },
    );
    expect(endpoint).not.toHaveBeenCalled();
  });

  it('shows the Studio navigation, disabled mode and checkout policy', async () => {
    boot(() =>
      Response.json({
        ...unconnected,
        enabled: false,
        supportedCountries: [],
        actions: { ...unconnected.actions, connect: false },
      }),
    );
    await screen.findByText('Configuration unavailable');
    expect(
      within(screen.getByRole('navigation', { name: 'Creator Studio' }))
        .getByRole('link', { name: 'Monetization' })
        .getAttribute('href'),
    ).toBe(studio);
    expect(screen.getByText('Stripe Sandbox')).toBeTruthy();
    expect(
      screen.getByText('Membership checkout is unavailable.'),
    ).toBeTruthy();
    expect(
      screen.queryByRole('button', { name: 'Connect with Stripe' }),
    ).toBeNull();
  });

  it('displays Sandbox checkout availability from the backend', async () => {
    boot(() =>
      Response.json({
        ...onboarding,
        status: 'READY',
        detailsSubmitted: true,
        paymentReady: true,
        payoutReady: true,
        checkoutEnabled: true,
        checkoutAvailable: true,
      }),
    );
    await screen.findByText('Ready to accept Sandbox membership purchases.');
    expect(
      screen.queryByText('Membership checkout is unavailable.'),
    ).toBeNull();
  });

  it('offers operator help when an unfinished connection cannot safely be retried', async () => {
    boot(() =>
      Response.json({
        ...unconnected,
        status: 'CREATING',
        country: 'PL',
        actions: { ...unconnected.actions, connect: false },
      }),
    );
    await screen.findByText('Setup in progress');
    expect(
      screen.getByText(
        'CreatorHub could not confirm the existing connection. Contact the platform operator to resume setup.',
      ),
    ).toBeTruthy();
    expect(
      screen.queryByRole('button', { name: 'Resume Stripe connection' }),
    ).toBeNull();
  });

  it('requires an allowed country, submits once with CSRF and leaves temporary links outside the cache', async () => {
    const connect = deferred<Response>();
    const link = 'https://connect.stripe.com/setup/test-link';
    const { client, fetcher } = boot((url) => {
      if (url.pathname === `${api}/connect`) return connect.pending;
      if (url.pathname === `${api}/onboarding-link`)
        return Response.json({ url: link });
      return Response.json(unconnected);
    });
    const submit = await screen.findByRole<HTMLButtonElement>('button', {
      name: 'Connect with Stripe',
    });
    expect(submit.disabled).toBe(true);
    fireEvent.change(screen.getByLabelText('Stripe account country'), {
      target: { value: 'PL' },
    });
    fireEvent.click(submit);
    fireEvent.click(submit);
    await screen.findByRole('button', { name: 'Connecting…' });
    await act(async () => {
      connect.resolve(Response.json(onboarding));
    });
    expect(
      fetcher.mock.calls.filter(([url]) => url.endsWith(`${api}/connect`)),
    ).toHaveLength(1);
    expect(
      fetcher.mock.calls.filter(([url]) =>
        url.endsWith(`${api}/onboarding-link`),
      ),
    ).toHaveLength(1);
    const write = fetcher.mock.calls.find(([url]) =>
      url.endsWith(`${api}/connect`),
    );
    expect(write?.[1]?.method).toBe('POST');
    expect(write?.[1]?.body).toBe(JSON.stringify({ country: 'PL' }));
    expect(new Headers(write?.[1]?.headers).get('X-XSRF-TOKEN')).toBe(
      'test-csrf',
    );
    expect(visitStripe).toHaveBeenCalledWith(new URL(link));
    expect(
      client.getQueryData(['monetization', 'workspace', creator.id]),
    ).toEqual(onboarding);
    expect(client.getQueryData(['monetization', 'workspace'])).toBeUndefined();
    expect(
      JSON.stringify(
        client
          .getQueryCache()
          .getAll()
          .map(({ state }) => state.data),
      ),
    ).not.toContain(link);
    expect(screen.queryByRole('link', { name: link })).toBeNull();
  });

  it('synchronizes once on return under Strict Mode without trusting callback parameters', async () => {
    const { fetcher } = boot(
      (url) =>
        Response.json(
          url.pathname.endsWith('/refresh')
            ? {
                ...onboarding,
                status: 'VERIFICATION_PENDING',
                detailsSubmitted: true,
                requirements: {
                  currentlyDue: 0,
                  pastDue: 0,
                  pendingVerification: 2,
                },
              }
            : onboarding,
        ),
      `${studio}/return?account=someone-else&complete=true`,
    );
    await screen.findByText('Verification pending');
    expect(screen.getByText('Stripe account status updated.')).toBeTruthy();
    expect(screen.queryByText('Ready for future billing')).toBeNull();
    const sync = fetcher.mock.calls.filter(([url]) =>
      url.endsWith(`${api}/refresh`),
    );
    expect(sync).toHaveLength(1);
    expect(sync[0]?.[1]?.body).toBeUndefined();
  });

  it('resumes a trusted callback after signing in without keeping its query string', async () => {
    const { router, store } = boot(
      () => Response.json(onboarding),
      `${studio}/return?next=https://example.test`,
      null,
    );
    await screen.findByRole('heading', { name: 'Sign in' });
    await act(() =>
      store.signIn({ email: creator.email, password: 'a test passphrase' }),
    );
    await screen.findByRole('heading', { name: 'Monetization' });
    expect(router.state.location.pathname).toBe(`${studio}/return`);
    expect(router.state.location.search).toBe('');
  });

  it('uses the fresh ready status already synchronized by Stripe on return', async () => {
    const { fetcher } = boot(() => Response.json(ready), `${studio}/return`);
    await screen.findByText('Ready for future billing');
    expect(screen.getByText('Stripe account status updated.')).toBeTruthy();
    expect(
      fetcher.mock.calls.some(([url]) => url.endsWith(`${api}/refresh`)),
    ).toBe(false);
  });

  it('shares an in-flight return synchronization when the history entry remounts', async () => {
    const pending = deferred<Response>();
    const { fetcher, router } = boot(
      (url) =>
        url.pathname.endsWith('/refresh')
          ? pending.pending
          : Response.json(onboarding),
      `${studio}/return`,
    );
    const requests = () =>
      fetcher.mock.calls.filter(([url]) => url.endsWith(`${api}/refresh`));
    await waitFor(() => expect(requests()).toHaveLength(1));
    await act(() => router.navigate('/dashboard'));
    await act(() => router.navigate(-1));
    await screen.findByText('Onboarding required');
    pending.resolve(Response.json(ready));
    await screen.findByText('Stripe account status updated.');
    expect(requests()).toHaveLength(1);
  });

  it('rereads authoritative status when a webhook wins the return refresh race', async () => {
    let updated = false;
    const { fetcher } = boot((url) => {
      if (url.pathname === `${api}/refresh`) {
        updated = true;
        const response = problem(429, 'stripe_rate_limited');
        response.headers.set('Retry-After', '15');
        return response;
      }
      return Response.json(updated ? ready : onboarding);
    }, `${studio}/return`);
    await screen.findByText('Ready for future billing');
    expect(screen.getByText('Stripe account status updated.')).toBeTruthy();
    expect(
      screen.queryByText(/checked recently|too many attempts/i),
    ).toBeNull();
    expect(
      fetcher.mock.calls.filter(([url]) => url.endsWith(`${api}/refresh`)),
    ).toHaveLength(1);
  });

  it('prevents duplicate manual refreshes and respects the rate-limit header', async () => {
    const response = deferred<Response>();
    const { fetcher } = boot((url) =>
      url.pathname === `${api}/refresh`
        ? response.pending
        : Response.json(onboarding),
    );
    const refresh = await screen.findByRole('button', {
      name: 'Refresh status',
    });
    fireEvent.click(refresh);
    fireEvent.click(refresh);
    const limited = problem(429, 'stripe_rate_limited');
    limited.headers.set('Retry-After', '15');
    response.resolve(limited);
    await screen.findByText(/checked recently/i);
    expect(
      (
        screen.getByRole('button', {
          name: 'Refresh status',
        }) as HTMLButtonElement
      ).disabled,
    ).toBe(true);
    expect(
      fetcher.mock.calls.filter(([url]) => url.endsWith(`${api}/refresh`)),
    ).toHaveLength(1);
  });

  it('replaces an expired link only after consent and rejects an untrusted destination', async () => {
    const endpoint = vi.fn((url: URL) =>
      url.pathname.endsWith('/onboarding-link')
        ? Response.json({
            url: 'https://connect.stripe.com.evil.example/setup',
          })
        : Response.json(onboarding),
    );
    boot(endpoint, `${studio}/refresh?returnUrl=https://evil.example`);
    const renew = await screen.findByRole('button', {
      name: 'Create a new onboarding link',
    });
    expect(
      endpoint.mock.calls.some(([url]) => url.pathname.endsWith('-link')),
    ).toBe(false);
    fireEvent.click(renew);
    await screen.findByText(
      'Stripe returned an unexpected link. Try creating a new link.',
    );
    expect(visitStripe).not.toHaveBeenCalled();
  });

  it('discards an onboarding link and the account cache when the session ends', async () => {
    const request = deferred<Response>();
    const endpoint = vi.fn((url: URL) =>
      url.pathname.endsWith('/onboarding-link')
        ? request.pending
        : Response.json(onboarding),
    );
    const { client, store } = boot(endpoint);
    fireEvent.click(
      await screen.findByRole('button', { name: 'Continue onboarding' }),
    );
    await waitFor(() =>
      expect(
        endpoint.mock.calls.some(([url]) =>
          url.pathname.endsWith('/onboarding-link'),
        ),
      ).toBe(true),
    );
    await act(async () => {
      store.clearLocalSession();
      request.resolve(
        Response.json({ url: 'https://connect.stripe.com/setup/test-link' }),
      );
    });
    await screen.findByRole('heading', { name: 'Sign in' });
    expect(visitStripe).not.toHaveBeenCalled();
    expect(client.getQueriesData({ queryKey: ['monetization'] })).toEqual([]);
  });

  it('shows separate payment and payout readiness and opens the Stripe dashboard', async () => {
    const link = 'https://connect.stripe.com/express/test-dashboard';
    boot((url) =>
      url.pathname.endsWith('/dashboard-link')
        ? Response.json({ url: link })
        : Response.json({
            ...onboarding,
            status: 'RESTRICTED',
            paymentReady: true,
            detailsSubmitted: true,
            actions: { ...onboarding.actions, dashboard: true },
          }),
    );
    const open = await screen.findByRole('button', {
      name: 'Open Stripe Dashboard',
    });
    const readiness = within(
      screen.getByRole('region', { name: 'Stripe readiness' }),
    );
    expect(
      readiness.getByText('Payment processing').nextElementSibling?.textContent,
    ).toBe('Ready');
    expect(readiness.getByText('Payouts').nextElementSibling?.textContent).toBe(
      'Restricted',
    );
    fireEvent.click(open);
    await act(async () => {});
    expect(visitStripe).toHaveBeenCalledWith(new URL(link));
    expect(
      screen.getByText('Membership checkout is unavailable.'),
    ).toBeTruthy();
  });

  it('retains the workspace and displays unknown readiness after a sync failure', async () => {
    let failed = false;
    boot((url) => {
      if (url.pathname.endsWith('/refresh')) {
        failed = true;
        return problem(503, 'stripe_unavailable');
      }
      return Response.json(
        failed
          ? { ...onboarding, status: 'SYNC_ERROR', fresh: false }
          : onboarding,
      );
    });
    fireEvent.click(
      await screen.findByRole('button', { name: 'Refresh status' }),
    );
    expect((await screen.findByRole('alert')).textContent).toContain(
      'could not confirm',
    );
    await screen.findByText('Status unavailable');
    const readiness = within(
      screen.getByRole('region', { name: 'Stripe readiness' }),
    );
    expect(
      readiness.getByText('Payment processing').nextElementSibling?.textContent,
    ).toBe('Unknown');
    expect(screen.getByRole('button', { name: 'Refresh status' })).toBeTruthy();
  });

  it('shows loading and handles initial application errors', async () => {
    const response = deferred<Response>();
    boot(() => response.pending.then((value) => value.clone()));
    await screen.findByText('Loading monetization settings…');
    await act(async () => {
      response.resolve(problem(503, 'stripe_platform_mismatch'));
    });
    await screen.findByText(
      'Stripe Sandbox is unavailable in this environment.',
    );
    expect(screen.getByRole('button', { name: 'Try again' })).toBeTruthy();
  });
});

describe('Stripe link validation', () => {
  it.each([
    '//connect.stripe.com/setup',
    'http://connect.stripe.com/setup',
    'https://connect.stripe.com.example.test/setup',
    'https://connect.stripe.com@example.test/setup',
    'https://example.test@connect.stripe.com/setup',
    'https://connect.stripe.com:8443/setup',
  ])('refuses %s as an onboarding destination', (url) => {
    expect(() => validateStripeLink(url)).toThrow(UnsafeStripeLink);
  });
});
