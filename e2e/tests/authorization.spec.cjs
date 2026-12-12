const { test, expect } = require('@playwright/test');
const { execFileSync } = require('node:child_process');
const { randomUUID } = require('node:crypto');
const { imageFixture } = require('../fixtures/account.cjs');
const { resolve } = require('node:path');

const api = '/api/v1';
const auth = `${api}/auth`;
const frontend = 'http://127.0.0.1:3300';
const inbox = 'http://127.0.0.1:8325';

test.use({ actionTimeout: 10_000 });

function account(displayName) {
  const username = `rbac_${randomUUID().replaceAll('-', '').slice(0, 12)}`;
  return {
    displayName,
    username,
    email: `${username}@example.test`,
    password: `Browser test passphrase ${randomUUID()}`,
  };
}

async function write(request, endpoint, data, { method = 'POST', bearer } = {}) {
  const csrf = await request.get(`${auth}/csrf`);
  expect(csrf.status()).toBe(200);
  const { token } = await csrf.json();
  const headers = { 'X-XSRF-TOKEN': token, Origin: frontend };
  if (bearer) headers.Authorization = `Bearer ${bearer}`;
  return request.fetch(endpoint, { method, headers, data });
}

async function verificationLink(request, email) {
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
  if (!link || new URL(link).origin !== frontend) throw new Error('Verification did not target the isolated frontend');
  return link;
}

async function createFixture(request, user) {
  const registration = await write(request, `${auth}/register`, {
    ...user, passwordConfirmation: user.password,
  });
  expect(registration.status()).toBe(202);
  const link = await verificationLink(request, user.email);
  const token = new URLSearchParams(new URL(link).hash.slice(1)).get('token');
  expect((await write(request, `${auth}/verify-email`, { token })).status()).toBe(204);
}

function bootstrap(project, userId) {
  if (!/^creatorhub-e2e-[a-z0-9][a-z0-9-]*$/.test(project) || !/^[0-9a-f-]{36}$/i.test(userId)) {
    throw new Error('Set CREATORHUB_E2E_BOOTSTRAP_PROJECT to the fresh isolated Compose project');
  }
  const envFile = process.env.CREATORHUB_E2E_ENV_FILE ?? '.local/e2e.env';
  const compose = ['compose', '--env-file', envFile, '-p', project];
  const options = { cwd: resolve(__dirname, '../..'), encoding: 'utf8', windowsHide: true, timeout: 60_000 };
  const stripeHarness = process.env.CREATORHUB_E2E_STRIPE_CONTROL_TOKEN !== undefined;
  const servicePort = stripeHarness ? ['postgres', '5432'] : ['frontend', '8080'];
  const expectedBinding = stripeHarness ? '127.0.0.1:55432' : '127.0.0.1:3300';
  const binding = execFileSync('docker', [...compose, 'port', ...servicePort], options).trim();
  if (binding !== expectedBinding) throw new Error('Bootstrap requires the isolated Compose project');
  try {
    execFileSync('docker', [...compose, 'run', '--rm', '--no-deps', '-e',
      'SPRING_PROFILES_ACTIVE=dev,admin-bootstrap', '-e', 'STRIPE_ENABLED=false', '-e', 'STRIPE_CHECKOUT_ENABLED=false', 'backend',
      `--creatorhub.bootstrap.user-id=${userId}`], options);
  } catch (error) {
    throw new Error(`The isolated administrator bootstrap command failed with exit status ${error.status}`);
  }
}

async function login(page, user, status = 200) {
  await page.goto('/login');
  await page.getByLabel('Email', { exact: true }).fill(user.email);
  await page.getByLabel('Password', { exact: true }).fill(user.password);
  const loginResponse = page.waitForResponse((response) => response.url().endsWith(`${auth}/login`));
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();
  const response = await loginResponse;
  expect(response.status()).toBe(status);
  if (status !== 200) return undefined;
  await expect(page).toHaveURL(/\/dashboard$/);
  return response.json();
}

function monitor(page, errors, expectedDeniedPaths = []) {
  page.on('pageerror', (error) => errors.push(error.message));
  page.on('console', (message) => {
    if (message.type() === 'error' && !/Failed to load resource.*(401|403)/.test(message.text())) {
      errors.push(message.text());
    }
  });
  page.on('response', (response) => {
    const path = new URL(response.url()).pathname;
    if (response.status() < 400) return;
    if (response.status() === 401 && [`${auth}/refresh`, ...expectedDeniedPaths].includes(path)) return;
    errors.push(`${response.status()} ${path}`);
  });
  page.on('requestfailed', (request) => {
    if (request.failure()?.errorText !== 'net::ERR_ABORTED') {
      errors.push(`${request.failure()?.errorText} ${new URL(request.url()).pathname}`);
    }
  });
}

