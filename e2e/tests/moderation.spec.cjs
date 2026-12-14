const { test, expect } = require('@playwright/test');
const { execFileSync } = require('node:child_process');
const { basename, dirname, resolve } = require('node:path');
const { signIn, verifiedAccount } = require('../fixtures/account.cjs');

const origin = 'http://127.0.0.1:3300';
const api = '/api/v1';
const cases = `${api}/moderation/cases`;
const reports = `${api}/reports`;
const overview = `${api}/admin/overview`;
const financial = `${api}/admin/financial-overview`;
const ownerPosts = `${api}/creators/me/posts`;
const bookmarks = `${api}/users/me/bookmarks`;
const feed = `${api}/feed/following`;
const title = 'Moderation browser fixture';
const articleText = 'This synthetic public article exercises the platform visibility boundary.';
const reportText = 'A synthetic report explanation visible to staff only.';
const hiddenReason = 'The moderator recorded an isolated platform visibility decision.';
const restoredReason = 'The moderator completed review and removed the platform restriction.';

function authorization(token) {
  return { Authorization: `Bearer ${token}` };
}

async function write(request, endpoint, accessToken, data, method = 'POST') {
  const csrf = await request.get(`${api}/auth/csrf`);
  expect(csrf.status()).toBe(200);
  const { token } = await csrf.json();
  return request.fetch(endpoint, {
    method,
    headers: { ...authorization(accessToken), Origin: origin, 'X-XSRF-TOKEN': token },
    data,
  });
}

async function json(responsePromise, status = 200) {
  const response = await responsePromise;
  expect(response.status(), new URL(response.url()).pathname).toBe(status);
  return response.json();
}

async function fixtureAccount(page, request, name) {
  const credentials = await verifiedAccount(page, request, name);
  const token = await signIn(page, credentials);
  const account = await json(request.get(`${api}/auth/me`, { headers: authorization(token) }));
  return { credentials, token, id: account.id };
}

function assignFixtureRoles(admin, moderator) {
  const project = process.env.CREATORHUB_E2E_BOOTSTRAP_PROJECT;
  const root = resolve(__dirname, '../..');
  const envFile = resolve(root, process.env.CREATORHUB_E2E_ENV_FILE ?? '.local/e2e.env');
  const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
  if (!/^creatorhub-e2e-[a-z0-9][a-z0-9-]*$/.test(project) || dirname(envFile) !== resolve(root, '.local')
      || basename(envFile).toLowerCase() === 'runtime.env'
      || !uuid.test(admin.id) || !uuid.test(moderator.id) || admin.id === moderator.id) {
    throw new Error('Role fixtures require distinct synthetic accounts and a dedicated isolated Compose project.');
  }
  const compose = ['compose', '--env-file', envFile, '-p', project];
  const options = { cwd: root, encoding: 'utf8', windowsHide: true, timeout: 20_000 };
  const binding = execFileSync('docker', [...compose, 'port', 'postgres', '5432'], options).trim();
  if (binding !== '127.0.0.1:55432') throw new Error('Role fixtures require isolated PostgreSQL on port 55432.');
  const container = execFileSync('docker', [...compose, 'ps', '-q', 'postgres'], options).trim();
  if (!/^[0-9a-f]{64}$/.test(container)) throw new Error('Could not identify the isolated PostgreSQL container.');
  const labels = execFileSync('docker', ['inspect', '--format',
    '{{index .Config.Labels "com.docker.compose.project"}}/{{index .Config.Labels "com.docker.compose.service"}}',
    container], options).trim();
  if (labels !== `${project}/postgres`) throw new Error('Unexpected PostgreSQL project identity.');

  // Both active accounts must come from this suite's browser registration, or nothing is inserted.
  const sql = `
    WITH requested(user_id, role_name) AS (
      VALUES ('${admin.id}'::uuid, 'ADMIN'), ('${moderator.id}'::uuid, 'MODERATOR')
    ), verified AS (
      SELECT u.id AS user_id, r.id AS role_id
      FROM requested q JOIN users u ON u.id = q.user_id JOIN roles r ON r.name = q.role_name
      WHERE u.username ~ '^profile_[0-9a-f]{12}$' AND u.email COLLATE "C" = (u.username || '@example.test')
        AND u.status = 'ACTIVE'
    ), inserted AS (
      INSERT INTO user_roles(user_id, role_id)
      SELECT user_id, role_id FROM verified WHERE (SELECT count(*) FROM verified) = 2
      RETURNING user_id
    )
    SELECT count(*) FROM inserted;
  `;
  const count = execFileSync('docker', ['exec', '-i', container, 'sh', '-c',
    'exec psql -qXAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"'], { ...options, input: sql });
  expect(count.trim(), 'exactly the two test staff fixtures were assigned roles').toBe('2');
}

