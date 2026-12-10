const { test, expect } = require('@playwright/test');
const { createHmac, randomUUID } = require('node:crypto');
const { signIn, verifiedAccount } = require('../fixtures/account.cjs');

const origin = 'http://127.0.0.1:3300';
const api = '/api/v1';
const tiers = api + '/creators/me/tiers';
const monetization = api + '/creators/me/monetization';
const checkouts = api + '/billing/checkout/sessions';
const secret = process.env.STRIPE_PLATFORM_WEBHOOK_SECRET;

async function write(request, path, token, data, method = 'POST') {
  const csrf = await request.get(api + '/auth/csrf');
  expect(csrf.ok()).toBe(true);
  return request.fetch(path, {
    method,
    headers: { Origin: origin, Authorization: 'Bearer ' + token, 'X-XSRF-TOKEN': (await csrf.json()).token },
    data,
  });
}

async function confirmPayment(request, session, id) {
  const created = Math.floor(Date.now() / 1000);
  const data = JSON.stringify({
    id: 'evt_' + randomUUID().replaceAll('-', ''),
    object: 'event',
    livemode: false,
    created,
    type: 'checkout.session.completed',
    data: { object: {
      object: 'checkout.session',
      id: session,
      subscription: 'sub_' + id.replaceAll('-', ''),
      client_reference_id: id,
      metadata: { creatorhub_checkout_id: id },
    } },
  });
  const digest = createHmac('sha256', secret).update(created + '.' + data).digest('hex');
  for (let delivery = 0; delivery < 2; delivery++) {
    const response = await request.post(api + '/webhooks/stripe/platform', {
      data,
      headers: { 'Content-Type': 'application/json', 'Stripe-Signature': `t=${created},v1=${digest}` },
    });
    expect(response.status()).toBe(204);
  }
}

