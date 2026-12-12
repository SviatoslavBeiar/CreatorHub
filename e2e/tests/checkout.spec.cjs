const { test, expect } = require('@playwright/test');
const { createHmac, randomUUID } = require('node:crypto');
const { readFile } = require('node:fs/promises');
const path = require('node:path');
const { imageFixture, signIn, verifiedAccount } = require('../fixtures/account.cjs');

const origin = 'http://127.0.0.1:3300';
const api = '/api/v1';
const tiers = api + '/creators/me/tiers';
const monetization = api + '/creators/me/monetization';
const checkouts = api + '/billing/checkout/sessions';
const secret = process.env.STRIPE_PLATFORM_WEBHOOK_SECRET;
const ownerPosts = api + '/creators/me/posts';
const premiumBody = 'This synthetic premium article is available after verified payment.';
const discussionBody = 'A synthetic discussion comment for paying members.';
const documentBytes = Buffer.from('Synthetic premium document.\n');
const notificationInbox = api + '/users/me/notifications';
const mailpit = process.env.CREATORHUB_E2E_MAILPIT ?? 'http://127.0.0.1:8325';

async function notifications(request, headers, kind) {
  const response = await request.get(notificationInbox, { headers });
  expect(response.status()).toBe(200);
  return (await response.json()).items.filter((item) => item.kind === kind);
}

function audioFixture() {
  const buffer = Buffer.alloc(8044, 128);
  buffer.write('RIFF', 0);
  buffer.writeUInt32LE(buffer.length - 8, 4);
  buffer.write('WAVEfmt ', 8);
  buffer.writeUInt32LE(16, 16);
  buffer.writeUInt16LE(1, 20);
  buffer.writeUInt16LE(1, 22);
  buffer.writeUInt32LE(8000, 24);
  buffer.writeUInt32LE(8000, 28);
  buffer.writeUInt16LE(1, 32);
  buffer.writeUInt16LE(8, 34);
  buffer.write('data', 36);
  buffer.writeUInt32LE(buffer.length - 44, 40);
  return buffer;
}

async function write(request, path, token, data, method = 'POST') {
  const csrf = await request.get(api + '/auth/csrf');
  expect(csrf.ok()).toBe(true);
  return request.fetch(path, {
    method,
    headers: { Origin: origin, Authorization: 'Bearer ' + token, 'X-XSRF-TOKEN': (await csrf.json()).token },
    data,
  });
}

