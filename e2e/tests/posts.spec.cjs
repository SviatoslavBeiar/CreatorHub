const { test, expect } = require('@playwright/test');
const { verifiedAccount, signIn } = require('../fixtures/account.cjs');

const auth = '/api/v1/auth';
const creators = '/api/v1/creators';
const posts = `${creators}/me/posts`;
const frontend = 'http://127.0.0.1:3300';
const workspace = '/studio/posts';
const publicBody = 'Published field notes from the browser fixture.';
const followerBody = 'Follower-only body from the browser fixture.';
const paidBody = 'Hidden paid document from the browser fixture.';
const teaser = 'This preview was intentionally shared.';

test.use({ actionTimeout: 10_000 });

function bearer(token) {
  return { Authorization: `Bearer ${token}` };
}

async function write(request, path, token, data, method = 'POST') {
  const csrf = await request.get(`${auth}/csrf`);
  expect(csrf.ok()).toBe(true);
  const { token: masked } = await csrf.json();
  return request.fetch(path, {
    method,
    headers: { Origin: frontend, ...bearer(token), 'X-XSRF-TOKEN': masked },
    data,
  });
}

async function onboard(page, token, account, name) {
  const slug = account.username.replaceAll('_', '-') + '-posts';
  const result = await write(page.request, `${creators}/onboarding`, token, {
    slug,
    displayName: name,
    tagline: 'An isolated creator writing fixture',
    about: 'Verify post access through the browser and public API.',
    categorySlugs: ['writing'],
    acceptRules: true,
    rulesVersion: 'creator-guidelines-v1',
  });
  expect(result.status()).toBe(201);
  return slug;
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

function responseFor(page, path, method) {
  return page.waitForResponse((response) =>
    new URL(response.url()).pathname === path && response.request().method() === method);
}

async function action(request, token, record, transition) {
  const response = await write(request, `${posts}/${record.id}/${transition}?version=${record.version}`, token);
  expect(response.status()).toBe(200);
  return response.json();
}

async function createDraft(page, title, content, audience, postTeaser = '', tierName) {
  await page.goto(`${workspace}/new`);
  await page.getByLabel('Post title', { exact: true }).fill(title);
  if (audience) {
    await page.getByRole('combobox', { name: 'Audience', exact: true }).selectOption(audience);
    await page.getByLabel('Public teaser', { exact: true }).fill(postTeaser);
  }
  if (tierName) {
    await page.getByRole('checkbox', { name: new RegExp(tierName) }).check();
  }
  await page.getByLabel('Post content 1', { exact: true }).fill(content);
  await page.getByRole('button', { name: 'Bold', exact: true }).click();
  await page.getByLabel('Tags', { exact: true }).fill('Studio, Updates');
  const created = responseFor(page, posts, 'POST');
  await page.getByRole('button', { name: 'Save draft', exact: true }).click();
  const result = await created;
  expect(result.status()).toBe(201);
  return result.json();
}

async function locked(response, secret) {
  expect(response.status()).toBe(200);
  const payload = await response.json();
  expect(payload.access).toBe('LOCKED');
  expect(payload.teaser).toBe(teaser);
  expect(payload).not.toHaveProperty('content');
  expect(JSON.stringify(payload)).not.toContain(secret);
}

async function createTier(request, token, name) {
  const tiers = `${creators}/me/tiers`;
  const created = await write(request, tiers, token, { name, description: 'Reading room' });
  expect(created.status()).toBe(201);
  const { id } = await created.json();
  const price = await write(request, `${tiers}/${id}/prices/monthly`, token,
    { currency: 'USD', amountMinor: 1200, expectedCurrentPriceId: null }, 'PUT');
  expect(price.status()).toBe(200);
  expect((await write(request, `${tiers}/${id}/publish`, token)).ok()).toBe(true);
  return id;
}

test('real post Studio, public timeline, audience access and following feed', async ({ page, browser, request, baseURL }) => {
  test.setTimeout(150_000);
  expect(baseURL).toBe(frontend);
  const errors = [];
  monitor(page, errors);
  const readerContext = await browser.newContext({ baseURL, colorScheme: 'dark', viewport: { width: 390, height: 844 } });
  try {
    const reader = await readerContext.newPage();
    monitor(reader, errors);
    const ownerAccount = await verifiedAccount(page, request, 'Writing Browser Studio');
    const ownerToken = await signIn(page, ownerAccount);
    const slug = await onboard(page, ownerToken, ownerAccount, 'Writing Browser Studio');
    expect((await write(page.request, `${creators}/me/publish`, ownerToken)).ok()).toBe(true);
    const timeline = `/c/${slug}/posts`;
    const timelineApi = `${creators}/${slug}/posts`;

    await page.goto('/studio');
    await page.getByRole('navigation', { name: 'Creator Studio', exact: true })
      .getByRole('link', { name: 'Posts', exact: true }).click();
    await expect(page.getByRole('link', { name: 'Create post', exact: true })).toBeVisible();
    const newPost = await createDraft(page, 'Published browser notes', publicBody);
    await page.getByRole('link', { name: 'Continue editing', exact: true }).click();
    await expect(page).toHaveURL(new RegExp(`/studio/posts/${newPost.id}/edit$`));
    await expect(page.getByRole('textbox', { name: 'Post content 1', exact: true }))
      .toHaveValue(publicBody, { timeout: 10_000 });
    await page.reload();
    await expect(page.getByLabel('Post title', { exact: true })).toHaveValue(newPost.title);
    await page.goto(`${workspace}/${newPost.id}/preview`);
    await expect(page.getByText(publicBody, { exact: true })).toBeVisible();
    await expect(page.locator('.post-content strong')).toHaveText(publicBody);
    expect((await request.get(`${timelineApi}/${newPost.slug}`)).status()).toBe(404);
    const publication = responseFor(page, `${posts}/${newPost.id}/publish`, 'POST');
    await page.getByRole('button', { name: 'Publish post', exact: true }).click();
    await page.getByRole('dialog').getByRole('button', { name: 'Publish post', exact: true }).click();
    const publishedResponse = await publication;
    expect(publishedResponse.status()).toBe(200);
    const published = await publishedResponse.json();
    expect(published.tags).toEqual(['studio', 'updates']);
    const guestProbe = reader.waitForResponse((response) =>
      new URL(response.url()).pathname === `${auth}/refresh` && response.status() === 401);
    await reader.goto(`${timeline}/${published.slug}`);
    await (await guestProbe).finished();
    await expect(reader.getByText(publicBody, { exact: true })).toBeVisible();
    await reader.goto(timeline);
    await expect(reader.getByRole('link', { name: newPost.title, exact: true }).first()).toBeVisible();
    expect(await reader.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
    await expect(reader.locator('html')).toHaveAttribute('data-theme', 'dark');

    const followers = await createDraft(page, 'Followers browser notes', followerBody, 'FOLLOWERS_ONLY', teaser);
    const publishedFollowers = await action(page.request, ownerToken, followers, 'publish');
    const followerPath = `${timeline}/${publishedFollowers.slug}`;
    const followerAPI = `${timelineApi}/${publishedFollowers.slug}`;
    const viewer = await verifiedAccount(reader, request, 'Post Reader');
    const viewerToken = await signIn(reader, viewer);
    await locked(await reader.request.get(followerAPI, { headers: bearer(viewerToken) }), followerBody);
    await reader.goto(followerPath);
    await expect(reader.getByText(teaser, { exact: true })).toBeVisible();
    await expect(reader.getByText(followerBody, { exact: true })).toHaveCount(0);
    await reader.getByRole('button', { name: 'Follow', exact: true }).first().click();
    await expect(reader.getByText(followerBody, { exact: true })).toBeVisible();
    await reader.goto('/feed');
    await expect(reader.getByRole('link', { name: followers.title, exact: true }).first()).toBeVisible();
    await reader.goto(followerPath);
    await expect(reader.getByText(followerBody, { exact: true })).toBeVisible();
    await reader.getByRole('button', { name: 'Unfollow', exact: true }).first().click();
    await expect(reader.getByText(followerBody, { exact: true })).toHaveCount(0);
    await expect(reader.getByText(teaser, { exact: true })).toBeVisible();
    await locked(await reader.request.get(followerAPI, { headers: bearer(viewerToken) }), followerBody);

    const tier = await createTier(page.request, ownerToken, 'Browser Reading Room');
    const paid = await action(page.request, ownerToken,
      await createDraft(page, 'Paid notebook', paidBody, 'MEMBERS_ONLY', teaser), 'publish');
    const selected = await action(page.request, ownerToken,
      await createDraft(page, 'Tier notebook', paidBody, 'SELECTED_TIERS', teaser, 'Browser Reading Room'), 'publish');
    await page.goto(`${workspace}/${selected.id}/preview`);
    await expect(page.getByText(paidBody, { exact: true })).toBeVisible();
    expect((await write(reader.request, `${creators}/${slug}/follow`, viewerToken, undefined, 'PUT')).status()).toBe(204);
    for (const post of [paid, selected]) {
      const path = `${timelineApi}/${post.slug}`;
      await locked(await request.get(path), paidBody);
      await locked(await reader.request.get(path, { headers: bearer(viewerToken) }), paidBody);
    }
    await reader.goto(`${timeline}/${paid.slug}`);
    await expect(reader.getByText('Paid membership access is not available yet.', { exact: true })).toBeVisible();
    await expect(reader.getByText(paidBody, { exact: true })).toHaveCount(0);
    await expect(reader.getByRole('button', { name: /purchase|subscribe/i })).toHaveCount(0);
    const otherSlug = await onboard(reader, viewerToken, viewer, 'Another Creator Studio');
    const foreign = await createTier(reader.request, viewerToken, 'Separate Reading Room');
    expect(otherSlug).not.toBe(slug);
    expect((await write(reader.request, `${posts}/${selected.id}`, viewerToken,
      { version: selected.version, title: 'Impossible edit' }, 'PATCH')).status()).toBe(404);
    expect((await write(page.request, `${posts}/${selected.id}`, ownerToken,
      { version: selected.version, tierIds: [foreign] }, 'PATCH')).status()).toBe(409);
    await locked(await reader.request.get(`${timelineApi}/${selected.slug}`, { headers: bearer(viewerToken) }), paidBody);
    const hidden = await action(page.request, ownerToken, selected, 'unpublish');
    expect((await request.get(`${timelineApi}/${selected.slug}`)).status()).toBe(404);
    const restored = await action(page.request, ownerToken, hidden, 'publish');
    const archived = await action(page.request, ownerToken, restored, 'archive');
    expect(archived.status).toBe('ARCHIVED');
    expect(archived.tierIds).toEqual([tier]);
    expect((await request.get(`${timelineApi}/${selected.slug}`)).status()).toBe(404);
    expect(errors).toEqual([]);
  } finally {
    await readerContext.close();
  }
});
