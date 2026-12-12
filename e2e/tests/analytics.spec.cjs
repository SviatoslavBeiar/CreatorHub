const { test, expect } = require('@playwright/test');
const { createHmac, randomUUID } = require('node:crypto');
const { readFile } = require('node:fs/promises');
const { verifiedAccount, signIn } = require('../fixtures/account.cjs');

const origin = process.env.CREATORHUB_E2E_URL ?? 'http://127.0.0.1:3300';
const api = '/api/v1';
const workspace = `${api}/creators/me`;
const overview = `${workspace}/analytics/overview`;
const csv = `${workspace}/analytics/export`;
const checkout = `${api}/billing/checkout/sessions`;
const secret = process.env.STRIPE_PLATFORM_WEBHOOK_SECRET;
const controlToken = process.env.CREATORHUB_E2E_STRIPE_CONTROL_TOKEN;

const fixtureTier = '=Analytics, "Core"';
const privateComment = 'This private discussion text must never appear in analytics.';

function authorization(token) {
  return { Authorization: `Bearer ${token}` };
}

async function write(request, path, token, method = 'POST', data) {
  const csrf = await request.get(`${api}/auth/csrf`);
  expect(csrf.status()).toBe(200);
  return request.fetch(path, { method, data, headers: {
    ...authorization(token), Origin: origin, 'X-XSRF-TOKEN': (await csrf.json()).token,
  } });
}

async function creator(page, unauthed, name) {
  const account = await verifiedAccount(page, unauthed, name);
  const token = await signIn(page, account);
  const slug = account.username.replaceAll('_', '-') + '-analytics';
  const onboarded = await write(page.request, `${api}/creators/onboarding`, token, 'POST', {
    slug, displayName: name, tagline: 'An isolated creator analytics fixture',
    about: 'Verification uses local financial records with a deterministic provider.',
    categorySlugs: ['writing'], acceptRules: true, rulesVersion: 'creator-guidelines-v1',
  });
  expect(onboarded.status()).toBe(201);
  const { id } = await onboarded.json();
  const refreshed = page.waitForResponse((response) =>
    new URL(response.url()).pathname === `${api}/auth/refresh` && response.status() === 200);
  await page.reload();
  const owner = (await (await refreshed).json()).accessToken;
  expect((await write(page.request, `${workspace}/publish`, owner)).status()).toBe(200);
  return { account, token: owner, request: page.request, slug, id };
}

async function connect(owner, unauthed) {
  const path = `${workspace}/monetization`;
  expect((await write(owner.request, `${path}/connect`, owner.token, 'POST', { country: 'PL' })).status()).toBe(200);
  const link = await write(owner.request, `${path}/onboarding-link`, owner.token);
  expect(link.status()).toBe(200);
  const destination = new URL((await link.json()).url).pathname.split('/').find((part) => /^acct_Browser[A-Za-z0-9]+$/.test(part));
  expect(destination).toBeTruthy();
  expect((await unauthed.post(`http://127.0.0.1:8489/state/${destination}/ready`, {
    headers: authorization(controlToken),
  })).status()).toBe(204);
  expect((await write(owner.request, `${path}/refresh`, owner.token)).status()).toBe(200);
}

async function tier(owner, name, currency, amounts) {
  const created = await write(owner.request, `${workspace}/tiers`, owner.token, 'POST', {
    name, description: 'Creator analytics tier fixture',
  });
  expect(created.status()).toBe(201);
  const { id } = await created.json();
  for (const [interval, amountMinor] of Object.entries(amounts)) {
    const saved = await write(owner.request, `${workspace}/tiers/${id}/prices/${interval}`, owner.token, 'PUT', {
      amountMinor, currency, expectedCurrentPriceId: null,
    });
    expect(saved.status()).toBe(200);
  }
  expect((await write(owner.request, `${workspace}/tiers/${id}/publish`, owner.token)).status()).toBe(200);
  return id;
}

async function session(buyer, tierPriceId) {
  const response = await write(buyer.request, checkout, buyer.token, 'POST', { tierPriceId });
  expect(response.status()).toBe(200);
  const result = await response.json();
  const stripeSession = 'cs_test_' + result.id.replaceAll('-', '');
  expect(new URL(result.url).pathname).toBe(`/c/pay/${stripeSession}`);
  return result;
}

