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
import { postReadKey } from '@/features/post/post-queries';
import {
  redirectToCheckout,
  validateCheckoutLink,
  type Checkout,
} from './billing-api';
import { redirectToPortal, validatePortalLink } from './subscription-api';

vi.mock(import('./billing-api'), async (load) => ({
  ...(await load()),
  redirectToCheckout: vi.fn(),
}));
vi.mock(import('./subscription-api'), async (load) => ({
  ...(await load()),
  redirectToPortal: vi.fn(),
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
  owner = false,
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
                owner={owner}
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

function offered(amountMinor: number, checkoutAvailable = true) {
  return Response.json({
    tiers: [
      {
        id: 'tier-fixture',
        name: open.tierName,
        description: 'Supports the creator',
        sortOrder: 0,
        benefits: [],
        monthlyPrice: { ...offer, amountMinor, checkoutAvailable },
        yearlyPrice: null,
        annualSavingsPercent: null,
      },
    ],
  });
}

describe('Sandbox membership checkout', () => {
  it('only shows an unavailable notice after actual unavailable offers load', async () => {
    let settle!: () => void;
    const pending = new Promise<void>((resolve) => {
      settle = resolve;
    });
    boot(
      async () => {
        await pending;
        return offered(open.amountMinor, false);
      },
      '/c/creator-fixture',
      null,
      true,
    );
    expect(
      screen.queryByText('Membership purchases are not available yet.'),
    ).toBeNull();
    settle();
    expect(
      await screen.findByText('Membership purchases are not available yet.'),
    ).not.toBeNull();
    expect(screen.getByText('Checkout unavailable.')).not.toBeNull();
    expect(screen.queryByRole('link', { name: 'Sign in to join' })).toBeNull();
  });

  it('lets a guest sign in for a ready offer', async () => {
    boot(() => offered(open.amountMinor), '/c/creator-fixture', null, true);
    expect(
      await screen.findByRole('link', { name: 'Sign in to join' }),
    ).not.toBeNull();
    expect(
      screen.queryByText('Membership purchases are not available yet.'),
    ).toBeNull();
  });

  it('explains why the owner cannot buy without showing a platform warning', async () => {
    boot(
      () => offered(open.amountMinor, false),
      '/c/creator-fixture',
      viewer,
      true,
      true,
    );
    expect(
      await screen.findByText('You own this creator page.'),
    ).not.toBeNull();
    expect(screen.queryByText('Checkout unavailable.')).toBeNull();
    expect(
      screen.queryByText('Membership purchases are not available yet.'),
    ).toBeNull();
    expect(
      screen.queryByRole('button', { name: 'Join membership' }),
    ).toBeNull();
  });

  it('confirms exact recurring terms and submits only the immutable local price', async () => {
    let settle!: (response: Response) => void;
    const pending = new Promise<Response>((resolve) => {
      settle = resolve;
    });
    const { fetcher, client } = boot(
      (url) => {
        if (url.pathname === sessions) return pending;
        if (url.pathname === '/api/v1/users/me/memberships')
          return Response.json({ items: [], total: 0, page: 0, size: 1 });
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
          return Response.json({ items: [], total: 0, page: 0, size: 1 });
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
    const { fetcher, client } = boot(
      (url) =>
        url.pathname.endsWith('/refresh')
          ? Response.json(confirmed)
          : Response.json(open),
      `/checkout/success?checkoutId=${id}&status=paid`,
    );
    const invalidate = vi.spyOn(client, 'invalidateQueries');
    await screen.findByRole('heading', { name: 'Checkout open' });
    expect(screen.queryByText('Payment confirmed')).toBeNull();
    expect(invalidate).not.toHaveBeenCalledWith({ queryKey: postReadKey });
    expect(
      fetcher.mock.calls.some(
        ([url]) => url.endsWith('/refresh') && url.includes(sessions),
      ),
    ).toBe(false);
    fireEvent.click(screen.getByRole('button', { name: 'Refresh status' }));
    await screen.findByRole('heading', { name: 'Payment confirmed' });
    expect(screen.getByText(/checks your paid coverage/i)).toBeTruthy();
    await waitFor(() =>
      expect(invalidate).toHaveBeenCalledWith({ queryKey: postReadKey }),
    );
    expect(
      screen
        .getByRole('link', { name: 'Browse creator posts' })
        .getAttribute('href'),
    ).toBe('/c/creator-fixture/posts');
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

describe('subscriber lifecycle', () => {
  const membershipId = 'c0d04c6c-5576-4fc7-ae52-35fb22cf7521';
  const oldMembershipId = '44efe8f0-7ee1-407a-97fc-ec51653cb3a1';
  const memberships = '/api/v1/users/me/memberships';
  const detail = `${memberships}/${membershipId}`;
  const end = '2026-02-15T10:00:00Z';
  const billing = {
    ...confirmed,
    id: membershipId,
    checkoutId: confirmed.id,
    initialPaymentStatus: 'CONFIRMED',
    syncStatus: 'SYNCED',
    billingPeriodStart: date,
    billingPeriodEnd: end,
    verifiedPaidThrough: end,
    nextBillingAt: end,
    canCancel: true,
    canResume: false,
  };
  const cancellation = {
    ...billing,
    canCancel: false,
    canResume: true,
    cancelAtPeriodEnd: true,
    cancelAt: end,
    nextBillingAt: null,
  };

  it('groups current and historical subscriptions and displays original prices and provider dates', async () => {
    boot(
      () =>
        Response.json({
          items: [
            billing,
            {
              ...billing,
              id: oldMembershipId,
              tierName: 'Historical tier',
              billingInterval: 'YEARLY',
              amountMinor: 17500,
              subscriptionStatus: 'canceled',
              canCancel: false,
              endedAt: end,
            },
          ],
          total: 2,
          page: 0,
          size: 20,
        }),
      '/settings/memberships',
    );
    await screen.findByRole('heading', { name: 'Current memberships' });
    expect(
      screen.getByRole('heading', { name: 'Past memberships' }),
    ).not.toBeNull();
    expect(screen.getByText(/39\.00.*Monthly/)).not.toBeNull();
    expect(screen.getByText(/175\.00.*Yearly/)).not.toBeNull();
    expect(document.querySelector(`time[datetime="${end}"]`)).not.toBeNull();
    expect(screen.getByText(/review your billing history/)).not.toBeNull();
  });

  it('schedules cancellation once and resumes it on the same membership', async () => {
    let release!: () => void;
    const pending = new Promise<void>((resolve) => {
      release = resolve;
    });
    const mutation = vi.fn();
    boot(async (url, init) => {
      if (url.pathname === detail + '/cancel') {
        mutation(init?.method);
        await pending;
        return Response.json(cancellation);
      }
      if (url.pathname === detail + '/resume') return Response.json(billing);
      if (url.pathname.endsWith('/invoices'))
        return Response.json({ items: [], total: 0, page: 0, size: 20 });
      return Response.json(billing);
    }, `/settings/memberships/${membershipId}`);
    fireEvent.click(
      await screen.findByRole('button', { name: 'Cancel membership' }),
    );
    expect(screen.getByRole('dialog').textContent).toContain(
      'Stripe will confirm the effective date',
    );
    const confirm = screen.getByRole('button', {
      name: 'Schedule cancellation',
    });
    fireEvent.click(confirm);
    fireEvent.click(confirm);
    await waitFor(() => expect(mutation).toHaveBeenCalledTimes(1));
    await act(async () => release());
    await screen.findByText('Cancellation effective');
    expect(screen.getByText('Cancellation scheduled')).not.toBeNull();
    expect(screen.queryByText('Next expected bill')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Resume membership' }));
    screen.getByRole('dialog', { name: 'Resume membership?' });
    fireEvent.click(
      screen.getAllByRole('button', { name: 'Resume membership' }).at(-1)!,
    );
    await screen.findByText('Scheduled cancellation removed.');
    expect(screen.getByText('Active membership')).not.toBeNull();
    expect(screen.getByText('Next expected bill')).not.toBeNull();
  });

  it.each([true, false])(
    'rereads an uncertain resume once without replaying it (confirmed: %s)',
    async (confirmed) => {
      const resume = vi.fn();
      boot((url) => {
        if (url.pathname === detail + '/resume') {
          resume();
          return Response.json(
            { code: 'billing_membership_pending' },
            {
              status: 503,
              headers: {
                'Retry-After': '60',
                'Content-Type': 'application/problem+json',
              },
            },
          );
        }
        if (url.pathname.endsWith('/invoices'))
          return Response.json({ items: [], total: 0, page: 0, size: 20 });
        return Response.json(
          confirmed && resume.mock.calls.length ? billing : cancellation,
        );
      }, `/settings/memberships/${membershipId}`);
      fireEvent.click(
        await screen.findByRole('button', { name: 'Resume membership' }),
      );
      fireEvent.click(
        screen.getAllByRole('button', { name: 'Resume membership' }).at(-1)!,
      );
      await screen.findByText(
        confirmed
          ? 'Scheduled cancellation removed.'
          : /Stripe is confirming this change/,
      );
      expect(screen.queryByRole('dialog')).toBeNull();
      expect(
        screen.getByRole<HTMLButtonElement>('button', {
          name: 'Refresh status',
        }).disabled,
      ).toBe(true);
      expect(resume).toHaveBeenCalledOnce();
    },
  );

  it('shows failed invoice and provider retry date and permits hosted payment recovery', async () => {
    const portalUrl =
      'https://billing.stripe.com/p/session?secret=test_fixture';
    boot((url) => {
      if (url.pathname.endsWith('/invoices'))
        return Response.json({
          items: [
            {
              id: oldMembershipId,
              status: 'open',
              paymentState: 'FAILED',
              billingReason: 'subscription_cycle',
              currency: 'PLN',
              amountDueMinor: 3900,
              amountPaidMinor: 0,
              amountRemainingMinor: 3900,
              periodStart: date,
              periodEnd: end,
              nextPaymentAttempt: end,
            },
          ],
          total: 1,
          page: 0,
          size: 20,
        });
      if (url.pathname.endsWith('/portal-session'))
        return Response.json({ url: portalUrl });
      return Response.json({
        ...billing,
        subscriptionStatus: 'past_due',
        latestInvoiceStatus: 'open',
        latestInvoicePaymentState: 'FAILED',
      });
    }, `/settings/memberships/${membershipId}`);
    await screen.findByText('Payment failed');
    expect(screen.getByText('Next payment attempt')).not.toBeNull();
    expect(screen.getByText('Outstanding balance')).not.toBeNull();
    fireEvent.click(
      screen.getByRole('button', { name: 'Manage payment method' }),
    );
    await waitFor(() => expect(redirectToPortal).toHaveBeenCalledOnce());
    expect(redirectToPortal).toHaveBeenCalledWith(new URL(portalUrl));
  });

  it('loads the authorized portal return without initiating a status mutation', async () => {
    const { fetcher } = boot(
      () => Response.json({ items: [], total: 0, page: 0, size: 20 }),
      '/settings/memberships/return',
    );
    expect(
      await screen.findByText('No purchased Sandbox memberships yet.'),
    ).not.toBeNull();
    expect(screen.getByText(/Returned from Stripe/)).not.toBeNull();
    const requests = fetcher.mock.calls.filter(([url]) =>
      url.includes(memberships),
    );
    expect(
      requests.filter(([, options]) => !options?.signal?.aborted),
    ).toHaveLength(1);
    expect(
      requests.every(([, options]) => (options?.method ?? 'GET') === 'GET'),
    ).toBe(true);
  });

  it('restores a signed-out subscriber to the trusted portal return route', async () => {
    const { router, store } = boot(
      () => Response.json({ items: [], total: 0, page: 0, size: 20 }),
      '/settings/memberships/return',
      null,
    );
    await screen.findByRole('heading', { name: 'Sign in' });
    await act(() =>
      store.signIn({ email: viewer.email, password: 'a test passphrase' }),
    );
    await screen.findByRole('heading', { name: 'My memberships' });
    expect(router.state.location.pathname).toBe('/settings/memberships/return');
  });

  it('respects Retry-After on status updates and keeps terminal subscriptions read-only', async () => {
    const refresh = vi.fn();
    boot((url) => {
      if (url.pathname === detail + '/refresh') {
        refresh();
        return Response.json(
          { code: 'subscription_rate_limited' },
          {
            status: 429,
            headers: {
              'Retry-After': '4',
              'Content-Type': 'application/problem+json',
            },
          },
        );
      }
      if (url.pathname.endsWith('/invoices'))
        return Response.json({ items: [], total: 0, page: 0, size: 20 });
      return Response.json({
        ...billing,
        subscriptionStatus: 'canceled',
        canCancel: false,
        endedAt: end,
      });
    }, `/settings/memberships/${membershipId}`);
    const button = await screen.findByRole<HTMLButtonElement>('button', {
      name: 'Refresh status',
    });
    expect(
      screen.queryByRole('button', { name: 'Cancel membership' }),
    ).toBeNull();
    expect(
      screen.queryByRole('button', { name: 'Resume membership' }),
    ).toBeNull();
    fireEvent.click(button);
    await screen.findByText(/Try again after the billing cooldown/);
    expect(button.disabled).toBe(true);
    fireEvent.click(button);
    expect(refresh).toHaveBeenCalledOnce();
  });

  it('chooses manage membership in place of checkout on the creator storefront', async () => {
    boot(
      (url) => {
        if (url.pathname === memberships) {
          expect(url.searchParams.get('creatorSlug')).toBe('creator-fixture');
          expect(url.searchParams.get('blockingOnly')).toBe('true');
          return Response.json({
            items: [cancellation],
            total: 1,
            page: 0,
            size: 1,
          });
        }
        return offered(3900, false);
      },
      '/c/creator-fixture',
      viewer,
      true,
    );
    const manage = await screen.findByRole('link', {
      name: 'Manage membership',
    });
    expect(manage.getAttribute('href')).toBe(
      `/settings/memberships/${membershipId}`,
    );
    expect(screen.getByText('Cancellation scheduled')).not.toBeNull();
    expect(
      screen.queryByText('Membership purchases are not available yet.'),
    ).toBeNull();
    expect(
      screen.queryByRole('button', { name: 'Join membership' }),
    ).toBeNull();
  });

  it('sends a subscriber with a failed payment to recovery even if new purchases are unavailable', async () => {
    boot(
      (url) =>
        url.pathname === memberships
          ? Response.json({
              items: [
                {
                  ...billing,
                  subscriptionStatus: 'past_due',
                  latestInvoicePaymentState: 'FAILED',
                },
              ],
              total: 1,
              page: 0,
              size: 1,
            })
          : offered(3900, false),
      '/c/creator-fixture',
      viewer,
      true,
    );
    const recovery = await screen.findByRole('link', {
      name: 'Resolve payment issue',
    });
    expect(recovery.getAttribute('href')).toBe(
      `/settings/memberships/${membershipId}`,
    );
    expect(
      screen.queryByText('Membership purchases are not available yet.'),
    ).toBeNull();
    expect(
      screen.queryByRole('button', { name: 'Join membership' }),
    ).toBeNull();
  });

  it('labels initial payments and renewals separately', async () => {
    boot(
      () =>
        Response.json({
          items: [
            {
              ...confirmed,
              billingReason: 'subscription_create',
              membershipId,
            },
            {
              ...confirmed,
              id: oldMembershipId,
              billingReason: 'subscription_cycle',
              membershipId,
            },
          ],
          total: 2,
          page: 0,
          size: 20,
        }),
      '/settings/payments',
    );
    expect(await screen.findByText('Initial payment')).not.toBeNull();
    expect(screen.getByText('Renewal')).not.toBeNull();
    expect(
      screen.getAllByRole('link', { name: 'View membership invoices' }),
    ).toHaveLength(2);
  });

  it.each([
    'https://billing.stripe.com.evil.example/p/session?secret=test_fixture',
    'https://billing.stripe.com/p/session?secret=test_fixture&redirect=other',
    'https://billing.stripe.com/p/session?secret=live_fixture',
    'https://billing.stripe.com/p/elsewhere?secret=test_fixture',
    'http://billing.stripe.com/p/session?secret=test_fixture',
  ])('rejects unsafe Billing Portal URL %s', (url) => {
    expect(() => validatePortalLink(url)).toThrow();
  });
});