async function postTransition(request, token, post, transition) {
  return json(write(request, `${ownerPosts}/${post.id}/${transition}?version=${post.version}`, token));
}

async function ownerNotice(page, request, token, kind, message, excluded) {
  const headers = authorization(token);
  let matches;
  await expect.poll(async () => {
    const inbox = await json(request.get(`${api}/users/me/notifications`, { headers }));
    matches = inbox.items.filter((item) => item.kind === kind);
    return matches.length;
  }, { timeout: 25_000 }).toBe(1);
  expect(JSON.stringify(matches)).not.toContain(excluded.reporterId);
  expect(JSON.stringify(matches)).not.toContain(reportText);
  expect(JSON.stringify(matches)).not.toContain(excluded.reason);
  await page.goto('/notifications');
  await expect(page.getByText(message, { exact: true })).toBeVisible();
}

async function staffAction(page, action, confirm = action, reason) {
  await page.getByRole('button', { name: action, exact: true }).click();
  const dialog = page.getByRole('dialog', { name: action, exact: true });
  const submit = dialog.getByRole('button', { name: confirm, exact: true });
  if (reason) {
    await expect(submit).toBeDisabled();
    await dialog.locator('textarea').fill(reason);
  }
  await submit.click();
  await expect(dialog).toBeHidden();
}

