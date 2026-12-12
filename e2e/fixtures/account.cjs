const { expect } = require('@playwright/test');
const { randomUUID } = require('node:crypto');

const auth = '/api/v1/auth';
const inbox = process.env.CREATORHUB_E2E_MAILPIT ?? 'http://127.0.0.1:8325';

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
  const registered = page.waitForResponse((response) =>
    new URL(response.url()).pathname === `${auth}/register` && response.request().method() === 'POST');
  await page.getByRole('button', { name: 'Create account', exact: true }).click();
  expect((await registered).status()).toBe(202);
  await expect(page.getByRole('heading', { name: /check your inbox/i })).toBeVisible({ timeout: 15_000 });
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

async function signIn(page, account, expected = 200, destination = /\/dashboard$/) {
  await page.goto('/login');
  await page.getByLabel('Email', { exact: true }).fill(account.email);
  await page.getByLabel('Password', { exact: true }).fill(account.password);
  const login = page.waitForResponse((response) => response.url().endsWith(`${auth}/login`));
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();
  const response = await login;
  expect(response.status()).toBe(expected);
  if (expected !== 200) return undefined;
  await expect(page).toHaveURL(destination);
  return (await response.json()).accessToken;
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

module.exports = { verifiedAccount, signIn, imageFixture };