async function deliver(unauthed, type, object) {
  const created = Math.floor(Date.now() / 1000);
  const data = JSON.stringify({
    id: 'evt_' + randomUUID().replaceAll('-', ''), object: 'event', livemode: false, created, type,
    data: { object },
  });
  const signature = createHmac('sha256', secret).update(`${created}.${data}`).digest('hex');
  for (let delivery = 0; delivery < 2; delivery++) {
    const response = await unauthed.post(`${api}/webhooks/stripe/platform`, { data, headers: {
      'Content-Type': 'application/json', 'Stripe-Signature': `t=${created},v1=${signature}`,
    } });
    expect(response.status()).toBe(204);
  }
}

function invoice(purchase, renewal) {
  const key = purchase.id.replaceAll('-', '');
  return {
    object: 'invoice', id: `in_${renewal ? 'renewal' : ''}${key}`,
    billing_reason: renewal ? 'subscription_cycle' : 'subscription_create',
    parent: { subscription_details: { subscription: `sub_${key}`, metadata: { creatorhub_checkout_id: purchase.id } } },
  };
}

async function pay(unauthed, purchase) {
  const key = purchase.id.replaceAll('-', '');
  await deliver(unauthed, 'checkout.session.completed', {
    object: 'checkout.session', id: `cs_test_${key}`, subscription: `sub_${key}`,
    client_reference_id: purchase.id, metadata: { creatorhub_checkout_id: purchase.id },
  });
  await deliver(unauthed, 'invoice.paid', invoice(purchase, false));
}

async function analytics(owner, params = {}) {
  const response = await owner.request.get(overview, { headers: authorization(owner.token), params });
  expect(response.status()).toBe(200);
  expect(response.headers()['cache-control']).toContain('no-store');
  return response.json();
}

async function offers(owner, unauthed) {
  const response = await unauthed.get(`${api}/creators/${owner.slug}/tiers`);
  expect(response.status()).toBe(200);
  return (await response.json()).tiers;
}