async function deliverPaymentEvent(request, type, object) {
  const created = Math.floor(Date.now() / 1000);
  const data = JSON.stringify({
    id: 'evt_' + randomUUID().replaceAll('-', ''), object: 'event', livemode: false, created, type,
    data: { object },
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

async function confirmPayment(request, session, id, afterCheckout = async () => {}) {
  const key = id.replaceAll('-', '');
  const subscription = 'sub_' + key;
  const metadata = { creatorhub_checkout_id: id };
  for (const [type, object] of [
    ['checkout.session.completed', { object: 'checkout.session', id: session, subscription, client_reference_id: id, metadata }],
    ['invoice.paid', { object: 'invoice', id: 'in_' + key, billing_reason: 'subscription_create',
      parent: { subscription_details: { subscription, metadata } } }],
  ]) {
    await deliverPaymentEvent(request, type, object);
    if (type === 'checkout.session.completed') await afterCheckout();
  }
}

async function premiumPost(page, token, slug, title, audience, tierIds = [], media = false) {
  const created = await write(page.request, ownerPosts, token, {
    title, audience, tierIds, teaser: 'The creator shares this preview publicly.',
    content: [{ type: 'paragraph', spans: [{ text: premiumBody }] }],
  });
  expect(created.status()).toBe(201);
  let post = await created.json();
  if (media) {
    const video = await readFile(path.resolve(__dirname, '../../backend/src/test/resources/media/synthetic-vp8.webm.b64'), 'utf8');
    const attachments = [];
    for (const [category, file] of [
      ['IMAGE', await imageFixture(page, 80, 60, '#75465a')],
      ['VIDEO', { name: 'premium-video.webm', mimeType: 'video/webm', buffer: Buffer.from(video, 'base64') }],
      ['AUDIO', { name: 'premium-audio.wav', mimeType: 'audio/wav', buffer: audioFixture() }],
      ['DOCUMENT', { name: 'premium-notes.txt', mimeType: 'text/plain', buffer: documentBytes }],
    ]) {
      const csrf = await page.request.get(api + '/auth/csrf');
      const upload = await page.request.post(api + '/creators/me/media', {
        multipart: { category, file },
        headers: { Origin: origin, Authorization: 'Bearer ' + token, 'X-XSRF-TOKEN': (await csrf.json()).token },
      });
      expect(upload.status()).toBe(201);
      attachments.push({ mediaId: (await upload.json()).id, caption: 'Synthetic premium media', altText: 'Premium illustration' });
    }
    const saved = await write(page.request, `${ownerPosts}/${post.id}/attachments`, token,
      { version: post.version, attachments }, 'PUT');
    expect(saved.status()).toBe(200);
    post = { ...post, ...await saved.json() };
  }
  const published = await write(page.request, `${ownerPosts}/${post.id}/publish?version=${post.version}`, token);
  expect(published.status()).toBe(200);
  post = await published.json();
  return { ...post, api: `${api}/creators/${slug}/posts/${post.slug}`, page: `/c/${slug}/posts/${post.slug}` };
}

async function expectLocked(response) {
  expect(response.status()).toBe(200);
  expect(response.headers()['cache-control']).toContain('no-store');
  const post = await response.json();
  expect(post.access).toBe('LOCKED');
  expect(post).not.toHaveProperty('content');
  expect(post).not.toHaveProperty('attachments');
}

test('checkout, current paid audiences, private media and revocation', async ({ page, browser, request }) => {
  test.skip(!secret, 'Start the isolated Stripe checkout harness');
  test.setTimeout(180_000);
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
  const membersPost = await premiumPost(page, owner, slug, 'Members only browser article', 'MEMBERS_ONLY', [], true);
  const selectedPost = await premiumPost(page, owner, slug, 'Selected tier browser article', 'SELECTED_TIERS', [tier]);
  const memberDiscussion = `${api}/posts/${membersPost.id}/comments`;
  const selectedDiscussion = `${api}/posts/${selectedPost.id}/comments`;
  await expectLocked(await request.get(membersPost.api));
  await expectLocked(await request.get(selectedPost.api));
  expect((await request.get(memberDiscussion)).status()).toBe(404);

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
      const buyer = await signIn(subscriber, account);
      const buyerHeaders = { Authorization: 'Bearer ' + buyer };
      await expectLocked(await subscriber.request.get(selectedPost.api, { headers: buyerHeaders }));
      expect((await subscriber.request.get(selectedDiscussion, { headers: buyerHeaders })).status()).toBe(404);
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
        const optIn = await write(subscriber.request, api + '/users/me/notification-preferences', buyer, {
          preferences: [{ kind: 'PAYMENT_SUCCEEDED', channel: 'EMAIL', enabled: true }],
        }, 'PATCH');
        expect(optIn.status()).toBe(200);
        await subscriber.goto('/checkout/success?checkoutId=' + checkout.id);
        await expect(subscriber.getByText('Payment confirmed', { exact: true })).toHaveCount(0);
        await confirmPayment(request, session, checkout.id, async () => {
          await expectLocked(await subscriber.request.get(membersPost.api, { headers: buyerHeaders }));
        });
        await expect(subscriber.getByText('Payment confirmed', { exact: true })).toBeVisible();
        await expect.poll(async () => (await notifications(subscriber.request, buyerHeaders, 'PAYMENT_SUCCEEDED')).length,
          { timeout: 25000 }).toBe(1);
        await expect.poll(async () => {
          const response = await request.get(`${mailpit}/api/v1/messages`);
          expect(response.status()).toBe(200);
          return (await response.json()).messages.filter((message) =>
            message.To.some((recipient) => recipient.Address === account.email) &&
            message.Subject === 'CreatorHub billing update').length;
        }, { timeout: 25000 }).toBe(1);
        const newPremium = await premiumPost(page, owner, slug, 'New selected-tier notification fixture', 'SELECTED_TIERS', [tier]);
        let publication;
        await expect.poll(async () => {
          publication = (await notifications(subscriber.request, buyerHeaders, 'POST_PUBLISHED'))
            .find((item) => item.targetPath?.split('#')[0] === newPremium.page);
          return Boolean(publication);
        }, { timeout: 25000 }).toBe(true);
        const withdrawnNotice = await write(page.request, `${ownerPosts}/${newPremium.id}/unpublish?version=${newPremium.version}`, owner);
        expect(withdrawnNotice.status()).toBe(200);
        const unavailable = (await notifications(subscriber.request, buyerHeaders, 'POST_PUBLISHED'))
          .find((item) => item.id === publication.id);
        expect(unavailable?.targetPath ?? null).toBeNull();
        expect(JSON.stringify(unavailable)).not.toContain('New selected-tier notification fixture');
        for (const post of [membersPost, selectedPost]) {
          const response = await subscriber.request.get(post.api, { headers: buyerHeaders });
          expect(response.status()).toBe(200);
          expect((await response.json()).access).toBe('FULL_ACCESS');
        }
        await subscriber.goto(membersPost.page);
        await subscriber.getByRole('textbox', { name: 'Write a comment', exact: true }).fill(discussionBody);
        await subscriber.getByRole('button', { name: 'Post comment', exact: true }).click();
        await expect(subscriber.getByText(discussionBody, { exact: true })).toBeVisible();
        await subscriber.getByRole('button', { name: 'Like post', exact: true }).click();
        await expect(subscriber.getByRole('button', { name: 'Unlike post', exact: true })).toBeVisible();
        await subscriber.getByRole('button', { name: 'Save post', exact: true }).click();
        await expect(subscriber.getByRole('button', { name: 'Remove bookmark', exact: true })).toBeVisible();
        await subscriber.goto('/checkout/success?checkoutId=' + checkout.id);
        await subscriber.getByRole('region', { name: 'Checkout status' })
          .getByRole('link', { name: 'Payment history', exact: true }).click();
        await expect(subscriber.getByRole('heading', { name: 'Checkout Browser Tier', exact: true })).toBeVisible();
        await subscriber.goto('/settings/memberships');
        await expect(subscriber.getByRole('heading', { name: 'Checkout Browser Tier', exact: true })).toBeVisible();
        const membershipLink = subscriber.getByRole('link', { name: 'Manage membership', exact: true });
        const membershipPath = await membershipLink.getAttribute('href');
        const detailPath = api + '/users/me/memberships/' + membershipPath.split('/').at(-1);
        const details = origin + detailPath;
        const scheduled = await write(subscriber.request, detailPath + '/cancel', buyer);
        expect(scheduled.status()).toBe(200);
        expect((await scheduled.json()).cancelAtPeriodEnd).toBe(true);
        expect((await (await subscriber.request.get(membersPost.api, { headers: buyerHeaders })).json()).access).toBe('FULL_ACCESS');
        const resumed = await write(subscriber.request, detailPath + '/resume', buyer);
        expect(resumed.status()).toBe(200);
        expect((await resumed.json()).cancelAtPeriodEnd).toBe(false);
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
        await subscriber.goto(membersPost.page);
        await expect(subscriber.getByText(premiumBody, { exact: true })).toBeVisible();
        const image = subscriber.getByRole('img', { name: 'Premium illustration' });
        await expect.poll(() => image.evaluate((img) => img.naturalWidth)).toBeGreaterThan(0);
        const video = subscriber.locator('video');
        await expect.poll(() => video.evaluate((player) => player.readyState)).toBeGreaterThanOrEqual(1);
        const audio = subscriber.locator('audio');
        await expect.poll(() => audio.evaluate((player) => player.readyState)).toBeGreaterThanOrEqual(1);
        await audio.evaluate(async (player) => { await player.play(); player.pause(); });
        const videoUrl = await video.getAttribute('src');
        const range = { headers: { Range: 'bytes=0-31' } };
        expect((await subscriber.request.get(videoUrl, range)).status()).toBe(206);
        expect((await request.get(videoUrl, range)).status()).toBe(404);
        const download = subscriber.waitForEvent('download');
        await subscriber.getByRole('button', { name: 'Download premium-notes.txt', exact: true }).click();
        expect(await readFile(await (await download).path())).toEqual(documentBytes);
        const withdrawn = await write(page.request, `${ownerPosts}/${membersPost.id}/unpublish?version=${membersPost.version}`, owner);
        expect(withdrawn.status()).toBe(200);
        expect((await subscriber.request.get(videoUrl, range)).status()).toBe(404);
        const publishedAgain = await write(page.request,
          `${ownerPosts}/${membersPost.id}/publish?version=${(await withdrawn.json()).version}`, owner);
        expect(publishedAgain.status()).toBe(200);
        await subscriber.goto('/dashboard');
        await subscriber.getByRole('button', { name: 'Account menu' }).click();
        const signedOut = subscriber.waitForResponse((response) => new URL(response.url()).pathname === api + '/auth/logout');
        await subscriber.getByRole('button', { name: 'Sign out', exact: true }).click();
        expect((await signedOut).status()).toBe(204);
        await expect(subscriber).toHaveURL(/\/login$/);
        const replacement = await verifiedAccount(subscriber, request, 'Nonmember cache isolation fixture');
        await signIn(subscriber, replacement);
        const protectedRequests = [];
        subscriber.on('request', (outgoing) => {
          const path = new URL(outgoing.url()).pathname;
          if (path.includes(membersPost.api + '/media/') || path === memberDiscussion) protectedRequests.push(outgoing);
        });
        await subscriber.goto(membersPost.page);
        await expect(subscriber.getByRole('heading', { name: 'This post is locked' })).toBeVisible();
        await expect(subscriber.getByText(premiumBody, { exact: true })).toHaveCount(0);
        await expect(subscriber.getByText(discussionBody, { exact: true })).toHaveCount(0);
        await expect(subscriber.locator('video, audio')).toHaveCount(0);
        expect(protectedRequests).toHaveLength(0);
        expect((await subscriber.request.get(videoUrl, range)).status()).toBe(404);
        await subscriber.goto('/saved');
        await expect(subscriber.getByRole('link', { name: membersPost.title, exact: true })).toHaveCount(0);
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
    const higherTier = await write(page.request, tiers, owner, {
      name: 'Checkout Higher Browser Tier', description: 'Separate tier for authorization isolation',
    });
    expect(higherTier.status()).toBe(201);
    const higherTierId = (await higherTier.json()).id;
    const higherPrice = await write(page.request, `${tiers}/${higherTierId}/prices/monthly`, owner, {
      amountMinor: 3500, currency: 'PLN', expectedCurrentPriceId: null,
    }, 'PUT');
    expect(higherPrice.status()).toBe(200);
    expect((await write(page.request, `${tiers}/${higherTierId}/publish`, owner)).status()).toBe(200);
    const other = await browser.newContext({ baseURL: origin });
    try {
      const higherMemberPage = await other.newPage();
      const higherAccount = await verifiedAccount(higherMemberPage, request, 'Higher tier subscriber');
      const higherToken = await signIn(higherMemberPage, higherAccount);
      const price = (await higherPrice.json()).prices.find((offer) => offer.billingInterval === 'MONTHLY' && !offer.retiredAt).id;
      const started = await write(higherMemberPage.request, checkouts, higherToken, { tierPriceId: price });
      expect(started.status()).toBe(200);
      const checkout = await started.json();
      await confirmPayment(request, new URL(checkout.url).pathname.split('/').at(-1), checkout.id);
      const higherHeaders = { Authorization: 'Bearer ' + higherToken };
      await higherMemberPage.goto(membersPost.page);
      await expect(higherMemberPage.getByRole('heading', { name: 'This post is locked' })).toBeVisible();
      await expectLocked(await higherMemberPage.request.get(membersPost.api, { headers: higherHeaders }));
      expect((await higherMemberPage.request.get(memberDiscussion, { headers: higherHeaders })).status()).toBe(404);
      await higherMemberPage.getByRole('button', { name: 'Save post', exact: true }).click();
      await expect(higherMemberPage.getByRole('button', { name: 'Remove bookmark', exact: true })).toBeVisible();

      const membershipList = api + '/users/me/memberships';
      const memberships = await higherMemberPage.request.get(membershipList, { headers: higherHeaders });
      expect(memberships.status()).toBe(200);
      const membership = (await memberships.json()).items.find((item) => item.checkoutId === checkout.id);
      const invoices = async () => {
        const response = await higherMemberPage.request.get(`${membershipList}/${membership.id}/invoices`, { headers: higherHeaders });
        expect(response.status()).toBe(200);
        return (await response.json()).items;
      };
      const renewedKey = checkout.id.replaceAll('-', '');
      const renewal = { object: 'invoice', id: 'in_renewal' + renewedKey, billing_reason: 'subscription_cycle',
        parent: { subscription_details: { subscription: 'sub_' + renewedKey, metadata: { creatorhub_checkout_id: checkout.id } } } };
      await deliverPaymentEvent(request, 'invoice.payment_failed', renewal);
      await expect.poll(async () => (await notifications(higherMemberPage.request, higherHeaders, 'PAYMENT_FAILED')).length,
        { timeout: 25000 }).toBe(1);
      const failedRenewal = (await invoices()).filter((invoice) => invoice.billingReason === 'subscription_cycle');
      expect(failedRenewal).toEqual([expect.objectContaining({ paymentState: 'FAILED', amountPaidMinor: 0 })]);
      await higherMemberPage.reload();
      await expect(higherMemberPage.getByRole('heading', { name: 'This post is locked' })).toBeVisible();
      await expect(higherMemberPage.getByText(discussionBody, { exact: true })).toHaveCount(0);
      expect((await higherMemberPage.request.get(memberDiscussion, { headers: higherHeaders })).status()).toBe(404);
      expect((await write(higherMemberPage.request, `${api}/posts/${membersPost.id}/like`, higherToken, undefined, 'PUT')).status()).toBe(404);
      await higherMemberPage.goto('/saved');
      const saved = higherMemberPage.locator('article').filter({ has: higherMemberPage.getByRole('link', { name: membersPost.title, exact: true }) });
      await expect(saved).toContainText('Locked');

      await deliverPaymentEvent(request, 'invoice.paid', renewal);
      await expect.poll(async () => (await notifications(higherMemberPage.request, higherHeaders, 'PAYMENT_RECOVERED')).length,
        { timeout: 25000 }).toBe(1);
      await higherMemberPage.goto(membersPost.page);
      await expect(higherMemberPage.getByText(premiumBody, { exact: true })).toBeVisible();
      await expect(higherMemberPage.getByText(discussionBody, { exact: true })).toBeVisible();
      expect((await invoices()).filter((invoice) => invoice.billingReason === 'subscription_cycle')).toEqual([
        expect.objectContaining({ id: failedRenewal[0].id, paymentState: 'PAID', amountPaidMinor: 3500 }),
      ]);
      await expectLocked(await higherMemberPage.request.get(selectedPost.api, { headers: higherHeaders }));
      expect((await higherMemberPage.request.get(selectedDiscussion, { headers: higherHeaders })).status()).toBe(404);
    } finally { await other.close(); }
  } finally {
    await monthly.close();
    await annual.close();
  }
});
