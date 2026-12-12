const { test, expect } = require('@playwright/test');
const { randomUUID } = require('node:crypto');
const { verifiedAccount, signIn } = require('../fixtures/account.cjs');

const origin = process.env.CREATORHUB_E2E_URL ?? 'http://127.0.0.1:3300';
const api = '/api/v1';
const inbox = api + '/users/me/notifications';
const preferences = api + '/users/me/notification-preferences';

async function write(request, path, token, method = 'POST', data) {
  const csrf = await request.get(api + '/auth/csrf');
  expect(csrf.ok()).toBe(true);
  return request.fetch(path, { method, data, headers: {
    Authorization: `Bearer ${token}`, Origin: origin, 'X-XSRF-TOKEN': (await csrf.json()).token,
  } });
}

async function items(request, token) {
  const response = await request.get(inbox, { headers: { Authorization: `Bearer ${token}` } });
  expect(response.status()).toBe(200);
  return (await response.json()).items;
}

async function waitForKind(request, token, kind, expected = 1) {
  await expect.poll(async () => (await items(request, token)).filter((item) => item.kind === kind).length,
    { timeout: 25000 }).toBe(expected);
}

function trackBrowserErrors(page, errors) {
  page.on('pageerror', (error) => errors.push(error.message));
  page.on('response', (response) => {
    if (response.status() >= 500) errors.push(`${response.status()} ${new URL(response.url()).pathname}`);
  });
  page.on('requestfailed', (request) => {
    if (request.failure()?.errorText !== 'net::ERR_ABORTED') {
      errors.push(`${request.failure()?.errorText} ${new URL(request.url()).pathname}`);
    }
  });
}

test('social notifications, private bell, preferences and account switching', async ({ browser, page, request, baseURL }) => {
  test.setTimeout(160000);
  const browserErrors = [];
  trackBrowserErrors(page, browserErrors);
  const ownerAccount = await verifiedAccount(page, request, 'Notification Creator');
  const owner = await signIn(page, ownerAccount);
  const slug = ownerAccount.username.replaceAll('_', '-') + '-studio';
  const creator = await write(page.request, api + '/creators/onboarding', owner, 'POST', {
    slug, displayName: 'Notification Creator', tagline: 'An isolated publication fixture',
    about: 'A synthetic creator for private notification verification.', categorySlugs: ['writing'],
    acceptRules: true, rulesVersion: 'creator-guidelines-v1',
  });
  expect(creator.status()).toBe(201);
  expect((await write(page.request, api + '/creators/me/publish', owner)).status()).toBe(200);
  const context = await browser.newContext({ baseURL, colorScheme: 'dark', viewport: { width: 390, height: 844 } });
  try {
    const readerPage = await context.newPage();
    trackBrowserErrors(readerPage, browserErrors);
    const readerAccount = await verifiedAccount(readerPage, request, 'Notification Reader');
    const reader = await signIn(readerPage, readerAccount);
    expect((await write(readerPage.request, `${api}/creators/${slug}/follow`, reader, 'PUT')).status()).toBe(204);
    await waitForKind(page.request, owner, 'FOLLOW_CREATED');

    const studio = api + '/creators/me/posts';
    const created = await write(page.request, studio, owner, 'POST', {
      title: 'Notification publishing fixture', audience: 'PUBLIC',
      content: [{ type: 'paragraph', spans: [{ text: 'Notification publication body fixture' }] }],
    });
    expect(created.status()).toBe(201);
    const { id, version } = await created.json();
    expect((await write(page.request, `${studio}/${id}/publish?version=${version}`, owner)).status()).toBe(200);
    await waitForKind(readerPage.request, reader, 'POST_PUBLISHED');

    const comment = randomUUID();
    const discussion = `${api}/posts/${id}/comments`;
    const protectedText = 'Discussion text must never appear in notification payloads';
    expect((await write(readerPage.request, discussion, reader, 'POST', { id: comment, body: protectedText })).status()).toBe(201);
    await waitForKind(page.request, owner, 'COMMENT_CREATED');
    expect(JSON.stringify(await items(page.request, owner))).not.toContain(protectedText);
    const reply = randomUUID();
    expect((await write(page.request, discussion, owner, 'POST', { id: reply, parentId: comment, body: 'A fixture reply' })).status()).toBe(201);
    await waitForKind(readerPage.request, reader, 'COMMENT_REPLY_CREATED');

    expect((await write(page.request, preferences, owner, 'PATCH', { preferences: [
      { kind: 'POST_LIKED', channel: 'IN_APP', enabled: false },
    ] })).status()).toBe(200);
    const postLike = `${api}/posts/${id}/like`;
    expect((await write(readerPage.request, postLike, reader, 'PUT')).status()).toBe(204);
    for (let i = 0; i < 2; i++) expect((await write(readerPage.request, `${api}/comments/${reply}/like`, reader, 'PUT')).status()).toBe(204);
    await waitForKind(page.request, owner, 'COMMENT_LIKED');
    expect((await items(page.request, owner)).filter((item) => item.kind === 'POST_LIKED')).toHaveLength(0);

    await page.goto('/dashboard');
    await page.getByRole('button', { name: 'Notifications', exact: true }).click();
    await expect(page.getByRole('region', { name: 'Recent notifications' })).toBeVisible();
    await page.getByRole('link', { name: 'View all notifications' }).click();
    await expect(page.getByRole('heading', { name: 'Notifications', exact: true })).toBeVisible();
    await page.getByRole('checkbox', { name: 'Unread only' }).check();
    await page.getByRole('button', { name: 'Mark as read', exact: true }).first().click();
    const ownNotification = (await items(page.request, owner))[0];
    expect((await write(readerPage.request, `${inbox}/${ownNotification.id}/read`, reader, 'PATCH')).status()).toBe(404);
    await page.getByRole('button', { name: 'Mark all as read', exact: true }).click();
    await expect.poll(async () => (await (await page.request.get(inbox + '/unread-count', {
      headers: { Authorization: `Bearer ${owner}` },
    })).json()).count).toBe(0);
    await page.reload();
    await expect(page.getByRole('button', { name: 'Mark all as read', exact: true })).toBeDisabled();

    await page.getByRole('button', { name: 'Account menu' }).click();
    await page.getByRole('button', { name: 'Sign out', exact: true }).click();
    await expect(page).toHaveURL(/\/login$/);
    await signIn(page, readerAccount, 200, /\/notifications$/);
    await expect(page.getByRole('heading', { name: 'Notifications', exact: true })).toBeVisible();
    const readerInbox = await items(page.request, reader);
    expect(readerInbox.some((item) => item.id === ownNotification.id)).toBe(false);
    expect((await request.get(inbox)).status()).toBe(401);
    await readerPage.goto('/settings/notifications');
    await expect(readerPage.getByRole('heading', { name: 'Notification settings' })).toBeVisible();
    expect(await readerPage.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
    expect(browserErrors).toEqual([]);
  } finally { await context.close(); }
});
