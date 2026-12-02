// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { routes } from '@/app/router';
import type { Account } from '@/features/auth/auth-api';
import { AuthProvider } from '@/features/auth/auth-provider';
import { createAuthStore } from '@/features/auth/auth-store';

import {
  offer,
  type Price,
  type PublicTier,
  type Tier,
} from './membership-api';
import { MembershipCards } from './membership-ui';
import { amountInput, parseMinorAmount } from './money';

const studio = '/studio/memberships';
const api = '/api/v1/creators';
const workspace = `${api}/me/tiers`;
const when = '2026-01-15T10:00:00Z';
const identity: Account = {
  id: '00cd3a74-2f65-45db-b290-c8418cd9d25a',
  email: 'member@example.test',
  username: 'test_member',
  displayName: 'Test Member',
  roles: ['USER', 'CREATOR'],
  accountStatus: 'ACTIVE',
  emailVerified: true,
  createdAt: when,
};
const creator = {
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
const tier: Tier = {
  id: '2403cf39-0179-49d5-9913-25046fab322a',
  name: 'Studio backers',
  description: 'Community notes and project updates.',
  benefits: ['Updates'],
  monthlyPrice: null,
  yearlyPrice: null,
  annualSavingsPercent: null,
  sortOrder: 0,
  status: 'DRAFT',
  firstPublishedAt: null,
  archivedAt: null,
  readiness: ['Add a current monthly or annual offer.'],
};
const monthly: Price = {
  id: '5929e600-eb55-418b-82b5-7960588afadb',
  amountMinor: 1250,
  currency: 'USD',
  billingInterval: 'MONTHLY',
  versionNumber: 1,
  createdAt: when,
  retiredAt: null,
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
  user: Account,
  endpoint: (url: URL, init?: RequestInit) => Response,
) {
  const fetcher = vi.fn(async (input: string, init?: RequestInit) => {
    const url = new URL(input, 'http://127.0.0.1:3000');
    if (url.pathname === '/api/v1/auth/csrf')
      return Response.json({ token: 'test-csrf' });
    if (url.pathname === '/api/v1/auth/refresh')
      return Response.json({
        accessToken: 'test-bearer',
        expiresIn: 900,
        user,
      });
    if (url.pathname === '/api/v1/auth/me') return Response.json(user);
    if (url.pathname === `${api}/me`) return Response.json(creator);
    return endpoint(url, init);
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
  return { client, fetcher };
}

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe('creator membership workspace', () => {
  it('does not request private tiers for an ordinary account', async () => {
    const { fetcher } = boot(studio, { ...identity, roles: ['USER'] }, () =>
      problem(403, 'access_denied'),
    );
    await screen.findByText(
      'Set up your creator page to open the studio.',
      {},
      { timeout: 5000 },
    );
    expect(fetcher.mock.calls.some(([url]) => url.includes(workspace))).toBe(
      false,
    );
  });

  it('renders the empty workspace, scoped to the signed-in account', async () => {
    const { client } = boot(studio, identity, (url) =>
      url.pathname === workspace
        ? Response.json({
            currency: null,
            maxAmountMinor: 100000000,
            tiers: [],
          })
        : problem(404, 'not_found'),
    );
    await screen.findByRole(
      'heading',
      { name: 'No membership tiers yet' },
      { timeout: 5000 },
    );
    expect(
      screen.getByRole('link', { name: 'Create tier' }).getAttribute('href'),
    ).toBe(`${studio}/new`);
    expect(
      client.getQueryData(['membership', 'workspace', identity.id, 'list']),
    ).toBeDefined();
    expect(client.getQueryData(['membership', 'workspace', 'list'])).toBe(
      undefined,
    );
  });

  it('validates and saves a draft with ordered benefits', async () => {
    const { fetcher } = boot(`${studio}/new`, identity, (url, init) => {
      if (url.pathname === workspace && init?.method === 'POST')
        return Response.json(tier, { status: 201 });
      return problem(404, 'not_found');
    });
    fireEvent.change(await screen.findByLabelText('Tier name'), {
      target: { value: tier.name },
    });
    fireEvent.change(screen.getByLabelText('Description'), {
      target: { value: tier.description },
    });
    const add = screen.getByRole('button', { name: 'Add benefit' });
    fireEvent.click(add);
    fireEvent.click(add);
    fireEvent.change(screen.getByLabelText('Benefit 1'), {
      target: { value: 'Notes' },
    });
    const create = screen.getByRole('button', { name: 'Create draft' });
    fireEvent.click(create);
    await screen.findByText(/Enter 1 to 200 characters/);
    expect(fetcher.mock.calls.some(([url]) => url.endsWith(workspace))).toBe(
      false,
    );
    fireEvent.change(screen.getByLabelText('Benefit 2'), {
      target: { value: 'Updates' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Move benefit 2 up' }));
    fireEvent.click(create);
    await screen.findByText('Membership draft created.');
    const write = fetcher.mock.calls.find(([url]) => url.endsWith(workspace));
    expect(write?.[1]?.method).toBe('POST');
    expect(write?.[1]?.body).toBe(
      JSON.stringify({
        name: tier.name,
        description: tier.description,
        benefits: ['Updates', 'Notes'],
      }),
    );
    expect(new Headers(write?.[1]?.headers).get('X-XSRF-TOKEN')).toBe(
      'test-csrf',
    );
  });

  it('renders the private preview and conceals a foreign tier', async () => {
    boot(`${studio}/${tier.id}/preview`, identity, (url) =>
      url.pathname === `${workspace}/${tier.id}`
        ? Response.json({ ...tier, monthlyPrice: monthly })
        : problem(404, 'not_found'),
    );
    await screen.findByRole('heading', { name: tier.name });
    expect(screen.getByText('Updates')).toBeDefined();
    cleanup();
    boot(`${studio}/${tier.id}`, identity, () =>
      problem(404, 'tier_not_found'),
    );
    await screen.findByText('This membership is unavailable.');
    expect(screen.queryByRole('button', { name: 'Publish tier' })).toBeNull();
  });

  it('renders retired prices while protecting the final published offer', async () => {
    const published = { ...tier, status: 'PUBLISHED', monthlyPrice: monthly };
    boot(`${studio}/${tier.id}/prices`, identity, (url) => {
      if (url.pathname === `${workspace}/${tier.id}`)
        return Response.json(published);
      return Response.json({
        currency: 'USD',
        maxAmountMinor: 100000000,
        prices: [
          monthly,
          {
            ...monthly,
            id: '7019a566-635b-44b9-9b2b-84fd0a3ed559',
            amountMinor: 850,
            retiredAt: when,
          },
        ],
      });
    });
    await screen.findByRole('heading', { name: 'Price history' });
    expect(screen.getByRole('cell', { name: 'Retired' })).toBeDefined();
    expect(
      screen.getByRole<HTMLButtonElement>('button', {
        name: 'Retire monthly price',
      }).disabled,
    ).toBe(true);
    expect(
      screen.getByText(
        'Withdraw this tier before retiring its final current offer.',
      ),
    ).toBeDefined();
  });
});

describe('membership presentation and money', () => {
  it('toggles real intervals and shows savings and missing offers accurately', () => {
    const tiers: PublicTier[] = [
      {
        ...tier,
        monthlyPrice: monthly,
        yearlyPrice: {
          ...monthly,
          billingInterval: 'YEARLY',
          amountMinor: 9900,
        },
        annualSavingsPercent: 34,
      },
      {
        ...tier,
        id: 'second-tier',
        name: 'Monthly updates',
        monthlyPrice: monthly,
      },
    ];
    render(<MembershipCards tiers={tiers} />);
    expect(screen.getAllByText('per month')).toHaveLength(2);
    expect(screen.queryByText(/Save 34%/)).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Annual' }));
    expect(screen.getByText('per year')).toBeDefined();
    expect(screen.getByText('Save 34% versus monthly')).toBeDefined();
    expect(screen.getByText('Annual pricing is unavailable.')).toBeDefined();
  });

  it('converts amount inputs exactly and enforces precision and limits', () => {
    const max = 100000000;
    expect(parseMinorAmount(' 15.99 ', max)).toBe(1599);
    expect(parseMinorAmount('29,01', max)).toBe(2901);
    expect(parseMinorAmount('0.01', max)).toBe(1);
    expect(parseMinorAmount('1000000.00', max)).toBe(max);
    for (const invalid of [
      '0',
      '-1',
      '+1',
      '1e3',
      '1.009',
      '1000000.01',
      '9007199254740991',
    ])
      expect(parseMinorAmount(invalid, max)).toBeUndefined();
    expect(amountInput(1)).toBe('0.01');
    expect(amountInput(1599)).toBe('15.99');
  });

  it('sends an exact minor-unit integer and observed version for replacement', async () => {
    const fetcher = vi.fn<
      (input: string, init?: RequestInit) => Promise<Response>
    >(async (input) =>
      input.endsWith('/csrf')
        ? Response.json({ token: 'test-csrf' })
        : Response.json({
            currency: 'USD',
            maxAmountMinor: 100000000,
            prices: [monthly],
          }),
    );
    vi.stubGlobal('fetch', fetcher);
    const minor = parseMinorAmount('12.50', 100000000);
    expect(minor).toBe(1250);
    await offer('test-bearer', tier.id, 'MONTHLY', {
      amountMinor: minor ?? 0,
      currency: 'USD',
      expectedCurrentPriceId: monthly.id,
    });
    const request = fetcher.mock.calls.at(-1);
    expect(request?.[0]).toBe(`${workspace}/${tier.id}/prices/monthly`);
    expect(request?.[1]?.method).toBe('PUT');
    expect(new Headers(request?.[1]?.headers).get('Authorization')).toBe(
      'Bearer test-bearer',
    );
    expect(request?.[1]?.body).toBe(
      JSON.stringify({
        amountMinor: 1250,
        currency: 'USD',
        expectedCurrentPriceId: monthly.id,
      }),
    );
  });
});