test('creator analytics uses verified payments, isolates owners and exports safe CSV', async ({ browser, page, request }) => {
  test.skip(!secret || !controlToken || origin !== 'http://127.0.0.1:3300', 'Start the isolated Stripe checkout harness');
  test.setTimeout(240_000);
  const contexts = [];
  async function otherPage(options = {}) {
    const context = await browser.newContext({ baseURL: origin, ...options });
    contexts.push(context);
    return context.newPage();
  }
  async function subscriber(name) {
    const tab = await otherPage();
    const account = await verifiedAccount(tab, request, name);
    return { token: await signIn(tab, account), request: tab.request };
  }

  const errors = [];
  function monitor(tab) {
    tab.on('pageerror', (error) => errors.push(error.message));
    tab.on('response', (response) => {
      if (response.status() >= 500) errors.push(`${response.status()} ${new URL(response.url()).pathname}`);
    });
  }

  try {
    const mobile = await otherPage({ colorScheme: 'dark', viewport: { width: 390, height: 844 } });
    monitor(page);
    monitor(mobile);
    const first = await creator(page, request, 'Analytics PLN Creator');
    const second = await creator(mobile, request, 'Analytics USD Creator');
    await mobile.goto('/studio/analytics');
    await expect(mobile.getByRole('heading', { name: 'Creator analytics', exact: true })).toBeVisible();
    await expect(mobile.getByText('No membership tiers yet.', { exact: true })).toBeVisible();
    await connect(first, request);
    await connect(second, request);
    const coreId = await tier(first, fixtureTier, 'PLN', { monthly: 2000, yearly: 20000 });
    const clockId = await tier(first, 'Analytics Test Clock', 'PLN', { monthly: 1717 });
    const renewalId = await tier(first, 'Analytics renewal', 'PLN', { monthly: 3500 });
    const usdId = await tier(second, 'Analytics USD tier', 'USD', { monthly: 1000 });
    const plnOffers = await offers(first, request);
    const pln = plnOffers.find((offer) => offer.id === coreId);
    const usd = (await offers(second, request)).find((offer) => offer.id === usdId);
    expect(pln.monthlyPrice.checkoutAvailable).toBe(true);
    expect(pln.yearlyPrice.checkoutAvailable).toBe(true);
    expect(usd.monthlyPrice.checkoutAvailable).toBe(true);

    const monthly = await subscriber('Analytics monthly buyer');
    const yearly = await subscriber('Analytics annual buyer');
    const clock = await subscriber('Analytics simulated buyer');
    const renewer = await subscriber('Analytics renewal buyer');
    const dollar = await subscriber('Analytics USD buyer');
    expect((await request.get(overview)).status()).toBe(401);
    expect((await monthly.request.get(overview, { headers: authorization(monthly.token) })).status()).toBe(403);
    expect((await monthly.request.get(csv, { headers: authorization(monthly.token) })).status()).toBe(403);

    const monthlyPurchase = await session(monthly, pln.monthlyPrice.tierPriceId);
    const yearlyPurchase = await session(yearly, pln.yearlyPrice.tierPriceId);
    const dollarPurchase = await session(dollar, usd.monthlyPrice.tierPriceId);
    expect((await analytics(second)).revenue).toMatchObject([{ currency: 'USD', grossMinor: '0', payments: 0 }]);
    await pay(request, monthlyPurchase);
    await pay(request, yearlyPurchase);
    expect((await write(monthly.request, `${api}/creators/${first.slug}/follow`, monthly.token, 'PUT')).status()).toBe(204);

    const baseline = await analytics(first);
    expect(baseline.revenue).toMatchObject([{
      currency: 'PLN', grossMinor: '22000', platformFeesMinor: '2200', afterPlatformFeesMinor: '19800', payments: 2,
      recurring: { activeMembers: 2, mrrMinor: '3667', arrMinor: '44000', arpuMinor: '1833' },
    }]);
    expect(baseline.members).toMatchObject({ active: 2, monthly: 1, yearly: 1, newPaidMembers: 2 });
    expect(baseline.audience).toMatchObject({ followers: 1, paidFollowers: 1, uniqueCurrentAudience: 2 });
    expect(baseline.tiers.find((value) => value.id === coreId)).toMatchObject({ activeMembers: 2, monthlyMembers: 1, yearlyMembers: 1 });

    const simulated = await session(clock, plnOffers.find((offer) => offer.id === clockId).monthlyPrice.tierPriceId);
    await pay(request, simulated);
    const confirmedClock = await clock.request.get(`${checkout}/${simulated.id}`, { headers: authorization(clock.token) });
    expect(confirmedClock.status()).toBe(200);
    expect((await confirmedClock.json()).status).toBe('PAYMENT_CONFIRMED');
    expect((await analytics(first)).revenue).toMatchObject([{ currency: 'PLN', grossMinor: '22000', payments: 2 }]);
    await pay(request, dollarPurchase);
    expect((await analytics(second, { creatorId: first.id })).revenue).toMatchObject([{ currency: 'USD', grossMinor: '1000', payments: 1 }]);
    expect((await analytics(second)).tiers.map((value) => value.id)).toEqual([usdId]);

    const renewalPurchase = await session(renewer, plnOffers.find((offer) => offer.id === renewalId).monthlyPrice.tierPriceId);
    await pay(request, renewalPurchase);
    await deliver(request, 'invoice.payment_failed', invoice(renewalPurchase, true));
    expect((await analytics(first)).revenue).toMatchObject([{ currency: 'PLN', grossMinor: '25500', payments: 3, renewals: 0 }]);
    await deliver(request, 'invoice.paid', invoice(renewalPurchase, true));
    expect((await analytics(first)).revenue).toMatchObject([{
      currency: 'PLN', grossMinor: '29000', platformFeesMinor: '2900', payments: 4, renewals: 1,
      recurring: { mrrMinor: '7167', arrMinor: '86000' },
    }]);

    const old = await analytics(first, { start: '2020-03-29', end: '2020-03-29', timezone: 'Europe/Warsaw' });
    expect(old.range).toMatchObject({ start: '2020-03-28T23:00:00Z', endExclusive: '2020-03-29T22:00:00Z' });
    expect(old.revenue[0]).toMatchObject({ grossMinor: '0', recurring: { mrrMinor: '7167', arrMinor: '86000' } });
    expect((await first.request.get(overview, { headers: authorization(first.token), params: { days: 31 } })).status()).toBe(400);
    expect((await write(first.request, `${workspace}/tiers/${coreId}/archive`, first.token)).status()).toBe(200);
    const archived = (await analytics(first)).tiers.find((value) => value.id === coreId);
    expect(archived).toMatchObject({ status: 'ARCHIVED', activeMembers: 2, revenue: [{ currency: 'PLN', grossMinor: '22000', mrrMinor: '3667' }] });

    const post = await write(first.request, `${workspace}/posts`, first.token, 'POST', {
      title: 'Analytics interaction fixture', audience: 'PUBLIC',
      content: [{ type: 'paragraph', spans: [{ text: 'Post content is not analytics data.' }] }],
    });
    expect(post.status()).toBe(201);
    const { id, version } = await post.json();
    expect((await write(first.request, `${workspace}/posts/${id}/publish?version=${version}`, first.token)).status()).toBe(200);
    expect((await write(monthly.request, `${api}/posts/${id}/like`, monthly.token, 'PUT')).status()).toBe(204);
    expect((await write(monthly.request, `${api}/posts/${id}/bookmark`, monthly.token, 'PUT')).status()).toBe(204);
    const comment = randomUUID();
    expect((await write(monthly.request, `${api}/posts/${id}/comments`, monthly.token, 'POST', { id: comment, body: privateComment })).status()).toBe(201);
    expect((await write(first.request, `${api}/posts/${id}/comments`, first.token, 'POST', {
      id: randomUUID(), parentId: comment, body: 'Reply content excluded from analytics.',
    })).status()).toBe(201);
    const engagement = await analytics(first);
    expect(engagement.content).toMatchObject({ publishedPosts: 1, likes: 1, comments: 1, replies: 1 });
    expect(engagement.content.topPosts[0]).toMatchObject({ id, likes: 1, comments: 1, replies: 1 });
    expect(JSON.stringify(engagement)).not.toMatch(/private discussion text|@example\.test|stripe_customer|bookmark/i);
    expect((await write(monthly.request, `${api}/posts/${id}/like`, monthly.token, 'DELETE')).status()).toBe(204);
    expect((await write(first.request, `${workspace}/posts/${id}/comments/${comment}/hide`, first.token)).status()).toBe(204);
    expect((await analytics(first)).content).toMatchObject({ likes: 0, comments: 0, replies: 0 });

    const exported = await first.request.get(csv, { headers: authorization(first.token), params: { report: 'tiers' } });
    expect(exported.status()).toBe(200);
    expect(exported.headers()['content-type']).toContain('text/csv');
    expect(exported.headers()['cache-control']).toContain('no-store');
    expect(await exported.text()).toContain(`"'=Analytics, ""Core"""`);
    const foreign = await second.request.get(csv, { headers: authorization(second.token), params: { report: 'tiers', creatorId: first.id } });
    expect(foreign.status()).toBe(200);
    expect(await foreign.text()).not.toContain('Analytics renewal');

    await page.goto('/studio');
    await page.getByRole('navigation', { name: 'Creator Studio', exact: true }).getByRole('link', { name: 'Analytics', exact: true }).click();
    await expect(page.getByRole('heading', { name: 'Creator analytics', exact: true })).toBeVisible();
    await expect(page.getByRole('figure', { name: 'Revenue trend (PLN)', exact: true })).toBeVisible();
    await expect(page.getByRole('figure', { name: 'Membership tier distribution', exact: true })).toBeVisible();
    const range = page.getByRole('combobox', { name: 'Date range', exact: true });
    await range.selectOption('custom');
    await page.getByLabel('Start date', { exact: true }).fill('2020-03-29');
    await page.getByLabel('End date', { exact: true }).fill('2020-03-29');
    const applied = page.waitForResponse((response) => {
      const url = new URL(response.url());
      return url.pathname === overview && url.searchParams.get('start') === '2020-03-29';
    });
    await page.getByRole('button', { name: 'Apply filters', exact: true }).click();
    expect((await applied).status()).toBe(200);
    const downloaded = page.waitForEvent('download');
    await page.getByRole('button', { name: 'Download CSV', exact: true }).click();
    const file = await downloaded;
    expect(file.suggestedFilename()).toBe('creator-analytics-revenue.csv');
    expect((await readFile(await file.path(), 'utf8')).length).toBeGreaterThan(0);

    await mobile.goto('/studio/analytics');
    await expect(mobile.getByRole('figure', { name: 'Revenue trend (USD)', exact: true })).toBeVisible();
    await mobile.getByRole('combobox', { name: 'Currency', exact: true }).selectOption('USD');
    const filtered = mobile.waitForResponse((response) => {
      const url = new URL(response.url());
      return url.pathname === overview && url.searchParams.get('currency') === 'USD';
    });
    await mobile.getByRole('button', { name: 'Apply filters', exact: true }).click();
    expect((await filtered).status()).toBe(200);
    await expect(mobile.locator('html')).toHaveAttribute('data-theme', 'dark');
    expect(await mobile.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);

    await page.getByRole('button', { name: 'Account menu' }).click();
    await page.getByRole('button', { name: 'Sign out', exact: true }).click();
    await expect(page).toHaveURL(/\/login$/);
    await signIn(page, second.account);
    await page.goto('/studio/analytics');
    await expect(page.getByRole('figure', { name: 'Revenue trend (USD)', exact: true })).toBeVisible();
    await expect(page.getByRole('figure', { name: 'Revenue trend (PLN)', exact: true })).toHaveCount(0);
    expect(errors).toEqual([]);
  } finally {
    await Promise.all(contexts.map((context) => context.close()));
  }
});
