const { test, expect } = require('@playwright/test');
const { verifiedAccount, signIn } = require('../fixtures/account.cjs');

const auth = '/api/v1/auth';
const creators = '/api/v1/creators';
const tiers = `${creators}/me/tiers`;
const frontend = 'http://127.0.0.1:3300';
const workspace = '/studio/memberships';

test.use({ actionTimeout: 10_000 });

async function write(request, path, token, data, method = 'POST') {
  const csrf = await request.get(`${auth}/csrf`);
  expect(csrf.ok()).toBe(true);
  const { token: masked } = await csrf.json();
  return request.fetch(path, {
    method,
    headers: { Origin: frontend, Authorization: `Bearer ${token}`, 'X-XSRF-TOKEN': masked },
    data,
  });
}

async function createCreator(page, request, name) {
  const account = await verifiedAccount(page, request, name);
  const token = await signIn(page, account);
  const slug = account.username.replaceAll('_', '-') + '-tiers';
  const onboard = await write(page.request, `${creators}/onboarding`, token, {
    slug,
    displayName: name,
    tagline: 'An isolated creator membership fixture',
    about: 'Verify memberships through the browser and public API.',
    categorySlugs: ['writing'],
    acceptRules: true,
    rulesVersion: 'creator-guidelines-v1',
  });
  expect(onboard.status()).toBe(201);
  const refreshed = page.waitForResponse((response) =>
    new URL(response.url()).pathname === `${auth}/refresh` && response.request().method() === 'POST');
  await page.reload();
  const session = await refreshed;
  expect(session.status()).toBe(200);
  return { slug, token: (await session.json()).accessToken };
}

function monitor(page, errors) {
  page.on('pageerror', (error) => errors.push(error.message));
  page.on('console', (message) => {
    if (message.type() === 'error' && !/Failed to load resource.*401/.test(message.text())) {
      errors.push(message.text());
    }
  });
  page.on('response', (response) => {
    const path = new URL(response.url()).pathname;
    if (response.status() < 400 || (response.status() === 401 && path === `${auth}/refresh`)) return;
    errors.push(`${response.status()} ${path}`);
  });
  page.on('requestfailed', (request) => {
    if (request.failure()?.errorText !== 'net::ERR_ABORTED') {
      errors.push(`${request.failure()?.errorText} ${new URL(request.url()).pathname}`);
    }
  });
}

async function submitAndWait(page, label, route, method, expected = 200) {
  const saved = page.waitForResponse((response) =>
    new URL(response.url()).pathname === route && response.request().method() === method);
  await page.getByRole('button', { name: label, exact: true }).click();
  const response = await saved;
  expect(response.status()).toBe(expected);
  return response.json();
}

async function transition(page, label, route) {
  const saved = page.waitForResponse((response) =>
    new URL(response.url()).pathname === route && response.request().method() === 'POST');
  await page.getByRole('button', { name: label, exact: true }).click();
  await page.getByRole('dialog').getByRole('button', { name: label, exact: true }).click();
  expect((await saved).status()).toBe(200);
}

