// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import { StrictMode } from 'react';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { routes } from '@/app/router';
import type { Account } from '@/features/auth/auth-api';
import { AuthProvider } from '@/features/auth/auth-provider';
import { createAuthStore } from '@/features/auth/auth-store';
import { PublicMembershipSection } from '@/features/membership/membership-ui';
import {
  redirectToCheckout,
  validateCheckoutLink,
  type Checkout,
} from './billing-api';

vi.mock(import('./billing-api'), async (load) => ({
  ...(await load()),
  redirectToCheckout: vi.fn(),
}));

const id = '892aab9c-a3de-4aad-b382-eea870923aa7';
const tierPriceId = '87416aba-420c-47fc-9e7a-810416697279';
const sessions = '/api/v1/billing/checkout/sessions';
const date = '2026-01-15T10:00:00Z';
const viewer: Account = {
  id: '00cd3a74-2f65-45db-b290-c8418cd9d25a',
  email: 'member@example.test',
  username: 'test_member',
  displayName: 'Test Member',
  roles: ['USER'],
  accountStatus: 'ACTIVE',
  emailVerified: true,
  createdAt: date,
};
const open: Checkout = {
  id,
  tierPriceId,
  status: 'OPEN',
  creatorSlug: 'creator-fixture',
  creatorName: 'Creator Fixture',
  tierName: 'Supporter',
  amountMinor: 3900,
  currency: 'PLN',
  billingInterval: 'MONTHLY',
  createdAt: date,
  expiresAt: date,
  paidAt: null,
  subscriptionStatus: null,
};
const confirmed: Checkout = {
  ...open,
  status: 'PAYMENT_CONFIRMED',
  paidAt: date,
  subscriptionStatus: 'active',
};
const offer = {
  tierPriceId,
  checkoutAvailable: true,
  amountMinor: open.amountMinor,
  currency: open.currency,
  billingInterval: open.billingInterval,
};
const checkoutUrl = 'https://checkout.stripe.com/c/pay/cs_test_browserFixture';

function problem(status: number, code: string) {
  return Response.json(
    { code },
    { status, headers: { 'Content-Type': 'application/problem+json' } },
  );
}

