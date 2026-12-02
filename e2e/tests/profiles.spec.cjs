const { test, expect } = require('@playwright/test');
const { randomUUID } = require('node:crypto');

const users = '/api/v1/users';
const auth = '/api/v1/auth';
const inbox = process.env.CREATORHUB_E2E_MAILPIT ?? 'http://127.0.0.1:8325';

test.use({ actionTimeout: 10_000 });

test.beforeEach(({ baseURL }) => {
  expect(new URL(baseURL).origin).toBe('http://127.0.0.1:3300');
});

async function verifiedAccount(page, request, displayName) {
  const username = `profile_${randomUUID().replaceAll('-', '').slice(0, 12)}`;
  const email = `${username}@example.test`;
  const password = `Browser test passphrase ${randomUUID()}`;
  await page.goto('/register');
  await page.getByLabel('Display name', { exact: true }).fill(displayName);
  await page.getByLabel('Username', { exact: true }).fill(username);
  await page.getByLabel('Email', { exact: true }).fill(email);
  await page.getByLabel('Password', { exact: true }).fill(password);
  await page.getByLabel('Confirm password', { exact: true }).fill(password);
  await page.getByRole('button', { name: 'Create account', exact: true }).click();
  await expect(page.getByRole('heading', { name: /check your inbox/i })).toBeVisible();
  let messageId;
  await expect.poll(async () => {
    const response = await request.get(`${inbox}/api/v1/messages`);
    const { messages } = await response.json();
    messageId = messages.find((message) => /verif/i.test(message.Subject)
      && message.To.some((recipient) => recipient.Address === email))?.ID;
    return Boolean(messageId);
  }, { timeout: 15_000 }).toBe(true);
  const response = await request.get(`${inbox}/api/v1/message/${messageId}`);
  const { Text } = await response.json();
  const link = Text.match(/https?:\/\/[^\s]+\/verify-email#token=[A-Za-z0-9_-]+/)?.[0];
  if (!link || new URL(link).origin !== new URL(page.url()).origin) {
    throw new Error('Verification did not target the isolated browser origin');
  }
  await page.goto(link);
  await page.getByRole('button', { name: 'Verify email', exact: true }).click();
  await expect(page.getByRole('heading', { name: /email verified/i })).toBeVisible();
  return { username, email, password };
}

async function signIn(page, account, expected = 200) {
  await page.goto('/login');
  await page.getByLabel('Email', { exact: true }).fill(account.email);
  await page.getByLabel('Password', { exact: true }).fill(account.password);
  const login = page.waitForResponse((response) => response.url().endsWith(`${auth}/login`));
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();
  const response = await login;
  expect(response.status()).toBe(expected);
  if (expected !== 200) return undefined;
  await expect(page).toHaveURL(/\/dashboard$/);
  return (await response.json()).accessToken;
}

async function setVisibility(page, label) {
  await page.goto('/settings/privacy');
  await page.getByRole('radio', { name: label, exact: true }).check();
  const response = page.waitForResponse((result) => result.url().endsWith(`${users}/me/profile`)
    && result.request().method() === 'PATCH');
  await page.getByRole('button', { name: 'Save privacy' }).click();
  expect((await response).status()).toBe(200);
}

async function imageFixture(page, width, height, color) {
  const data = await page.evaluate(({ width, height, color }) => {
    const canvas = document.createElement('canvas');
    canvas.width = width;
    canvas.height = height;
    const context = canvas.getContext('2d');
    context.fillStyle = color;
    context.fillRect(0, 0, width, height);
    return canvas.toDataURL('image/png').split(',')[1];
  }, { width, height, color });
  return { name: 'fixture.png', mimeType: 'image/png', buffer: Buffer.from(data, 'base64') };
}

async function upload(page, image, purpose) {
  const label = purpose === 'avatar' ? 'Avatar image' : 'Cover image';
  await page.getByLabel(label, { exact: true }).setInputFiles(image);
  const response = page.waitForResponse((result) => result.url().endsWith(`${users}/me/${purpose}`)
    && result.request().method() === 'POST');
  await page.getByRole('button', { name: `Upload ${purpose}`, exact: true }).click();
  return response;
}

function monitor(page, errors) {
  const expected = new Set([
    `401 ${auth}/refresh`, `401 ${auth}/login`, `401 ${users}/me/deactivate`,
    `400 ${users}/me/avatar`, `415 ${users}/me/avatar`,
  ]);
  page.on('pageerror', (error) => errors.push(error.message));
  page.on('console', (message) => {
    if (message.type() === 'error' && !/Failed to load resource.*(400|401|404|415)/.test(message.text())) {
      errors.push(message.text());
    }
  });
  page.on('response', (response) => {
    const path = new URL(response.url()).pathname;
    const status = response.status();
    if (status < 400) return;
    if (status === 404 && path.startsWith(`${users}/by-username/`)) return;
    if (!expected.has(`${status} ${path}`)) errors.push(`${status} ${path}`);
  });
  page.on('requestfailed', (request) => {
    if (request.failure()?.errorText !== 'net::ERR_ABORTED') {
      errors.push(`${request.failure()?.errorText} ${new URL(request.url()).pathname}`);
    }
  });
}

test('real profile editing, image storage, and privacy-aware discovery', async ({ page, browser, request, baseURL }) => {
  test.setTimeout(150_000);
  const errors = [];
  monitor(page, errors);
  const viewer = await browser.newContext({ baseURL, colorScheme: 'dark', viewport: { width: 390, height: 844 } });
  try {
    const other = await viewer.newPage();
    monitor(other, errors);
    const account = await verifiedAccount(page, request, 'Original Name');
    await signIn(page, account);
    const renamed = `${account.username}_new`;
    const profilePath = `/u/${renamed}`;
    await test.step('Edit and persist profile data', async () => {
      await page.goto('/profile');
      await expect(page.getByRole('heading', { name: 'Original Name', exact: true })).toBeVisible();
      await page.goto('/settings/profile');
      await page.getByLabel('Display name', { exact: true }).fill('Browser Profile');
      await page.getByLabel('Username', { exact: true }).fill(renamed);
      await page.getByLabel('Biography', { exact: true }).fill('A profile for the browser integration suite.');
      await page.getByRole('button', { name: 'Add social link', exact: true }).click();
      await page.getByRole('combobox', { name: /^Platform 1/ }).selectOption('GITHUB');
      await page.getByLabel('URL 1', { exact: true }).fill('https://github.com/example');
      const saved = page.waitForResponse((response) => response.url().endsWith(`${users}/me/profile`)
        && response.request().method() === 'PATCH');
      await page.getByRole('button', { name: 'Save profile', exact: true }).click();
      expect((await saved).status()).toBe(200);
      await page.goto('/profile');
      await expect(page.getByRole('heading', { name: 'Browser Profile', exact: true })).toBeVisible();
      await page.reload();
      await expect(page.getByText('A profile for the browser integration suite.', { exact: true })).toBeVisible();
      await expect(page.getByRole('button', { name: 'Account menu' })).toContainText('Browser Profile');
    });

    let avatarUrl;
    let coverUrl;
    await test.step('Upload, display, replace, and remove images', async () => {
      await page.goto('/settings/profile');
      const firstAvatar = await upload(page, await imageFixture(page, 480, 480, '#d1745d'), 'avatar');
      expect(firstAvatar.ok()).toBe(true);
      const previousAvatar = (await firstAvatar.json()).url;
      await expect(page.getByText('Avatar updated.', { exact: true })).toBeVisible();
      const cover = await upload(page, await imageFixture(page, 1000, 250, '#9d624c'), 'cover');
      expect(cover.ok()).toBe(true);
      coverUrl = (await cover.json()).url;
      await expect(page.getByText('Cover updated.', { exact: true })).toBeVisible();
      await page.goto('/profile');
      await expect(page.getByRole('img', { name: 'Profile avatar', exact: true })).toBeVisible();
      await expect(page.getByRole('img', { name: 'Profile cover', exact: true })).toBeVisible();
      await page.reload();
      await expect(page.getByRole('img', { name: 'Profile cover', exact: true })).toBeVisible();
      await page.goto('/settings/profile');
      const replacement = await upload(page, await imageFixture(page, 480, 480, '#7b6ac8'), 'avatar');
      expect(replacement.ok()).toBe(true);
      avatarUrl = (await replacement.json()).url;
      expect(avatarUrl).not.toBe(previousAvatar);
      await expect(page.getByText('Avatar updated.', { exact: true })).toBeVisible();
      const bad = await upload(page, {
        name: 'invalid.png', mimeType: 'image/png', buffer: Buffer.from('Invalid image fixture'),
      }, 'avatar');
      expect([400, 415]).toContain(bad.status());
    });

    await test.step('Enforce privacy consistently on details, search, and media', async () => {
      await setVisibility(page, 'Public');
      await other.goto(profilePath);
      await expect(other.getByRole('heading', { name: 'Browser Profile', exact: true })).toBeVisible();
      await expect(other.getByRole('img', { name: 'Profile avatar', exact: true })).toBeVisible();
      await expect(other.locator('html')).toHaveAttribute('data-theme', 'dark');
      expect(await other.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
      const publicProfile = await other.request.get(`${users}/by-username/${renamed}`);
      const publicData = await publicProfile.json();
      expect(publicData).not.toHaveProperty('email');
      expect(publicData).not.toHaveProperty('roles');
      expect(publicData).not.toHaveProperty('id');
      expect((await other.request.get(coverUrl)).status()).toBe(200);
      await setVisibility(page, 'Registered users');
      await other.reload();
      await expect(other.getByRole('heading', { name: 'Profile unavailable' })).toBeVisible();
      expect((await other.request.get(avatarUrl)).status()).toBe(404);
      const visitor = await verifiedAccount(other, request, 'Profile Viewer');
      const bearer = await signIn(other, visitor);
      await other.goto(profilePath);
      await expect(other.getByRole('heading', { name: 'Browser Profile', exact: true })).toBeVisible();
      await expect(other.getByRole('img', { name: 'Profile avatar', exact: true })).toBeVisible();
      await setVisibility(page, 'Private');
      await other.reload();
      await expect(other.getByRole('heading', { name: 'Profile unavailable' })).toBeVisible();
      const headers = { Authorization: `Bearer ${bearer}` };
      expect((await other.request.get(avatarUrl, { headers })).status()).toBe(404);
      const search = await other.request.get(`${users}/search?q=${renamed}`, { headers });
      expect((await search.json()).total).toBe(0);
      await other.goto('/discover');
      await other.getByLabel('Search people', { exact: true }).fill(renamed);
      const results = other.waitForResponse((response) => response.url().includes(`${users}/search?`));
      await other.getByRole('button', { name: 'Search', exact: true }).click();
      expect((await (await results).json()).total).toBe(0);

      await page.goto('/settings/profile');
      const removed = page.waitForResponse((result) => result.url().endsWith(`${users}/me/cover`)
        && result.request().method() === 'DELETE');
      await page.getByRole('button', { name: 'Remove cover', exact: true }).click();
      const dialog = page.getByRole('dialog');
      await dialog.getByRole('button', { name: 'Remove cover', exact: true }).click();
      expect((await removed).status()).toBe(204);
      await page.goto('/profile');
      await expect(page.getByRole('heading', { name: 'Browser Profile', exact: true })).toBeVisible();
      await expect(page.getByRole('img', { name: 'Profile cover', exact: true })).toHaveCount(0);
      await expect(page.getByRole('img', { name: 'Default cover', exact: true })).toBeVisible();
      await page.goto('/settings/profile');
      const avatarRemoved = page.waitForResponse((response) =>
        response.url().endsWith(`${users}/me/avatar`) && response.request().method() === 'DELETE');
      await page.getByRole('button', { name: 'Remove avatar', exact: true }).click();
      await page.getByRole('dialog').getByRole('button', { name: 'Remove avatar', exact: true }).click();
      expect((await avatarRemoved).status()).toBe(204);
      await expect(page.getByText('Avatar removed.', { exact: true })).toBeVisible();
      await page.goto('/profile');
      await expect(page.getByRole('heading', { name: 'Browser Profile', exact: true })).toBeVisible();
      await expect(page.getByRole('img', { name: 'Profile avatar', exact: true })).toHaveCount(0);
    });
    expect(errors).toEqual([]);
  } finally {
    await viewer.close();
  }
});

test('real deactivation rejects the wrong password and ends the session', async ({ page, request }) => {
  const errors = [];
  monitor(page, errors);
  const account = await verifiedAccount(page, request, 'Deactivation Fixture');
  const access = await signIn(page, account);
  await setVisibility(page, 'Public');
  expect((await request.get(`${users}/by-username/${account.username}`)).status()).toBe(200);
  await page.goto('/settings/account');
  await page.getByRole('button', { name: 'Deactivate account', exact: true }).click();
  const dialog = page.getByRole('dialog');
  const confirm = dialog.getByRole('button', { name: 'Deactivate account', exact: true });
  await dialog.getByLabel('Current password', { exact: true }).fill('wrong test password');
  const path = `${users}/me/deactivate`;
  const rejected = page.waitForResponse((response) => response.url().endsWith(path));
  await confirm.click();
  expect((await rejected).status()).toBe(401);
  await expect(dialog.getByRole('alert')).toBeVisible();
  await dialog.getByLabel('Current password', { exact: true }).fill(account.password);
  const accepted = page.waitForResponse((response) => response.url().endsWith(path));
  await confirm.click();
  expect((await accepted).status()).toBe(204);
  await expect(page).toHaveURL(/\/login/);
  expect((await request.get(`${auth}/me`, { headers: { Authorization: `Bearer ${access}` } })).status()).toBe(401);
  await signIn(page, account, 401);
  expect((await request.get(`${users}/by-username/${account.username}`)).status()).toBe(404);
  const search = await request.get(`${users}/search?q=${account.username}`);
  expect((await search.json()).total).toBe(0);
  expect(errors).toEqual([]);
});
