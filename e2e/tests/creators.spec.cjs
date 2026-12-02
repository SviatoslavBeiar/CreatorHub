const { test, expect } = require('@playwright/test');
const { verifiedAccount, signIn, imageFixture } = require('../fixtures/account.cjs');

const api = '/api/v1';
const creators = `${api}/creators`;
const frontend = 'http://127.0.0.1:3300';
test.use({ actionTimeout: 10_000 });

async function write(request, method, path, token, data) {
  const csrf = await request.get(`${api}/auth/csrf`);
  expect(csrf.ok()).toBe(true);
  const { token: masked } = await csrf.json();
  return request.fetch(path, {
    method,
    headers: { Origin: frontend, Authorization: `Bearer ${token}`, 'X-XSRF-TOKEN': masked },
    data,
  });
}

function monitor(page, errors) {
  page.on('pageerror', (error) => errors.push(error.message));
  page.on('console', (message) => {
    if (message.type() === 'error' && !/Failed to load resource.*(401|404)/.test(message.text())) {
      errors.push(message.text());
    }
  });
  page.on('response', (response) => {
    const path = new URL(response.url()).pathname;
    if (response.status() < 400) return;
    if (response.status() === 401 && path === `${api}/auth/refresh`) return;
    if (response.status() === 404 && path.startsWith(creators)) return;
    errors.push(`${response.status()} ${path}`);
  });
  page.on('requestfailed', (request) => {
    if (request.failure()?.errorText !== 'net::ERR_ABORTED') {
      errors.push(`${request.failure()?.errorText} ${new URL(request.url()).pathname}`);
    }
  });
}

async function upload(page, purpose, fixture) {
  const label = purpose === 'avatar' ? 'Avatar image' : 'Cover image';
  await page.getByLabel(label, { exact: true }).setInputFiles(fixture);
  const response = page.waitForResponse((response) =>
    response.url().endsWith(`${creators}/me/${purpose}`) && response.request().method() === 'POST');
  await page.getByRole('button', { name: `Upload ${purpose}`, exact: true }).click();
  const uploaded = await response;
  expect(uploaded.ok()).toBe(true);
  return (await uploaded.json()).url;
}

async function publication(page, action) {
  const name = `${action} creator page`;
  const event = page.waitForResponse((response) =>
    response.url().endsWith(`${creators}/me/${action.toLowerCase()}`) && response.request().method() === 'POST');
  await page.getByRole('button', { name, exact: true }).click();
  await page.getByRole('dialog').getByRole('button', { name, exact: true }).click();
  expect((await event).ok()).toBe(true);
}