function boot(
  endpoint: (url: URL, init?: RequestInit) => Response | Promise<Response>,
  path: string,
  user: Account | null = viewer,
  publicOffer = false,
) {
  const fetcher = vi.fn(async (input: string, init?: RequestInit) => {
    const url = new URL(input, 'http://127.0.0.1:3000');
    if (url.pathname === '/api/v1/auth/csrf')
      return Response.json({ token: 'test-csrf' });
    if (url.pathname === '/api/v1/auth/refresh') {
      return user
        ? Response.json({ accessToken: 'test-bearer', expiresIn: 900, user })
        : problem(401, 'invalid_session');
    }
    if (url.pathname === '/api/v1/auth/login')
      return Response.json({
        accessToken: 'test-bearer',
        expiresIn: 900,
        user: viewer,
      });
    if (url.pathname === '/api/v1/auth/me')
      return Response.json(user ?? viewer);
    return endpoint(url, init);
  });
  vi.stubGlobal('fetch', fetcher);
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  const store = createAuthStore(() => client.clear());
  const router = createMemoryRouter(
    publicOffer
      ? [
          {
            path: '/c/creator-fixture',
            element: (
              <PublicMembershipSection
                slug="creator-fixture"
                creatorName="Creator Fixture"
                owner={false}
              />
            ),
          },
        ]
      : routes,
    { initialEntries: [path] },
  );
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

beforeEach(() => {
  Object.defineProperties(HTMLDialogElement.prototype, {
    showModal: {
      configurable: true,
      value(this: HTMLDialogElement) {
        this.open = true;
      },
    },
    close: {
      configurable: true,
      value(this: HTMLDialogElement) {
        this.open = false;
      },
    },
  });
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  vi.clearAllMocks();
});

function offered(amountMinor: number) {
  return Response.json({
    tiers: [
      {
        id: 'tier-fixture',
        name: open.tierName,
        description: 'Supports the creator',
        sortOrder: 0,
        benefits: [],
        monthlyPrice: { ...offer, amountMinor },
        yearlyPrice: null,
        annualSavingsPercent: null,
      },
    ],
  });
}

describe('Sandbox membership checkout', () => {
  it('confirms exact recurring terms and submits only the immutable local price', async () => {
    let settle!: (response: Response) => void;
    const pending = new Promise<Response>((resolve) => {
      settle = resolve;
    });
    const { fetcher, client } = boot(
      (url) => {
        if (url.pathname === sessions) return pending;
        if (url.pathname === '/api/v1/users/me/memberships')
          return Response.json({ items: [], total: 0, page: 0, size: 20 });
        return offered(open.amountMinor);
      },
      '/c/creator-fixture',
      viewer,
      true,
    );
    fireEvent.click(
      await screen.findByRole('button', { name: 'Join membership' }),
    );
    const dialog = screen.getByRole('dialog', {
      name: 'Confirm Sandbox membership',
    });
    expect(dialog.textContent).toMatch(
      /Creator Fixture.*Supporter.*39.*PLN.*each month.*recurring/i,
    );
    const buy = screen.getByRole('button', {
      name: 'Continue to Stripe Checkout',
    });
    fireEvent.click(buy);
    fireEvent.click(buy);
    await waitFor(() =>
      expect(
        fetcher.mock.calls.filter(([url]) => url.endsWith(sessions)),
      ).toHaveLength(1),
    );
    const [, options] =
      fetcher.mock.calls.find(([url]) => url.endsWith(sessions)) ?? [];
    expect(options?.body).toBe(JSON.stringify({ tierPriceId }));
    expect(new Headers(options?.headers).get('X-XSRF-TOKEN')).toBe('test-csrf');
    settle(Response.json({ ...open, url: checkoutUrl }));
    await waitFor(() =>
      expect(redirectToCheckout).toHaveBeenCalledWith(new URL(checkoutUrl)),
    );
    expect(
      JSON.stringify(
        client
          .getQueryCache()
          .getAll()
          .map(({ state }) => state.data),
      ),
    ).not.toContain(checkoutUrl);
  });

  it('requires a new confirmation after Stripe rejects the stale price', async () => {
    let stale = false;
    boot(
      (url) => {
        if (url.pathname === sessions) {
          stale = true;
          return problem(409, 'billing_price_unavailable');
        }
        if (url.pathname === '/api/v1/users/me/memberships')
          return Response.json({ items: [], total: 0, page: 0, size: 20 });
        return offered(stale ? 4900 : 3900);
      },
      '/c/creator-fixture',
      viewer,
      true,
    );
    fireEvent.click(
      await screen.findByRole('button', { name: 'Join membership' }),
    );
    fireEvent.click(
      screen.getByRole('button', { name: 'Continue to Stripe Checkout' }),
    );
    await screen.findByText(/review the current price/i);
    expect(
      (
        screen.getByRole('button', {
          name: 'Continue to Stripe Checkout',
        }) as HTMLButtonElement
      ).disabled,
    ).toBe(true);
    expect(redirectToCheckout).not.toHaveBeenCalled();
  });

  it('ignores claimed browser payment success and reads owner status before confirming', async () => {
    const { fetcher } = boot(
      (url) =>
        url.pathname.endsWith('/refresh')
          ? Response.json(confirmed)
          : Response.json(open),
      `/checkout/success?checkoutId=${id}&status=paid`,
    );
    await screen.findByRole('heading', { name: 'Checkout open' });
    expect(screen.queryByText('Payment confirmed')).toBeNull();
    expect(
      fetcher.mock.calls.some(
        ([url]) => url.endsWith('/refresh') && url.includes(sessions),
      ),
    ).toBe(false);
    fireEvent.click(screen.getByRole('button', { name: 'Refresh status' }));
    await screen.findByRole('heading', { name: 'Payment confirmed' });
    expect(
      screen.getByText(/premium content access will be available/i),
    ).toBeTruthy();
  });

  it('keeps an open checkout on cancel and confirms explicit expiration with Stripe', async () => {
    const { fetcher } = boot(
      (url) =>
        url.pathname.endsWith('/expire')
          ? Response.json({ ...open, status: 'EXPIRED' })
          : Response.json(open),
      `/checkout/cancel?checkoutId=${id}`,
    );
    await screen.findByText(/may still accept payment/i);
    expect(
      fetcher.mock.calls.some(
        ([url, init]) => url.includes(sessions) && init?.method === 'POST',
      ),
    ).toBe(false);
    fireEvent.click(screen.getByRole('button', { name: 'Expire checkout' }));
    const dialog = screen.getByRole('dialog');
    fireEvent.click(
      dialog.querySelector('button[type=submit]') as HTMLButtonElement,
    );
    await screen.findByRole('heading', { name: 'Checkout expired' });
    expect(
      screen.queryByRole('button', { name: 'Resume checkout' }),
    ).toBeNull();
  });

  it('resumes only the original session and shows expiration when Stripe closed it first', async () => {
    const { fetcher } = boot(
      (url) =>
        url.pathname.endsWith('/resume')
          ? Response.json({ ...open, status: 'EXPIRED' })
          : Response.json(open),
      `/checkout/cancel?checkoutId=${id}`,
    );
    fireEvent.click(
      await screen.findByRole('button', { name: 'Resume checkout' }),
    );
    await screen.findByRole('heading', { name: 'Checkout expired' });
    const checkoutWrites = fetcher.mock.calls.filter(
      ([url, init]) => url.includes(sessions) && init?.method === 'POST',
    );
    expect(checkoutWrites.map(([url]) => url)).toEqual([
      `${sessions}/${id}/resume`,
    ]);
    expect(redirectToCheckout).not.toHaveBeenCalled();
  });

  it('blocks another deliberate refresh until Retry-After', async () => {
    const { fetcher } = boot((url) => {
      if (!url.pathname.endsWith('/refresh')) return Response.json(open);
      const response = problem(429, 'billing_checkout_busy');
      response.headers.set('Retry-After', '15');
      return response;
    }, `/checkout/success?checkoutId=${id}`);
    fireEvent.click(
      await screen.findByRole('button', { name: 'Refresh status' }),
    );
    await screen.findByText(/stripe refresh is temporarily limited/i);
    const refresh = screen.getByRole('button', {
      name: 'Refresh status',
    }) as HTMLButtonElement;
    expect(refresh.disabled).toBe(true);
    fireEvent.click(refresh);
    expect(
      fetcher.mock.calls.filter(([url]) =>
        url.endsWith(`${sessions}/${id}/refresh`),
      ),
    ).toHaveLength(1);
  });

  it('retains the owner checkout reference through authentication without keeping injected parameters', async () => {
    const { router, store, fetcher } = boot(
      () => Response.json(confirmed),
      `/checkout/success?checkoutId=${id}&next=https://evil.example`,
      null,
    );
    await screen.findByRole('heading', { name: 'Sign in' });
    expect(fetcher.mock.calls.some(([url]) => url.includes(sessions))).toBe(
      false,
    );
    await act(() =>
      store.signIn({ email: viewer.email, password: 'a test passphrase' }),
    );
    await screen.findByRole('heading', { name: 'Payment confirmed' });
    expect(router.state.location.search).toBe(`?checkoutId=${id}`);
  });

  it('loads persisted history by owner and clears it when the session is lost', async () => {
    const { client, store } = boot(
      () => Response.json({ items: [confirmed], total: 1, page: 0, size: 20 }),
      '/settings/payments',
    );
    await screen.findByRole('heading', { name: 'Supporter' });
    expect(
      client.getQueriesData({ queryKey: ['billing', 'history', viewer.id] }),
    ).toHaveLength(1);
    act(() => store.clearLocalSession());
    await screen.findByRole('heading', { name: 'Sign in' });
    expect(screen.queryByRole('heading', { name: 'Supporter' })).toBeNull();
    expect(client.getQueriesData({ queryKey: ['billing'] })).toHaveLength(0);
  });

  it('accepts the Stripe-hosted g route and preserves the fragment', () => {
    const url = 'https://checkout.stripe.com/g/pay/cs_test_fixture#fixture';
    expect(validateCheckoutLink(url).href).toBe(url);
  });

  it.each([
    'https://evil.example/c/pay/cs_test_fixture',
    'https://checkout.stripe.com/c/pay/cs_live_fixture',
    'https://checkout.stripe.com/g/pay/cs_live_fixture',
    'https://checkout.stripe.com/g/pay/cs_test_fixture/extra',
    'https://checkout.stripe.com@evil.example/c/pay/cs_test_fixture',
    'http://checkout.stripe.com/c/pay/cs_test_fixture',
  ])('rejects unsafe hosted URLs %s', (url) => {
    expect(() => validateCheckoutLink(url)).toThrow();
  });
});
