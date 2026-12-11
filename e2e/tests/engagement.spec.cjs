const { test, expect } = require('@playwright/test');
const { randomUUID } = require('node:crypto');
const { verifiedAccount, signIn } = require('../fixtures/account.cjs');

const api = '/api/v1';
const studio = api + '/creators/me/posts';
const origin = process.env.CREATORHUB_E2E_URL ?? 'http://127.0.0.1:3300';
const commentBody = 'This discussion keeps <script>literal text</script>.';
const editedBody = 'An edited comment shown after reload.';
const premiumBody = 'The paid discussion must stay out of an unauthorized DOM.';

async function write(request, path, token, body, method = 'POST') {
  const csrf = await request.get(api + '/auth/csrf');
  expect(csrf.ok()).toBe(true);
  return request.fetch(path, {
    method,
    headers: {
      Origin: origin,
      Authorization: 'Bearer ' + token,
      'X-XSRF-TOKEN': (await csrf.json()).token,
    },
    data: body,
  });
}

async function publishedPost(request, token, title, audience) {
  const draft = await write(request, studio, token, {
    title,
    audience,
    teaser: 'The public preview is still visible.',
    content: [{ type: 'paragraph', spans: [{ text: 'Post content used for engagement verification.' }] }],
  });
  expect(draft.status()).toBe(201);
  const { id, version } = await draft.json();
  const publish = await write(request, `${studio}/${id}/publish?version=${version}`, token);
  expect(publish.status()).toBe(200);
  return publish.json();
}

function watch(page, issues) {
  page.on('pageerror', (error) => issues.push(error.message));
  page.on('response', (response) => {
    const path = new URL(response.url()).pathname;
    if (response.status() >= 400 && !(response.status() === 401 && path === api + '/auth/refresh')) {
      issues.push(`${response.status()} ${path}`);
    }
  });
  page.on('requestfailed', (request) => {
    if (request.failure()?.errorText !== 'net::ERR_ABORTED') {
      issues.push(`${request.failure()?.errorText} ${new URL(request.url()).pathname}`);
    }
  });
}

async function save(page, postId) {
  const saved = page.waitForResponse((response) =>
    new URL(response.url()).pathname === `${api}/posts/${postId}/bookmark` &&
    response.request().method() === 'PUT');
  await page.getByRole('button', { name: 'Save post', exact: true }).click();
  expect((await saved).status()).toBe(204);
  await expect(page.getByRole('button', { name: 'Remove bookmark', exact: true })).toBeVisible();
}