function localDateTime(date) {
  return new Date(date.getTime() - date.getTimezoneOffset() * 60_000).toISOString().slice(0, 16);
}

test('real account authorization, administrative operations and moderator boundary', async ({
  page, browser, request, baseURL,
}) => {
  test.setTimeout(180_000);
  const project = process.env.CREATORHUB_E2E_BOOTSTRAP_PROJECT;
  expect(baseURL).toBe(frontend);
  expect(project).toMatch(/^creatorhub-e2e-[a-z0-9][a-z0-9-]*$/);
  const member = account('Ordinary Browser Account');
  const administrator = account('Administrator Browser Account');
  const moderator = account('Moderator Browser Account');
  const errors = [];
  monitor(page, errors, [`${auth}/me`, `${auth}/login`]);
  const adminContext = await browser.newContext({ baseURL, colorScheme: 'light' });
  const moderatorContext = await browser.newContext({ baseURL, colorScheme: 'dark', viewport: { width: 390, height: 844 } });
  try {
    const adminPage = await adminContext.newPage();
    const moderatorPage = await moderatorContext.newPage();
    monitor(adminPage, errors);
    monitor(moderatorPage, errors, [`${auth}/me`]);
    let memberAccess;
    let adminAccess;
    let moderatorId;

    await test.step('A. An ordinary account cannot open administration', async () => {
      await page.goto('/register');
      await page.getByLabel('Display name', { exact: true }).fill(member.displayName);
      await page.getByLabel('Username', { exact: true }).fill(member.username);
      await page.getByLabel('Email', { exact: true }).fill(member.email);
      await page.getByLabel('Password', { exact: true }).fill(member.password);
      await page.getByLabel('Confirm password', { exact: true }).fill(member.password);
      await page.getByRole('button', { name: 'Create account', exact: true }).click();
      await expect(page.getByRole('heading', { name: /check your inbox/i })).toBeVisible();
      await page.goto(await verificationLink(request, member.email));
      await page.getByRole('button', { name: 'Verify email', exact: true }).click();
      await expect(page.getByRole('heading', { name: /email verified/i })).toBeVisible();
      memberAccess = await login(page, member);
      await expect(page.getByRole('link', { name: 'Administration', exact: true })).toHaveCount(0);
      await page.goto('/admin');
      await expect(page.getByRole('heading', { name: 'Access denied', exact: true })).toBeVisible();
      const forbidden = await page.request.get(`${api}/admin/users`, {
        headers: { Authorization: `Bearer ${memberAccess.accessToken}` },
      });
      expect(forbidden.status()).toBe(403);
    });

    await test.step('B. An operator initializes an administrator who can manage accounts', async () => {
      await createFixture(adminPage.request, administrator);
      const initial = await login(adminPage, administrator);
      bootstrap(project, initial.user.id);
      await adminContext.clearCookies();
      adminAccess = await login(adminPage, administrator);
      expect(adminAccess.user.roles).toContain('ADMIN');
      const lastAdministrator = await write(adminPage.request, `${api}/users/me/deactivate`,
        { confirmed: true, currentPassword: administrator.password }, { bearer: adminAccess.accessToken });
      expect(lastAdministrator.status()).toBe(409);
      expect((await lastAdministrator.json()).code).toBe('last_administrator');
      await createFixture(moderatorPage.request, moderator);
      moderatorId = (await login(moderatorPage, moderator)).user.id;

      await adminPage.getByRole('link', { name: 'Administration', exact: true }).click();
      await expect(adminPage).toHaveURL(/\/admin$/);
      await expect(adminPage.getByText('Active accounts', { exact: true })).toBeVisible();
      await expect(adminPage.locator('html')).toHaveAttribute('data-theme', 'light');
      await adminPage.getByRole('link', { name: 'User management', exact: true }).first().click();
      await adminPage.getByLabel('Search accounts').fill(moderator.username);
      await adminPage.getByRole('combobox', { name: /^Role\b/ }).selectOption('USER');
      await adminPage.getByRole('combobox', { name: /^Status\b/ }).selectOption('ACTIVE');
      await adminPage.getByRole('button', { name: 'Apply filters' }).click();
      await adminPage.getByRole('link', { name: moderator.displayName }).click();
      await adminPage.getByRole('button', { name: 'Edit roles' }).click();
      const rolesDialog = adminPage.getByRole('dialog');
      await rolesDialog.getByRole('checkbox', { name: /moderator/i }).check();
      await rolesDialog.getByRole('button', { name: 'Save roles' }).click();
      await expect(rolesDialog).toBeHidden();
      await expect(adminPage.getByText('MODERATOR', { exact: true }).first()).toBeVisible();

      await adminPage.goto(`/admin/users/${memberAccess.user.id}`);
      await adminPage.getByRole('button', { name: 'Suspend account' }).click();
      const suspension = adminPage.getByRole('dialog');
      await suspension.getByLabel('Reason').fill('Browser test account restriction');
      await suspension.getByLabel('Expires at').fill(localDateTime(new Date(Date.now() + 4 * 3_600_000)));
      await suspension.getByRole('button', { name: 'Suspend account' }).click();
      await expect(suspension).toBeHidden();
      await adminPage.getByRole('link', { name: 'Audit logs', exact: true }).first().click();
      await expect(adminPage.getByRole('heading', { name: 'Account suspended', exact: true })).toBeVisible();
    });

    await test.step('C. A restriction invalidates access, refresh and login until restoration', async () => {
      const stale = await page.request.get(`${auth}/me`, {
        headers: { Authorization: `Bearer ${memberAccess.accessToken}` },
      });
      expect(stale.status()).toBe(401);
      expect((await write(page.request, `${auth}/refresh`)).status()).toBe(401);
      await page.goto('/dashboard');
      await expect(page).toHaveURL(/\/login/);
      await login(page, member, 401);

      await adminPage.goto(`/admin/users/${memberAccess.user.id}`);
      await adminPage.getByRole('button', { name: 'Restore account' }).click();
      const restoration = adminPage.getByRole('dialog');
      await restoration.getByLabel('Reason').fill('Browser test restriction reviewed');
      await restoration.getByRole('button', { name: 'Restore account' }).click();
      await expect(restoration).toBeHidden();
      await expect(adminPage.getByRole('button', { name: 'Suspend account' })).toBeVisible();
      memberAccess = await login(page, member);
      expect(memberAccess.user.accountStatus).toBe('ACTIVE');
    });

    await test.step('D. A moderator can manage ordinary accounts only', async () => {
      await moderatorContext.clearCookies();
      const moderatorAccess = await login(moderatorPage, moderator);
      expect(moderatorAccess.user.roles).toContain('MODERATOR');
      await moderatorPage.goto('/moderation');
      await expect(moderatorPage.getByRole('heading', { name: /account moderation/i })).toBeVisible();
      await expect(moderatorPage.getByRole('link', { name: administrator.displayName })).toHaveCount(0);
      await expect(moderatorPage.locator('html')).toHaveAttribute('data-theme', 'dark');
      expect(await moderatorPage.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
      const roles = await write(moderatorPage.request, `${api}/admin/users/${moderatorId}/roles`,
        { roles: ['USER', 'ADMIN'] }, { method: 'PUT', bearer: moderatorAccess.accessToken });
      expect(roles.status()).toBe(403);
      const target = await write(moderatorPage.request,
        `${api}/moderation/users/${adminAccess.user.id}/suspend`,
        { reason: 'Blocked test restriction', expiresAt: new Date(Date.now() + 600_000).toISOString() },
        { bearer: moderatorAccess.accessToken });
      expect(target.status()).toBe(404);
      await moderatorPage.getByLabel('Search accounts').fill(member.username);
      await moderatorPage.getByRole('button', { name: 'Apply filters' }).click();
      await moderatorPage.getByRole('link', { name: member.displayName }).click();
      await expect(moderatorPage.getByRole('button', { name: 'Suspend account' })).toBeVisible();
      await expect(moderatorPage.getByRole('button', { name: 'Ban account' })).toHaveCount(0);
      await expect(moderatorPage.getByRole('button', { name: 'Edit roles' })).toHaveCount(0);
      await moderatorPage.getByRole('button', { name: 'Suspend account' }).click();
      const dialog = moderatorPage.getByRole('dialog');
      await dialog.getByLabel('Reason').fill('Browser test moderator restriction');
      await dialog.getByLabel('Expires at').fill(localDateTime(new Date(Date.now() + 4 * 3_600_000)));
      await dialog.getByRole('button', { name: 'Suspend account' }).click();
      await expect(dialog).toBeHidden();
      await expect(moderatorPage.getByText('Browser test moderator restriction')).toBeVisible();
    });

    await test.step('E. Creator ownership and media respect administrative restrictions', async () => {
      await page.context().clearCookies();
      const fixture = account('Restricted Creator Fixture');
      await createFixture(page.request, fixture);
      const creator = await login(page, fixture);
      const slug = fixture.username.replaceAll('_', '-');
      const profile = {
        slug, displayName: fixture.displayName, tagline: 'An isolated creator fixture',
        about: 'Used to verify creator publication under an account restriction.',
        categorySlugs: ['technology'], acceptRules: true, rulesVersion: 'creator-guidelines-v1',
      };
      expect((await write(page.request, `${api}/creators/onboarding`, profile,
        { bearer: creator.accessToken })).status()).toBe(201);
      const csrf = await page.request.get(`${auth}/csrf`);
      const picture = await imageFixture(page, 256, 256, '#a35b4f');
      const mediaUpload = await page.request.post(`${api}/creators/me/avatar`, {
        multipart: { file: picture },
        headers: {
          Authorization: `Bearer ${creator.accessToken}`, Origin: frontend,
          'X-XSRF-TOKEN': (await csrf.json()).token,
        },
      });
      expect(mediaUpload.status()).toBe(200);
      const { url } = await mediaUpload.json();
      expect((await write(page.request, `${api}/creators/me/publish`, undefined,
        { bearer: creator.accessToken })).status()).toBe(200);
      expect((await request.get(url)).status()).toBe(200);
      expect((await request.get(`${api}/users/by-username/${fixture.username}`)).status()).toBe(404);
      const membershipRoot = `${api}/creators/me/tiers`;
      const publicMemberships = `${api}/creators/${slug}/tiers`;
      const addedTier = await write(page.request, membershipRoot, {
        name: 'Restricted fixture membership',
        description: 'Verifies storefront concealment under an account restriction.',
        benefits: ['Fixture update'],
      }, { bearer: creator.accessToken });
      expect(addedTier.status()).toBe(201);
      const membership = `${membershipRoot}/${(await addedTier.json()).id}`;
      expect((await write(page.request, `${membership}/prices/monthly`, {
        amountMinor: 500, currency: 'EUR', expectedCurrentPriceId: null,
      }, { method: 'PUT', bearer: creator.accessToken })).status()).toBe(200);
      expect((await write(page.request, `${membership}/publish`, undefined,
        { bearer: creator.accessToken })).status()).toBe(200);
      expect((await (await request.get(publicMemberships)).json()).tiers).toHaveLength(1);
      const ownerPosts = `${api}/creators/me/posts`;
      const creatorTimeline = `${api}/creators/${slug}/posts`;
      const createdPost = await write(page.request, ownerPosts, {
        title: 'Restriction fixture post',
        content: [{ type: 'paragraph', spans: [{ text: 'Public only while the creator is eligible.' }] }],
      }, { bearer: creator.accessToken });
      expect(createdPost.status()).toBe(201);
      const post = await createdPost.json();
      expect((await write(page.request, `${ownerPosts}/${post.id}/publish?version=${post.version}`, undefined,
        { bearer: creator.accessToken })).status()).toBe(200);
      const publicPost = `${creatorTimeline}/${post.slug}`;
      expect((await request.get(publicPost)).status()).toBe(200);

      await moderatorContext.clearCookies();
      const other = await login(moderatorPage, moderator);
      expect((await write(moderatorPage.request, `${api}/creators/onboarding`, {
        ...profile, slug: moderator.username.replaceAll('_', '-'),
      }, { bearer: other.accessToken })).status()).toBe(201);
      expect((await write(moderatorPage.request, `${api}/creators/${slug}`, { displayName: 'Unauthorized edit' },
        { method: 'PATCH', bearer: other.accessToken })).status()).toBe(403);

      const target = `${api}/admin/users/${creator.user.id}`;
      expect((await write(adminPage.request, `${target}/suspend`, {
        reason: 'Creator publication restriction fixture',
        expiresAt: new Date(Date.now() + 600_000).toISOString(),
      }, { bearer: adminAccess.accessToken })).status()).toBe(200);
      const bearer = { Authorization: `Bearer ${creator.accessToken}` };
      expect((await page.request.get(`${api}/creators/me`, { headers: bearer })).status()).toBe(401);
      expect((await page.request.get(membershipRoot, { headers: bearer })).status()).toBe(401);
      expect((await page.request.get(ownerPosts, { headers: bearer })).status()).toBe(401);
      expect((await request.get(creatorTimeline)).status()).toBe(404);
      expect((await request.get(publicPost)).status()).toBe(404);
      expect((await request.get(publicMemberships)).status()).toBe(404);
      expect((await request.get(url)).status()).toBe(404);
      expect((await request.get(`${api}/creators/${slug}`)).status()).toBe(404);
      const hidden = await request.get(`${api}/creators?q=${slug}`);
      expect((await hidden.json()).total).toBe(0);
      expect((await write(adminPage.request, `${target}/restore`, {
        reason: 'Restore isolated creator publication fixture',
      }, { bearer: adminAccess.accessToken })).status()).toBe(200);
      expect((await request.get(`${api}/creators/${slug}`)).status()).toBe(200);
      expect((await request.get(url)).status()).toBe(200);
      expect((await (await request.get(publicMemberships)).json()).tiers).toHaveLength(1);
      expect((await request.get(publicPost)).status()).toBe(200);
    });
    expect(errors).toEqual([]);
  } finally {
    await Promise.all([adminContext.close(), moderatorContext.close()]);
  }
});
