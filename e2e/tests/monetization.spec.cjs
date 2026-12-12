const { test, expect } = require('@playwright/test');
const { createHmac, randomUUID } = require('node:crypto');
const { signIn, verifiedAccount } = require('../fixtures/account.cjs');

const api = '/api/v1';
const monetization = `${api}/creators/me/monetization`;
const webhook = `${api}/webhooks/stripe/connect`;
const studio = '/studio/monetization';
const origin = 'http://127.0.0.1:3300';
const controls = 'http://127.0.0.1:8489';
const controlToken = process.env.CREATORHUB_E2E_STRIPE_CONTROL_TOKEN;
const signingSecret = process.env.STRIPE_CONNECT_WEBHOOK_SECRET;
const checkoutEnabled = process.env.STRIPE_CHECKOUT_ENABLED === 'true';

async function write(request, path, bearer, data) {
  const csrf = await request.get(`${api}/auth/csrf`);
  expect(csrf.ok()).toBe(true);
  const { token } = await csrf.json();
  return request.post(path, {
    headers: { Origin: origin, Authorization: `Bearer ${bearer}`, 'X-XSRF-TOKEN': token },
    data,
  });
}

async function onboard(request, account, bearer) {
  const onboarded = await write(request, `${api}/creators/onboarding`, bearer, {
    slug: account.username.replaceAll('_', '-') + '-stripe',
    displayName: 'Isolated Stripe fixture',
    tagline: 'An isolated test studio',
    about: 'Test creator using the Stripe provider harness.',
    categorySlugs: ['technology'],
    acceptRules: true,
    rulesVersion: 'creator-guidelines-v1',
  });
  expect(onboarded.status()).toBe(201);
}

async function providerState(request, account, state) {
  const changed = await request.post(`${controls}/state/${account}/${state}`, {
    headers: { Authorization: `Bearer ${controlToken}` },
  });
  expect(changed.status()).toBe(204);
}

function providerAccount(link) {
  const segments = new URL(link).pathname.split('/');
  const account = segments.find((segment) => /^acct_Browser[a-z0-9]+$/i.test(segment));
  if (!account) throw new Error('Stripe fixture link did not identify its isolated account');
  return account;
}

async function interceptProvider(context) {
  await context.route('https://connect.stripe.com/**/browser-fixture/**', async (route) => {
    await route.fulfill({
      contentType: 'text/html',
      body: '<!doctype html><title>Isolated provider harness</title><h1>Isolated provider harness</h1>',
    });
  });
}

async function sendEvent(request, account, { id = `evt_${randomUUID().replaceAll('-', '')}`, badSignature = false } = {}) {
  const created = Math.floor(Date.now() / 1000);
  const data = JSON.stringify({
    id, object: 'event', type: 'account.updated', account, livemode: false, created,
    data: { object: { object: 'account', id: account, charges_enabled: false } },
  });
  const digest = createHmac('sha256', signingSecret).update(`${created}.${data}`).digest('hex');
  return request.post(webhook, {
    data,
    headers: {
      'Content-Type': 'application/json',
      'Stripe-Signature': `t=${created},v1=${badSignature ? '0'.repeat(64) : digest}`,
    },
  });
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
    if (response.status() < 400 || (response.status() === 401 && path === `${api}/auth/refresh`)) return;
    errors.push(`${response.status()} ${path}`);
  });
  page.on('requestfailed', (request) => {
    if (request.failure()?.errorText !== 'net::ERR_ABORTED') {
      errors.push(`${request.failure()?.errorText} ${new URL(request.url()).pathname}`);
    }
  });
}