test('real creator onboarding, media, publishing, discovery, and following', async ({ page, browser, request, baseURL }) => {
  test.setTimeout(150_000);
  expect(baseURL).toBe(frontend);
  const errors = [];
  monitor(page, errors);
  const audience = await browser.newContext({ baseURL, colorScheme: 'dark', viewport: { width: 390, height: 844 } });
  try {
    const viewer = await audience.newPage();
    monitor(viewer, errors);
    const account = await verifiedAccount(page, request, 'Personal Fixture');
    const token = await signIn(page, account);
    const slug = account.username.replaceAll('_', '-') + '-studio';
    const publicPath = `/c/${slug}`;
    const publicName = 'Browser Creator Studio';
    const headers = { Authorization: `Bearer ${token}` };

    await test.step('Onboard a creator and keep the existing session', async () => {
      await page.goto('/become-a-creator');
      await page.getByRole('link', { name: 'Start onboarding', exact: true }).click();
      await page.getByLabel('Creator display name', { exact: true }).fill('Browser Creator');
      await page.getByLabel('Creator slug', { exact: true }).fill(slug);
      await page.getByLabel('Tagline', { exact: true }).fill('Projects from the local browser suite');
      await page.getByRole('button', { name: 'Continue', exact: true }).click();
      await page.getByRole('checkbox', { name: /technology/i }).check();
      await page.getByLabel('About', { exact: true }).fill('This page belongs to an isolated creator fixture.');
      await page.getByRole('button', { name: 'Continue', exact: true }).click();
      await page.getByRole('checkbox', { name: /I accept the creator guidelines/i }).check();
      const saved = page.waitForResponse((response) =>
        response.url().endsWith(`${creators}/onboarding`) && response.request().method() === 'POST');
      await page.getByRole('button', { name: 'Create creator page', exact: true }).click();
      expect((await saved).status()).toBe(201);
      await expect(page.getByRole('heading', { name: 'Creator Studio', exact: true })).toBeVisible();
      const current = await page.request.get(`${api}/auth/me`, { headers });
      expect((await current.json()).roles).toEqual(expect.arrayContaining(['USER', 'CREATOR']));
      expect((await request.get(`${creators}/${slug}`)).status()).toBe(404);
      const repeated = await write(page.request, 'POST', `${creators}/onboarding`, token, {
        slug, displayName: 'Browser Creator', tagline: 'Repeat fixture', categorySlugs: ['technology'],
        acceptRules: true, rulesVersion: 'creator-guidelines-v1',
      });
      expect(repeated.status()).toBe(409);
    });

    let avatarUrl;
    let coverUrl;
    await test.step('Keep draft images private and publish explicitly', async () => {
      await page.goto('/studio/profile');
      await page.getByLabel('Creator display name', { exact: true }).fill(publicName);
      await page.getByLabel('Tagline', { exact: true }).fill('Edited works from the local browser suite');
      await page.getByLabel('About', { exact: true }).fill('This creator has an independently edited public profile.');
      await page.getByRole('checkbox', { name: 'Design', exact: true }).check();
      await page.getByRole('button', { name: 'Add social link', exact: true }).click();
      await page.getByLabel('URL 1', { exact: true }).fill('https://example.test/creator');
      const profileSaved = page.waitForResponse((response) =>
        response.url().endsWith(`${creators}/me`) && response.request().method() === 'PATCH');
      await page.getByRole('button', { name: 'Save creator page', exact: true }).click();
      expect((await profileSaved).status()).toBe(200);
      await expect(page.getByText('Creator page saved.', { exact: true })).toBeVisible();
      await page.reload();
      avatarUrl = await upload(page, 'avatar', await imageFixture(page, 400, 400, '#ca935d'));
      coverUrl = await upload(page, 'cover', await imageFixture(page, 1280, 360, '#6c429a'));
      expect((await request.get(avatarUrl)).status()).toBe(404);
      expect((await page.request.get(coverUrl, { headers })).status()).toBe(200);
      await page.goto('/studio/preview');
      await expect(page.getByRole('heading', { name: publicName, exact: true })).toBeVisible();
      await publication(page, 'Publish');
      const initialGuestSession = viewer.waitForResponse((response) =>
        response.url().endsWith(`${api}/auth/refresh`) && response.status() === 401);
      await viewer.goto(publicPath);
      await expect(viewer.getByRole('heading', { name: publicName, exact: true })).toBeVisible();
      await (await initialGuestSession).finished();
      expect(await viewer.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
      await expect(viewer.locator('html')).toHaveAttribute('data-theme', 'dark');
      const item = await request.get(`${creators}/${slug}`);
      const publicProfile = await item.json();
      expect(publicProfile).not.toHaveProperty('email');
      expect(publicProfile).not.toHaveProperty('userId');
      expect(publicProfile).not.toHaveProperty('roles');
      expect(publicProfile.socialLinks).toEqual([{ platform: 'WEBSITE', url: 'https://example.test/creator' }]);
      expect(publicProfile.categories.map((category) => category.slug)).toEqual(expect.arrayContaining(['technology', 'design']));
      expect((await request.get(avatarUrl)).status()).toBe(200);
      const reloadedGuestSession = viewer.waitForResponse((response) =>
        response.url().endsWith(`${api}/auth/refresh`) && response.status() === 401);
      await viewer.reload();
      await expect(viewer.getByRole('heading', { name: publicName, exact: true })).toBeVisible();
      await (await reloadedGuestSession).finished();
      const results = await request.get(`${creators}?q=${slug}&category=technology&sort=name`);
      expect((await results.json()).items.map((entry) => entry.slug)).toEqual([slug]);
      expect((await write(page.request, 'PUT', `${creators}/${slug}/follow`, token)).status()).toBe(409);
    });

    await test.step('Use real follows and protect unavailable creator pages', async () => {
      const supporter = await verifiedAccount(viewer, request, 'Creator Supporter');
      const supporterToken = await signIn(viewer, supporter);
      await viewer.goto(publicPath);
      await viewer.getByRole('button', { name: 'Follow', exact: true }).click();
      await expect(viewer.getByRole('button', { name: 'Unfollow', exact: true })).toBeVisible();
      expect((await write(viewer.request, 'PUT', `${creators}/${slug}/follow`, supporterToken)).status()).toBe(204);
      const overview = await page.request.get(`${creators}/me/overview`, { headers });
      expect((await overview.json()).followerCount).toBe(1);
      await viewer.goto('/following');
      await expect(viewer.getByRole('link', { name: publicName })).toBeVisible();
      await viewer.reload();
      await expect(viewer.getByRole('link', { name: publicName })).toBeVisible();
      await viewer.goto(publicPath);
      await viewer.getByRole('button', { name: 'Unfollow', exact: true }).click();
      await expect(viewer.getByRole('button', { name: 'Follow', exact: true })).toBeVisible();
      const unfollowed = await request.get(`${creators}/${slug}`);
      expect((await unfollowed.json()).followerCount).toBe(0);
      await viewer.getByRole('button', { name: 'Follow', exact: true }).click();
      await expect(viewer.getByRole('button', { name: 'Unfollow', exact: true })).toBeVisible();
      await page.goto('/studio/preview');
      await publication(page, 'Unpublish');
      expect((await request.get(avatarUrl)).status()).toBe(404);
      expect((await page.request.get(avatarUrl, { headers })).status()).toBe(200);
      await viewer.goto(publicPath);
      await expect(viewer.getByRole('heading', { name: 'Creator page unavailable' })).toBeVisible();
      expect((await write(viewer.request, 'DELETE', `${creators}/${slug}/follow`, supporterToken)).status()).toBe(204);
      expect((await write(viewer.request, 'DELETE', `${creators}/${slug}/follow`, supporterToken)).status()).toBe(204);
      await publication(page, 'Publish');
      expect((await request.get(`${creators}/${slug}`)).status()).toBe(200);
      expect((await request.get(coverUrl)).status()).toBe(200);
    });
    expect(errors).toEqual([]);
  } finally {
    await audience.close();
  }
});
