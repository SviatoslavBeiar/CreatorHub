const { test, expect } = require('@playwright/test');
const { randomUUID } = require('node:crypto');

const inbox = process.env.CREATORHUB_E2E_MAILPIT ?? 'http://127.0.0.1:8325';
const auth = '/api/v1/auth';

async function emailLink(request, email, path) {
  let messageId;
  await expect.poll(async () => {
    const result = await request.get(`${inbox}/api/v1/messages`);
    expect(result.ok()).toBe(true);
    const { messages } = await result.json();
    messageId = messages.find((message) => message.To.some((recipient) => recipient.Address === email)
      && (path === 'verify-email' ? /verif/i : /reset/i).test(message.Subject))?.ID;
    return Boolean(messageId);
  }, { timeout: 15_000 }).toBe(true);
  const message = await request.get(`${inbox}/api/v1/message/${messageId}`);
  expect(message.ok()).toBe(true);
  const { Text, HTML } = await message.json();
  expect(HTML).toContain('CreatorHub');
  const link = Text.match(new RegExp(`https?://[^\\s]+/${path}#token=[A-Za-z0-9_-]+`))?.[0];
  expect(Boolean(link)).toBe(true);
  return link;
}

async function signIn(page, email, password, expected) {
  await page.getByLabel('Email', { exact: true }).fill(email);
  await page.getByLabel('Password', { exact: true }).fill(password);
  const response = page.waitForResponse((response) => response.url().endsWith(`${auth}/login`));
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();
  expect((await response).status()).toBe(expected);
}

test('real registration, email verification, refresh, reset, and logout', async ({ page, browser, request }) => {
  const username = `e2e_${randomUUID().replaceAll('-', '').slice(0, 12)}`;
  const email = `${username}@example.test`;
  const password = `A unique passphrase ${randomUUID()}`;
  const newPassword = `A replacement passphrase ${randomUUID()}`;
  const errors = [];
  page.on('pageerror', (error) => errors.push(error.message));
  page.on('console', (message) => {
    if (message.type() !== 'error') return;
    if (/Failed to load resource.*401/.test(message.text())) return;
    errors.push(message.text());
  });
  page.on('response', (response) => {
    const path = new URL(response.url()).pathname;
    if (response.status() === 401 && [`${auth}/refresh`, `${auth}/login`].includes(path)) return;
    if (response.status() >= 400) errors.push(`${response.status()} ${path}`);
  });
  page.on('requestfailed', (request) => {
    if (request.failure()?.errorText !== 'net::ERR_ABORTED') {
      errors.push(`${request.failure()?.errorText} ${new URL(request.url()).pathname}`);
    }
  });

  await page.goto('/dashboard');
  await expect(page).toHaveURL(/\/login/);
  await page.goto('/register');
  await page.getByLabel('Display name', { exact: true }).fill('Browser Test');
  await page.getByLabel('Username', { exact: true }).fill(username);
  await page.getByLabel('Email', { exact: true }).fill(email);
  await page.getByLabel('Password', { exact: true }).fill(password);
  await page.getByLabel('Confirm password', { exact: true }).fill(password);
  await page.getByRole('button', { name: 'Create account', exact: true }).click();
  await expect(page.getByRole('heading', { name: /check your inbox/i })).toBeVisible();
  await page.goto('/login');
  await signIn(page, email, password, 401);
  await page.goto(await emailLink(request, email, 'verify-email'));
  await page.getByRole('button', { name: 'Verify email', exact: true }).click();
  await expect(page.getByRole('heading', { name: /email verified/i })).toBeVisible();
  expect(new URL(page.url()).hash).toBe('');

  await page.goto('/login');
  await signIn(page, email, password, 200);
  await expect(page).toHaveURL(/\/dashboard$/);
  await expect(page.getByRole('heading', { name: /welcome, browser test/i })).toBeVisible();
  const cookie = (await page.context().cookies()).find(({ name }) => name === 'CH-REFRESH');
  expect(cookie?.httpOnly).toBe(true);
  expect(cookie?.path).toBe(auth);
  expect(await page.evaluate(() => [...Object.keys(localStorage), ...Object.keys(sessionStorage)]
    .some((key) => /token|session/i.test(key)))).toBe(false);

  const refresh = page.waitForResponse((response) => response.url().endsWith(`${auth}/refresh`));
  await page.reload();
  expect((await refresh).status()).toBe(200);
  await expect(page.getByRole('heading', { name: /welcome, browser test/i })).toBeVisible();
  await page.goto('/settings/sessions');
  await expect(page.getByText('Current session', { exact: true })).toBeVisible();

  const secondDevice = await browser.newContext({ baseURL: new URL(page.url()).origin });
  try {
    const secondPage = await secondDevice.newPage();
    await secondPage.goto('/login');
    await signIn(secondPage, email, password, 200);
    await expect(secondPage).toHaveURL(/\/dashboard$/);
    await page.reload();
    const sessionRows = page.locator('.session-list > li');
    await expect(sessionRows).toHaveCount(2);
    await sessionRows.filter({ hasNotText: 'Current session' })
      .getByRole('button', { name: 'Revoke session' }).click();
    await page.getByRole('dialog').getByRole('button', { name: 'Revoke session' }).click();
    await expect(sessionRows).toHaveCount(1);
    await secondPage.reload();
    await expect(secondPage).toHaveURL(/\/login/);
  } finally {
    await secondDevice.close();
  }

  const recovery = await browser.newContext({ baseURL: new URL(page.url()).origin });
  try {
    const resetPage = await recovery.newPage();
    await resetPage.goto('/forgot-password');
    await resetPage.getByLabel('Email', { exact: true }).fill(email);
    await resetPage.getByRole('button', { name: 'Send reset link' }).click();
    await resetPage.goto(await emailLink(request, email, 'reset-password'));
    await resetPage.getByLabel('New password', { exact: true }).fill(newPassword);
    await resetPage.getByLabel('Confirm password', { exact: true }).fill(newPassword);
    await resetPage.getByRole('button', { name: 'Reset password', exact: true }).click();
    await expect(resetPage.getByRole('heading', { name: /password reset/i })).toBeVisible();
  } finally {
    await recovery.close();
  }

  await page.reload();
  await expect(page).toHaveURL(/\/login/);
  await signIn(page, email, password, 401);
  await signIn(page, email, newPassword, 200);
  await expect(page).toHaveURL(/\/(dashboard|settings\/sessions)$/);
  await page.getByRole('button', { name: 'Account menu' }).click();
  const logout = page.waitForResponse((response) => response.url().endsWith(`${auth}/logout`));
  await page.getByRole('button', { name: 'Sign out', exact: true }).click();
  expect((await logout).status()).toBe(204);
  await expect(page).toHaveURL(/\/login/);
  await page.goto('/dashboard');
  await expect(page).toHaveURL(/\/login/);
  expect(errors).toEqual([]);
});

test('mobile navigation and invalid verification stay usable', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await page.emulateMedia({ colorScheme: 'light' });
  await page.goto('/');
  await expect(page.getByRole('link', { name: /join creatorhub/i }).first()).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
  await page.getByRole('button', { name: 'Dark mode' }).click();
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark');
  await page.reload();
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark');
  await page.goto('/verify-email#token=invalid');
  await page.getByRole('button', { name: 'Verify email', exact: true }).click();
  await expect(page.getByRole('alert')).toBeVisible();
  expect(new URL(page.url()).hash).toBe('');
});