test('public discussion, creator moderation and private Saved Posts through the browser', async ({ browser, page, request, baseURL }) => {
  test.setTimeout(150_000);
  const errors = [];
  watch(page, errors);
  const owner = await verifiedAccount(page, request, 'Engagement Studio');
  const token = await signIn(page, owner);
  const slug = owner.username.replaceAll('_', '-') + '-engagement';
  const onboard = await write(page.request, api + '/creators/onboarding', token, {
    slug,
    displayName: 'Engagement Studio',
    tagline: 'An isolated creator writing fixture',
    about: 'Verify discussion through the browser and public API.',
    categorySlugs: ['writing'],
    acceptRules: true,
    rulesVersion: 'creator-guidelines-v1',
  });
  expect(onboard.status()).toBe(201);
  expect((await write(page.request, api + '/creators/me/publish', token)).status()).toBe(200);
  const story = await publishedPost(page.request, token, 'Public engagement notes', 'PUBLIC');
  const paid = await publishedPost(page.request, token, 'Paid engagement notes', 'MEMBERS_ONLY');
  const storyURL = `/c/${slug}/posts/${story.slug}`;
  const paidURL = `/c/${slug}/posts/${paid.slug}`;
  const storyComments = `${api}/posts/${story.id}/comments`;
  const paidComments = `${api}/posts/${paid.id}/comments`;
  expect((await write(page.request, paidComments, token, { id: randomUUID(), body: premiumBody })).status()).toBe(201);
  expect((await request.get(paidComments)).status()).toBe(404);
  const context = await browser.newContext({ baseURL, colorScheme: 'dark', viewport: { width: 390, height: 844 } });
  try {
    const reader = await context.newPage();
    watch(reader, errors);
    await reader.goto(storyURL);
    await expect(reader.getByRole('region', { name: 'Discussion' })).toBeVisible();
    await expect(reader.getByRole('textbox', { name: 'Write a comment' })).toHaveCount(0);
    const account = await verifiedAccount(reader, request, 'Community Reader');
    const readerToken = await signIn(reader, account);
    await reader.goto(storyURL);
    await reader.getByRole('textbox', { name: 'Write a comment' }).fill(commentBody);
    await reader.getByRole('button', { name: 'Post comment', exact: true }).click();
    await expect(reader.getByText(commentBody, { exact: true })).toBeVisible();
    const reply = (body) => reader.locator('article').filter({ has: reader.getByText(body, { exact: true }) }).last();
    await reply(commentBody).getByRole('button', { name: 'Edit', exact: true }).click();
    await reader.getByRole('textbox', { name: 'Edit comment', exact: true }).fill(editedBody);
    await reader.getByRole('button', { name: 'Save changes', exact: true }).click();
    await expect(reader.getByText(editedBody, { exact: true })).toBeVisible();
    await reply(editedBody).getByRole('button', { name: 'Reply', exact: true }).click();
    await reader.getByRole('textbox', { name: 'Write a reply', exact: true }).fill('This reply stays in the root thread.');
    await reader.getByRole('button', { name: 'Post reply', exact: true }).click();
    await expect.poll(async () => (await (await request.get(storyComments)).json()).items[0]?.replyCount).toBe(1);
    await reader.reload();
    await expect(reader.getByText(editedBody, { exact: true })).toBeVisible();
    await reader.getByRole('button', { name: 'View replies (1)', exact: true }).click();
    await expect(reader.getByText('This reply stays in the root thread.', { exact: true })).toBeVisible();
    await reader.getByRole('button', { name: 'Like post', exact: true }).click();
    await expect(reader.getByRole('button', { name: 'Unlike post', exact: true })).toBeVisible();
    await reader.getByRole('button', { name: 'Unlike post', exact: true }).click();
    await expect(reader.getByRole('button', { name: 'Like post', exact: true })).toBeVisible();
    await reply(editedBody).getByRole('button', { name: 'Like comment', exact: true }).first().click();
    await expect(reply(editedBody).getByRole('button', { name: 'Unlike comment', exact: true })).toBeVisible();
    await reply(editedBody).getByRole('button', { name: 'Unlike comment', exact: true }).click();
    await save(reader, story.id);

    await reader.goto(paidURL);
    await expect(reader.getByRole('heading', { name: 'This post is locked' })).toBeVisible();
    await expect(reader.getByText(premiumBody, { exact: true })).toHaveCount(0);
    await expect(reader.getByRole('textbox', { name: 'Write a comment' })).toHaveCount(0);
    expect((await reader.request.get(paidComments, { headers: { Authorization: 'Bearer ' + readerToken } })).status()).toBe(404);
    await save(reader, paid.id);
    await reader.goto('/saved');
    await expect(reader.getByRole('heading', { name: 'Saved posts', exact: true })).toBeVisible();
    await expect(reader.getByRole('link', { name: story.title, exact: true })).toBeVisible();
    const paidCard = reader.locator('article').filter({ has: reader.getByRole('link', { name: paid.title, exact: true }) });
    await expect(paidCard).toContainText('Locked');
    await paidCard.getByRole('button', { name: 'Remove bookmark', exact: true }).click();
    await expect(paidCard).toHaveCount(0);
    await reader.reload();
    await expect(reader.getByRole('link', { name: story.title, exact: true })).toBeVisible();
    await expect(reader.getByRole('link', { name: paid.title, exact: true })).toHaveCount(0);
    await expect(reader.locator('html')).toHaveAttribute('data-theme', 'dark');
    expect(await reader.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);

    const otherText = 'Owner notes for the pinned discussion.';
    expect((await write(page.request, storyComments, token, { id: randomUUID(), body: otherText })).status()).toBe(201);
    await page.goto(storyURL);
    const byText = (body) => page.locator('article').filter({ has: page.getByText(body, { exact: true }) }).last();
    await byText(editedBody).getByRole('button', { name: 'Pin comment', exact: true }).click();
    await expect(byText(editedBody).getByText('Pinned', { exact: true })).toBeVisible();
    await byText(otherText).getByRole('button', { name: 'Pin comment', exact: true }).click();
    await expect(byText(otherText).getByText('Pinned', { exact: true })).toBeVisible();
    await byText(editedBody).getByRole('button', { name: 'Hide comment', exact: true }).click();
    await page.getByRole('dialog').getByRole('button', { name: 'Hide comment', exact: true }).click();
    await expect(page.getByText(editedBody, { exact: true })).toHaveCount(0);
    await reader.goto(storyURL);
    await expect(reader.getByText(otherText, { exact: true })).toBeVisible();
    await expect(reader.getByText(editedBody, { exact: true })).toHaveCount(0);
    await page.getByRole('button', { name: 'Restore comment', exact: true }).click();
    await expect(page.getByText(editedBody, { exact: true })).toBeVisible();
    await reader.reload();
    await reply(editedBody).getByRole('button', { name: 'Delete', exact: true }).click();
    await reader.getByRole('dialog').getByRole('button', { name: 'Delete comment', exact: true }).click();
    await expect(reader.getByText('Comment deleted', { exact: true })).toBeVisible();
    await expect(reader.getByText(editedBody, { exact: true })).toHaveCount(0);
    await reader.getByRole('button', { name: 'View replies (1)', exact: true }).click();
    await expect(reader.getByText('This reply stays in the root thread.', { exact: true })).toBeVisible();

    await page.goto('/saved');
    await expect(page.getByRole('link', { name: story.title, exact: true })).toHaveCount(0);
    const withdrawn = await write(page.request, `${studio}/${story.id}/unpublish?version=${story.version}`, token);
    expect(withdrawn.status()).toBe(200);
    await reader.goto('/saved');
    const unavailable = reader.locator('article').filter({ has: reader.getByRole('heading', { name: 'Post unavailable' }) });
    await expect(unavailable).toBeVisible();
    await expect(reader.getByRole('link', { name: story.title, exact: true })).toHaveCount(0);
    await unavailable.getByRole('button', { name: 'Remove bookmark', exact: true }).click();
    await expect(reader.getByRole('heading', { name: 'No saved posts yet' })).toBeVisible();
    expect(errors).toEqual([]);
  } finally {
    await context.close();
  }
});