test('recurring Sandbox offers, hosted redirect, payment history and checkout cancellation', async ({ page, browser, request }) => {
  test.skip(!secret, 'Start the isolated Stripe checkout harness');
  test.setTimeout(150_000);
  const creator = await verifiedAccount(page, request, 'Checkout Browser Creator');
  const firstToken = await signIn(page, creator);
  const slug = creator.username.replaceAll('_', '-') + '-billing';
  expect((await write(page.request, api + '/creators/onboarding', firstToken, {
    slug, displayName: 'Checkout Browser Creator', tagline: 'An isolated checkout fixture',
    about: 'Verify billing without sending Stripe any real data.',
    categorySlugs: ['technology'], acceptRules: true, rulesVersion: 'creator-guidelines-v1',
  })).status()).toBe(201);
  const refreshed = page.waitForResponse((response) =>
    new URL(response.url()).pathname === api + '/auth/refresh' && response.status() === 200);
  await page.reload();
  const owner = (await (await refreshed).json()).accessToken;
  expect((await write(page.request, api + '/creators/me/publish', owner)).ok()).toBe(true);
  expect((await write(page.request, monetization + '/connect', owner, { country: 'PL' })).ok()).toBe(true);
  const link = await write(page.request, monetization + '/onboarding-link', owner);
  expect(link.ok()).toBe(true);
  const destination = new URL((await link.json()).url).pathname.split('/').find((part) => part.startsWith('acct_Browser'));
  expect(destination).toBeTruthy();
  const readiness = await request.post('http://127.0.0.1:8489/state/' + destination + '/ready', {
    headers: { Authorization: 'Bearer ' + process.env.CREATORHUB_E2E_STRIPE_CONTROL_TOKEN },
  });
  expect(readiness.status()).toBe(204);
  expect((await write(page.request, monetization + '/refresh', owner)).ok()).toBe(true);
  await page.goto('/studio/memberships/new');
  await page.getByLabel('Tier name', { exact: true }).fill('Checkout Browser Tier');
  await page.getByLabel('Description', { exact: true }).fill('Sandbox browser fixture');
  const created = page.waitForResponse((response) =>
    new URL(response.url()).pathname === tiers && response.request().method() === 'POST');
  await page.getByRole('button', { name: 'Create draft', exact: true }).click();
  const draft = await created;
  expect(draft.status()).toBe(201);
  const tier = (await draft.json()).id;
  await page.getByRole('link', { name: 'Manage prices', exact: true }).click();
  await page.getByLabel(/^Currency/).selectOption('PLN');
  for (const [interval, label, amount] of [['monthly', 'monthly', '20.00'], ['yearly', 'annual', '200.00']]) {
    const saved = page.waitForResponse((response) =>
      new URL(response.url()).pathname === tiers + '/' + tier + '/prices/' + interval && response.request().method() === 'PUT');
    await page.getByLabel(label[0].toUpperCase() + label.slice(1) + ' price', { exact: true }).fill(amount);
    await page.getByRole('button', { name: 'Set ' + label + ' price', exact: true }).click();
    expect((await saved).ok()).toBe(true);
  }
  await page.goto('/studio/memberships/' + tier);
  await page.getByRole('button', { name: 'Publish tier', exact: true }).click();
  const published = page.waitForResponse((response) =>
    new URL(response.url()).pathname === tiers + '/' + tier + '/publish' && response.request().method() === 'POST');
  await page.getByRole('dialog').getByRole('button', { name: 'Publish tier', exact: true }).click();
  expect((await published).ok()).toBe(true);

  const monthly = await browser.newContext({ baseURL: origin });
  const annual = await browser.newContext({ baseURL: origin, colorScheme: 'dark', viewport: { width: 390, height: 844 } });
  try {
    for (const [context, interval, amountMinor] of [[monthly, 'Monthly', 2000], [annual, 'Annual', 20000]]) {
      await context.route('https://checkout.stripe.com/c/pay/cs_test_*', (route) =>
        route.fulfill({ contentType: 'text/html', body: '<title>Hosted Checkout fixture</title><h1>Hosted Checkout fixture</h1>' }));
      const subscriber = await context.newPage();
      const errors = [];
      subscriber.on('pageerror', (error) => errors.push(error.message));
      subscriber.on('response', (response) => {
        const path = new URL(response.url()).pathname;
        if (response.status() >= 400 && !(response.status() === 401 && path === api + '/auth/refresh')) {
          errors.push(response.status() + ' ' + path);
        }
      });
      const account = await verifiedAccount(subscriber, request, 'Checkout ' + interval + ' Subscriber');
      await signIn(subscriber, account);
      await subscriber.goto('/c/' + slug);
      await subscriber.getByRole('button', { name: interval, exact: true }).click();
      await subscriber.getByRole('button', { name: 'Join membership', exact: true }).click();
      const dialog = subscriber.getByRole('dialog', { name: 'Confirm Sandbox membership' });
      await expect(dialog).toBeVisible();
      let checkout;
      await subscriber.route(origin + checkouts, async (route) => {
        const upstream = await route.fetch();
        expect(upstream.status()).toBe(200);
        checkout = await upstream.json();
        await route.fulfill({ response: upstream });
      }, { times: 1 });
      await dialog.getByRole('button', { name: 'Continue to Stripe Checkout', exact: true }).click();
      await expect(subscriber.getByRole('heading', { name: 'Hosted Checkout fixture' })).toBeVisible();
      expect(checkout?.amountMinor).toBe(amountMinor);
      const session = new URL(subscriber.url()).pathname.split('/').at(-1);
      if (interval === 'Monthly') {
        await subscriber.goto('/checkout/success?checkoutId=' + checkout.id);
        await expect(subscriber.getByText('Payment confirmed', { exact: true })).toHaveCount(0);
        await confirmPayment(request, session, checkout.id);
        await expect(subscriber.getByText('Payment confirmed', { exact: true })).toBeVisible();
        await subscriber.getByRole('region', { name: 'Checkout status' })
          .getByRole('link', { name: 'Payment history', exact: true }).click();
        await expect(subscriber.getByRole('heading', { name: 'Checkout Browser Tier', exact: true })).toBeVisible();
        await subscriber.goto('/settings/memberships');
        await expect(subscriber.getByRole('heading', { name: 'Checkout Browser Tier', exact: true })).toBeVisible();
        const membershipLink = subscriber.getByRole('link', { name: 'Manage membership', exact: true });
        const membershipPath = await membershipLink.getAttribute('href');
        const details = origin + api + '/users/me/memberships/' + membershipPath.split('/').at(-1);
        let resumeRequests = 0;
        await subscriber.route(details, async (route) => {
          const response = await route.fetch();
          expect(response.status()).toBe(200);
          const actual = await response.json();
          await route.fulfill({ json: {
            ...actual, syncStatus: 'SYNCED', cancelAtPeriodEnd: resumeRequests === 0,
            canCancel: resumeRequests > 0, canResume: resumeRequests === 0,
          } });
        });
        await subscriber.route(details + '/resume', async (route) => {
          expect(route.request().method()).toBe('POST');
          resumeRequests++;
          await route.fulfill({ status: 503, headers: { 'Retry-After': '60' },
            contentType: 'application/problem+json', body: JSON.stringify({ code: 'billing_membership_pending' }) });
        });
        await membershipLink.click();
        await expect(subscriber.getByRole('heading', { name: 'Invoice history' })).toBeVisible();
        await subscriber.getByRole('button', { name: 'Resume membership', exact: true }).click();
        await subscriber.getByRole('dialog').getByRole('button', { name: 'Resume membership', exact: true }).click();
        await expect(subscriber.getByText('Scheduled cancellation removed.', { exact: true })).toBeVisible();
        await expect(subscriber.getByRole('button', { name: 'Refresh status', exact: true })).toBeDisabled();
        expect(resumeRequests).toBe(1);
        expect(errors).toContain('503 ' + new URL(details + '/resume').pathname);
        errors.splice(errors.indexOf('503 ' + new URL(details + '/resume').pathname), 1);
      } else {
        const callback = '/checkout/cancel?checkoutId=' + checkout.id;
        await subscriber.goto(callback);
        await subscriber.getByRole('button', { name: 'Resume checkout', exact: true }).click();
        await expect(subscriber.getByRole('heading', { name: 'Hosted Checkout fixture' })).toBeVisible();
        expect(new URL(subscriber.url()).pathname.split('/').at(-1)).toBe(session);
        await subscriber.goto(callback);
        await subscriber.getByRole('button', { name: 'Expire checkout', exact: true }).click();
        await subscriber.getByRole('dialog').getByRole('button', { name: 'Expire checkout', exact: true }).click();
        await expect(subscriber.getByText('Checkout expired', { exact: true })).toBeVisible();
      }
      expect(errors).toEqual([]);
    }
  } finally {
    await monthly.close();
    await annual.close();
  }
});