test('real membership studio, storefront, price history and ownership', async ({ page, browser, request, baseURL }) => {
  test.setTimeout(150_000);
  expect(baseURL).toBe(frontend);
  const errors = [];
  monitor(page, errors);
  const audience = await browser.newContext({ baseURL, colorScheme: 'dark', viewport: { width: 390, height: 844 } });
  try {
    const viewer = await audience.newPage();
    monitor(viewer, errors);
    const owner = await createCreator(page, request, 'Membership Browser Studio');
    let tierId;
    let tierApi;
    const offers = `${creators}/${owner.slug}/tiers`;

    await test.step('Create and price an owned draft in Creator Studio', async () => {
      await page.goto('/studio');
      await page.getByRole('navigation', { name: 'Creator Studio', exact: true })
        .getByRole('link', { name: 'Memberships', exact: true }).click();
      await page.getByRole('link', { name: 'Create tier', exact: true }).click();
      await page.getByLabel('Tier name', { exact: true }).fill('Browser Backstage');
      await page.getByLabel('Description', { exact: true }).fill('Go behind the scenes with these studio notes.');
      await page.getByRole('button', { name: 'Add benefit', exact: true }).click();
      await page.getByLabel('Benefit 1', { exact: true }).fill('Studio notes');
      const created = await submitAndWait(page, 'Create draft', tiers, 'POST', 201);
      tierId = created.id;
      tierApi = `${tiers}/${tierId}`;
      expect(created.status).toBe('DRAFT');
      await page.getByRole('link', { name: 'Manage prices', exact: true }).click();
      await page.getByLabel(/^Currency/).selectOption('USD');
      await page.getByLabel('Monthly price', { exact: true }).fill('10.00');
      const monthly = await submitAndWait(page, 'Set monthly price', `${tierApi}/prices/monthly`, 'PUT');
      expect(monthly.prices).toEqual(expect.arrayContaining([expect.objectContaining({ amountMinor: 1000, currency: 'USD' })]));
      await page.getByLabel('Annual price', { exact: true }).fill('99.00');
      const annual = await submitAndWait(page, 'Set annual price', `${tierApi}/prices/yearly`, 'PUT');
      expect(annual.prices).toEqual(expect.arrayContaining([expect.objectContaining({ amountMinor: 9900, currency: 'USD' })]));
      await page.goto(`${workspace}/${tierId}/preview`);
      await expect(page.getByText('Studio notes', { exact: true })).toBeVisible();
      await page.reload();
      await expect(page.getByText('Studio notes', { exact: true })).toBeVisible();
      expect((await request.get(offers)).status()).toBe(404);
    });

    await test.step('Publish explicitly and render real monthly and annual offers on mobile', async () => {
      await page.goto(`${workspace}/${tierId}`);
      await transition(page, 'Publish tier', `${tierApi}/publish`);
      expect((await request.get(offers)).status()).toBe(404);
      expect((await write(page.request, `${creators}/me/publish`, owner.token)).ok()).toBe(true);
      const guestProbe = viewer.waitForResponse((response) =>
        new URL(response.url()).pathname === `${auth}/refresh` && response.status() === 401);
      await viewer.goto(`/c/${owner.slug}`);
      await (await guestProbe).finished();
      await expect(viewer.getByRole('heading', { name: 'Browser Backstage', exact: true })).toBeVisible();
      await expect(viewer.getByText('Studio notes', { exact: true })).toBeVisible();
      await expect(viewer.getByText(/USD\s+10\.00/).first()).toBeVisible();
      await viewer.getByRole('button', { name: 'Annual', exact: true }).click();
      await expect(viewer.getByText(/USD\s+99\.00/).first()).toBeVisible();
      expect(await viewer.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
      await expect(viewer.locator('html')).toHaveAttribute('data-theme', 'dark');
    });

    await test.step('Replace an offer, withdraw, republish and archive without losing price history', async () => {
      await page.goto(`${workspace}/${tierId}/prices`);
      await page.getByLabel('Monthly price', { exact: true }).fill('15.00');
      const updated = await submitAndWait(page, 'Set monthly price', `${tierApi}/prices/monthly`, 'PUT');
      const monthly = updated.prices.filter((entry) => entry.billingInterval === 'MONTHLY');
      expect(monthly.map((entry) => [entry.amountMinor, entry.versionNumber, Boolean(entry.retiredAt)]))
        .toEqual([[1500, 2, false], [1000, 1, true]]);
      await page.reload();
      await expect(page.getByText(/USD\s+15\.00/).first()).toBeVisible();
      await expect(page.getByText(/USD\s+10\.00/).first()).toBeVisible();
      expect((await (await request.get(offers)).json()).tiers[0].monthlyPrice.amountMinor).toBe(1500);
      await page.goto(`${workspace}/${tierId}`);
      await transition(page, 'Withdraw tier', `${tierApi}/unpublish`);
      expect((await (await request.get(offers)).json()).tiers).toEqual([]);
      await transition(page, 'Publish tier', `${tierApi}/publish`);
      expect((await (await request.get(offers)).json()).tiers).toHaveLength(1);
      await transition(page, 'Archive tier', `${tierApi}/archive`);
      expect((await (await request.get(offers)).json()).tiers).toEqual([]);
      const history = await page.request.get(`${tierApi}/prices`, {
        headers: { Authorization: `Bearer ${owner.token}` },
      });
      expect(history.ok()).toBe(true);
      const { prices } = await history.json();
      expect(prices).toHaveLength(3);
      expect(prices.every((entry) => Boolean(entry.retiredAt))).toBe(true);
    });

    await test.step('Conceal cross-creator access and unpublished storefronts', async () => {
      const other = await createCreator(viewer, request, 'Separate Membership Studio');
      expect((await write(viewer.request, tiers, other.token, {
        name: 'Independent tier', description: 'Separate workspace', benefits: [],
      })).status()).toBe(201);
      expect((await viewer.request.get(tierApi, { headers: { Authorization: `Bearer ${other.token}` } })).status()).toBe(404);
      expect((await write(viewer.request, `${tierApi}/prices/monthly`, other.token, {
        amountMinor: 2500, currency: 'USD', expectedCurrentPriceId: null,
      }, 'PUT')).status()).toBe(404);
      expect((await write(page.request, `${creators}/me/unpublish`, owner.token)).ok()).toBe(true);
      expect((await request.get(offers)).status()).toBe(404);
    });
    expect(errors).toEqual([]);
  } finally {
    await audience.close();
  }
});