test('reports, staff visibility decisions, notifications, and administrator summaries', async ({ browser, page, request, baseURL }) => {
  test.setTimeout(240_000);
  expect(baseURL).toBe(origin);
  const guest = await browser.newContext({ baseURL });
  const ownerContext = await browser.newContext({ baseURL });
  const moderatorContext = await browser.newContext({ baseURL, colorScheme: 'dark', viewport: { width: 390, height: 844 } });
  const adminContext = await browser.newContext({ baseURL, colorScheme: 'light' });
  try {
    const ownerPage = await ownerContext.newPage();
    const moderatorPage = await moderatorContext.newPage();
    const adminPage = await adminContext.newPage();
    const owner = await fixtureAccount(ownerPage, request, 'Moderation Fixture Creator');
    const reporter = await fixtureAccount(page, request, 'Moderation Fixture Reporter');
    const admin = await fixtureAccount(adminPage, request, 'Moderation Fixture Administrator');
    const moderator = await fixtureAccount(moderatorPage, request, 'Moderation Fixture Moderator');
    assignFixtureRoles(admin, moderator);
    await adminPage.reload();
    await moderatorPage.reload();

    const slug = owner.credentials.username.replaceAll('_', '-') + '-case';
    const timeline = `${api}/creators/${slug}/posts`;
    const reporterHeaders = authorization(reporter.token);
    const adminHeaders = authorization(admin.token);
    const moderatorHeaders = authorization(moderator.token);
    const ownerHeaders = authorization(owner.token);
    const adminCurrent = () => json(request.get(overview, { headers: adminHeaders }));
    await json(write(request, `${api}/creators/onboarding`, owner.token, {
      slug, displayName: 'Moderation Fixture Creator', tagline: 'An isolated moderation example',
      about: 'Synthetic storefront for browser isolation assertions.', categorySlugs: ['writing'],
      acceptRules: true, rulesVersion: 'creator-guidelines-v1',
    }), 201);
    await json(write(request, `${api}/creators/me/publish`, owner.token));
    const draft = await json(write(request, ownerPosts, owner.token, {
      title, audience: 'PUBLIC', content: [{ type: 'paragraph', spans: [{ text: articleText }] }],
    }), 201);
    const published = await postTransition(request, owner.token, draft, 'publish');
    const publicPost = `${timeline}/${published.slug}`;
    const publicPage = `/c/${slug}/posts/${published.slug}`;
    expect((await write(request, `${api}/creators/${slug}/follow`, reporter.token, undefined, 'PUT')).status()).toBe(204);
    expect((await write(request, `${api}/posts/${published.id}/bookmark`, reporter.token, undefined, 'PUT')).status()).toBe(204);
    const baseline = await adminCurrent();
    let caseId;

    await test.step('A member reports a readable post and receives a private receipt', async () => {
      await page.goto(publicPage);
      await expect(page.getByText(articleText, { exact: true })).toBeVisible();
      const report = page.getByRole('button', { name: 'Report post', exact: true });
      await report.focus();
      await report.press('Enter');
      const dialog = page.getByRole('dialog', { name: 'Report post', exact: true });
      const submit = dialog.getByRole('button', { name: 'Submit report' });
      await expect(submit).toBeDisabled();
      await dialog.locator('select').selectOption('SPAM');
      await dialog.getByLabel('Explanation (optional)').fill(reportText);
      await submit.click();
      await expect(page.getByText('Report submitted.', { exact: false })).toBeVisible();
      await page.getByRole('link', { name: 'View my reports', exact: true }).click();
      const history = page.getByRole('region', { name: 'Report history' });
      await expect(history.getByRole('heading', { name: 'Post report' })).toBeVisible();
      await expect(history.getByText('Open', { exact: true })).toBeVisible();
      await expect(history.getByText(reportText)).toHaveCount(0);
      expect((await json(request.get(reports, { headers: ownerHeaders }))).items).toEqual([]);
      expect((await guest.request.get(publicPost)).status()).toBe(200);
      expect((await adminCurrent()).openCases).toBe(baseline.openCases + 1);
      expect((await request.get(cases, { headers: reporterHeaders })).status()).toBe(403);
      await page.goto('/moderation/cases');
      await expect(page.getByRole('heading', { name: 'Access denied' })).toBeVisible();
    });

    await test.step('A moderator claims the case and restricts only the post visibility', async () => {
      await moderatorPage.goto('/moderation/cases');
      await expect(moderatorPage.getByRole('heading', { name: 'Moderation cases', exact: true })).toBeVisible();
      await moderatorPage.getByRole('searchbox', { name: 'Case, target, or owner ID' }).fill(published.id);
      await moderatorPage.getByRole('button', { name: 'Apply filters' }).click();
      const caseResult = moderatorPage.getByRole('region', { name: 'Moderation case results' });
      const result = await json(request.get(`${cases}?status=OPEN&query=${published.id}`, { headers: moderatorHeaders }));
      expect(result.items).toHaveLength(1);
      caseId = result.items[0].id;
      await caseResult.getByRole('link', { name: `View case ${caseId}` }).click();
      await expect(moderatorPage.getByRole('heading', { name: 'Moderation case', exact: true })).toBeVisible();
      await expect(moderatorPage.getByRole('region', { name: 'Reports in case' }).getByText(reportText)).toBeVisible();
      await staffAction(moderatorPage, 'Assign case', 'Assign to me');
      const caseOverview = moderatorPage.getByRole('region', { name: 'Case overview' });
      await expect(caseOverview.getByText('In review', { exact: true })).toBeVisible();
      expect((await adminCurrent()).inReviewCases).toBe(baseline.inReviewCases + 1);
      await staffAction(moderatorPage, 'Resolve and hide content', 'Resolve and hide content', hiddenReason);
      await expect(caseOverview.getByText('Resolved', { exact: true })).toBeVisible();
      await expect(caseOverview.getByText('Hidden by platform moderation')).toBeVisible();
      expect((await guest.request.get(publicPost)).status()).toBe(404);
      expect((await request.get(publicPost, { headers: reporterHeaders })).status()).toBe(404);
      const filtered = await json(guest.request.get(timeline));
      expect(filtered.items.some((post) => post.id === published.id)).toBe(false);
      const following = await json(request.get(feed, { headers: reporterHeaders }));
      expect(following.items.some((post) => post.id === published.id)).toBe(false);
      const saved = await json(request.get(bookmarks, { headers: reporterHeaders }));
      expect(saved.items).toContainEqual(expect.objectContaining({ postId: published.id, post: null }));
      expect((await adminCurrent()).publishedPosts).toBe(baseline.publishedPosts - 1);
      expect((await request.get(`${cases}/${caseId}`, { headers: ownerHeaders })).status()).toBe(403);
      await ownerNotice(ownerPage, request, owner.token, 'PLATFORM_CONTENT_HIDDEN',
        'Staff restricted the visibility of one of your resources.', { reporterId: reporter.id, reason: hiddenReason });
      await page.goto('/reports');
      await expect(page.getByText('Review completed', { exact: true })).toBeVisible();
      await expect(page.getByText(hiddenReason)).toHaveCount(0);
    });

    await test.step('Restoration preserves an independent creator withdrawal', async () => {
      const studio = await json(request.get(`${ownerPosts}/${published.id}`, { headers: ownerHeaders }));
      expect(studio.status).toBe('PUBLISHED');
      const withdrawn = await postTransition(request, owner.token, studio, 'unpublish');
      const republished = await postTransition(request, owner.token, withdrawn, 'publish');
      expect((await guest.request.get(publicPost)).status()).toBe(404);
      const ownerChoice = await postTransition(request, owner.token, republished, 'unpublish');
      await staffAction(moderatorPage, 'Restore content', 'Restore content', restoredReason);
      await expect(moderatorPage.getByRole('heading', { name: 'Content restored', exact: true })).toBeVisible();
      expect((await guest.request.get(publicPost)).status()).toBe(404);
      expect((await json(request.get(`${ownerPosts}/${published.id}`, { headers: ownerHeaders }))).status).toBe('UNPUBLISHED');
      await ownerNotice(ownerPage, request, owner.token, 'PLATFORM_CONTENT_RESTORED',
        'Staff removed a platform visibility restriction from one of your resources.', { reporterId: reporter.id, reason: restoredReason });
      await postTransition(request, owner.token, ownerChoice, 'publish');
      expect((await guest.request.get(publicPost)).status()).toBe(200);
      expect((await json(request.get(feed, { headers: reporterHeaders }))).items).toContainEqual(expect.objectContaining({ id: published.id }));
      expect(await moderatorPage.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
      await expect(moderatorPage.locator('html')).toHaveAttribute('data-theme', 'dark');
    });

    await test.step('Only administrators can view operational and financial summaries', async () => {
      for (const headers of [reporterHeaders, moderatorHeaders]) {
        expect((await request.get(overview, { headers })).status()).toBe(403);
        expect((await request.get(financial, { headers })).status()).toBe(403);
      }
      await moderatorPage.goto('/admin/finance');
      await expect(moderatorPage.getByRole('heading', { name: 'Access denied' })).toBeVisible();
      const current = await adminCurrent();
      expect(current).toMatchObject({
        openCases: baseline.openCases, inReviewCases: baseline.inReviewCases,
        recentlyResolvedCases: baseline.recentlyResolvedCases + 1, publishedPosts: baseline.publishedPosts,
      });
      expect(current.recentActivity).toContainEqual(expect.objectContaining({ action: 'PLATFORM_CONTENT_RESTORED' }));
      await adminPage.goto('/admin');
      await expect(adminPage.getByRole('heading', { name: 'Administration', exact: true })).toBeVisible();
      const activity = adminPage.getByRole('region', { name: 'Moderation activity' });
      await expect(activity.getByText('Resolved in the last 30 days', { exact: true }).locator('..').locator('dd'))
        .toHaveText(String(current.recentlyResolvedCases));
      await adminPage.getByRole('link', { name: 'View financial overview', exact: true }).click();
      await expect(adminPage.getByRole('heading', { name: 'Financial overview', exact: true })).toBeVisible();
      await expect(adminPage.locator('p[role="status"]')).toContainText('Collections from');
      const finance = await json(request.get(financial, { headers: adminHeaders }));
      if (finance.availability === 'UNAVAILABLE') {
        await expect(adminPage.getByText('Collection history is unavailable.', { exact: true })).toBeVisible();
      }
      if (finance.membershipAvailability === 'UNAVAILABLE') {
        await expect(adminPage.getByText('Current paid membership counts are unavailable.', { exact: true })).toBeVisible();
      }
      if (finance.currencies.length === 0 && finance.availability === 'CURRENT' && finance.membershipAvailability === 'CURRENT') {
        await expect(adminPage.getByText('No recorded collections or active paid memberships.', { exact: true })).toBeVisible();
      }
      for (const { currency } of finance.currencies) {
        await expect(adminPage.getByRole('region', { name: `${currency} financial overview` })).toBeVisible();
      }
      await expect(adminPage.locator('html')).toHaveAttribute('data-theme', 'light');
    });
  } finally {
    await Promise.all([guest.close(), ownerContext.close(), moderatorContext.close(), adminContext.close()]);
  }
});