test('real Studio ownership, onboarding, status reconciliation and signed Connect events', async ({
  page, browser, request, baseURL,
}) => {
  test.skip(!controlToken || !signingSecret, 'Start the isolated Stripe browser harness to enable this scenario');
  test.setTimeout(150_000);
  expect(baseURL).toBe(origin);
  const harnessProbe = await request.post(`${controls}/state/acct_BrowserHarnessProbe/onboarding`, {
    headers: { Authorization: `Bearer ${controlToken}` },
  });
  expect(harnessProbe.status()).toBe(404);
  const mobile = await browser.newContext({ baseURL, colorScheme: 'dark', viewport: { width: 390, height: 844 } });
  const errors = [];
  monitor(page, errors);
  await interceptProvider(page.context());
  try {
    const second = await mobile.newPage();
    monitor(second, errors);
    await page.goto(studio);
    await expect(page).toHaveURL(/\/login/);
    const firstIdentity = await verifiedAccount(page, request, 'Stripe Creator One');
    const firstBearer = await signIn(page, firstIdentity);
    expect((await request.get(monetization, { headers: { Authorization: `Bearer ${firstBearer}` } })).status()).toBe(403);
    await onboard(request, firstIdentity, firstBearer);

    await page.goto('/studio');
    await page.getByRole('link', { name: 'Monetization', exact: true }).click();
    await expect(page.getByRole('heading', { name: 'Monetization', exact: true })).toBeVisible();
    await expect(page.getByText('Not connected', { exact: true })).toBeVisible();
    await expect(page.getByText('Stripe Sandbox', { exact: true })).toBeVisible();
    await page.getByLabel('Stripe account country').selectOption('PL');
    await page.getByRole('button', { name: 'Connect with Stripe', exact: true }).click();
    await expect(page.getByRole('heading', { name: 'Isolated provider harness' })).toBeVisible();
    const firstLink = page.url();
    const firstAccount = providerAccount(firstLink);

    await page.goto(`${origin}${studio}/return?account=acct_NotOwned&success=true`);
    await expect(page.getByText('Onboarding required', { exact: true })).toBeVisible();
    await page.reload();
    await expect(page.getByText('Onboarding required', { exact: true })).toBeVisible();
    const safeStatus = await request.get(monetization, { headers: { Authorization: `Bearer ${firstBearer}` } });
    expect(await safeStatus.json()).not.toHaveProperty('stripeAccountId');
    await page.goto(`${origin}${studio}/refresh?returnUrl=https://wrong.example.test`);
    await page.getByRole('button', { name: 'Create a new onboarding link', exact: true }).click();
    await expect(page.getByRole('heading', { name: 'Isolated provider harness' })).toBeVisible();
    expect(page.url()).not.toBe(firstLink);
    expect(providerAccount(page.url())).toBe(firstAccount);

    await providerState(request, firstAccount, 'pending');
    await page.goto(`${origin}${studio}/return`);
    await expect(page.getByText('Verification pending', { exact: true })).toBeVisible();
    await providerState(request, firstAccount, 'payments');
    let update = page.waitForResponse((response) =>
      new URL(response.url()).pathname === `${monetization}/refresh` && response.request().method() === 'POST');
    await page.getByRole('button', { name: 'Refresh status', exact: true }).click();
    const status = await (await update).json();
    expect(status).toMatchObject({ paymentReady: true, payoutReady: false });
    expect(status.checkoutEnabled).toBe(checkoutEnabled);
    expect(status.checkoutAvailable).toBe(checkoutEnabled);

    await providerState(request, firstAccount, 'ready');
    const eventId = `evt_${randomUUID().replaceAll('-', '')}`;
    expect((await sendEvent(request, firstAccount, { id: eventId })).status()).toBe(204);
    await providerState(request, firstAccount, 'restricted');
    expect((await sendEvent(request, firstAccount, { id: eventId })).status()).toBe(204);
    expect((await sendEvent(request, firstAccount, { badSignature: true })).status()).toBe(400);
    expect((await sendEvent(request, 'acct_UnknownBrowserFixture')).status()).toBe(204);
    const returnRefreshes = [];
    page.on('request', (request) => {
      if (new URL(request.url()).pathname === `${monetization}/refresh` && request.method() === 'POST') returnRefreshes.push(request);
    });
    await page.goto(`${origin}${studio}/return`);
    await expect(page.getByText('Ready for future billing', { exact: true })).toBeVisible();
    await expect(page.getByText('Stripe account status updated.', { exact: true })).toBeVisible();
    expect(returnRefreshes).toHaveLength(0);
    const checkoutMessage = checkoutEnabled
      ? 'Ready to accept Sandbox membership purchases.'
      : 'Membership checkout is unavailable.';
    await expect(page.getByText(checkoutMessage, { exact: true })).toBeVisible();

    const secondIdentity = await verifiedAccount(second, request, 'Stripe Creator Two');
    const secondInitialBearer = await signIn(second, secondIdentity);
    await onboard(request, secondIdentity, secondInitialBearer);
    const refreshed = second.waitForResponse((response) =>
      new URL(response.url()).pathname === `${api}/auth/refresh` && response.request().method() === 'POST');
    await second.goto(studio);
    await expect(second.getByText('Not connected', { exact: true })).toBeVisible();
    const refresh = await refreshed;
    expect(refresh.status()).toBe(200);
    const secondBearer = (await refresh.json()).accessToken;
    await expect(second.locator('html')).toHaveAttribute('data-theme', 'dark');
    expect(await second.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
    expect((await write(request, `${monetization}/onboarding-link`, secondBearer, {
      stripeAccountId: firstAccount, returnUrl: 'https://wrong.example.test',
    })).status()).toBe(400);
    expect((await write(request, `${monetization}/onboarding-link`, secondBearer)).status()).toBe(409);
    expect((await write(request, `${monetization}/connect`, secondBearer, { country: 'PL' })).status()).toBe(200);
    const link = await write(request, `${monetization}/onboarding-link`, secondBearer);
    expect(link.status()).toBe(200);
    expect(providerAccount((await link.json()).url)).not.toBe(firstAccount);

    const deactivate = await write(request, `${api}/users/me/deactivate`, secondBearer, {
      currentPassword: secondIdentity.password,
      confirmed: true,
    });
    expect(deactivate.status()).toBe(204);
    expect((await request.get(monetization, { headers: { Authorization: `Bearer ${secondBearer}` } })).status()).toBe(401);
    expect(errors).toEqual([]);
  } finally {
    await mobile.close();
  }
});
