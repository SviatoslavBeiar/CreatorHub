const { readFile } = require('node:fs/promises');
const path = require('node:path');
const { expect, test } = require('@playwright/test');
const { imageFixture, signIn, verifiedAccount } = require('../fixtures/account.cjs');

const origin = 'http://127.0.0.1:3300';
const auth = '/api/v1/auth';
const creators = '/api/v1/creators';
const library = `${creators}/me/media`;
const posts = `${creators}/me/posts`;
const documentBytes = Buffer.from('A small synthetic document for the CreatorHub media suite.\n');

function wave() {
  const sampleCount = 24_000;
  const buffer = Buffer.alloc(44 + sampleCount);
  buffer.write('RIFF', 0);
  buffer.writeUInt32LE(36 + sampleCount, 4);
  buffer.write('WAVEfmt ', 8);
  buffer.writeUInt32LE(16, 16);
  buffer.writeUInt16LE(1, 20);
  buffer.writeUInt16LE(1, 22);
  buffer.writeUInt32LE(8000, 24);
  buffer.writeUInt32LE(8000, 28);
  buffer.writeUInt16LE(1, 32);
  buffer.writeUInt16LE(8, 34);
  buffer.write('data', 36);
  buffer.writeUInt32LE(sampleCount, 40);
  buffer.fill(128, 44);
  return buffer;
}

async function browserFixtures(page) {
  const videoPath = path.resolve(__dirname, '../../backend/src/test/resources/media/synthetic-vp8.webm.b64');
  return [
    { category: 'IMAGE', file: { ...await imageFixture(page, 80, 60, '#6d424a'), name: 'studio-image.png' } },
    { category: 'VIDEO', file: { name: 'studio-video.webm', mimeType: 'video/webm', buffer: Buffer.from(await readFile(videoPath, 'utf8'), 'base64') } },
    { category: 'AUDIO', file: { name: 'studio-audio.wav', mimeType: 'audio/wav', buffer: wave() } },
    { category: 'DOCUMENT', file: { name: 'studio-notes.txt', mimeType: 'text/plain', buffer: documentBytes } },
  ];
}

function bearer(token) {
  return { Authorization: `Bearer ${token}` };
}

async function write(request, token, method, url, data, multipart) {
  const csrf = await request.get(`${auth}/csrf`);
  expect(csrf.ok()).toBe(true);
  const { token: masked } = await csrf.json();
  return request.fetch(url, {
    method, data, multipart,
    headers: { Origin: origin, ...bearer(token), 'X-XSRF-TOKEN': masked },
  });
}

async function createCreator(page, request, name) {
  const account = await verifiedAccount(page, request, name);
  const token = await signIn(page, account);
  const slug = account.username.replaceAll('_', '-') + '-media';
  const created = await write(page.request, token, 'POST', `${creators}/onboarding`, {
    slug,
    displayName: name,
    tagline: 'An isolated creator media fixture',
    about: 'Verifies the real library, attachment and delivery workflows.',
    categorySlugs: ['writing'],
    acceptRules: true,
    rulesVersion: 'creator-guidelines-v1',
  });
  expect(created.status()).toBe(201);
  expect((await write(page.request, token, 'POST', `${creators}/me/publish`)).ok()).toBe(true);
  return { token, slug };
}

async function uploadFromLibrary(page, category, file, attached = false) {
  await page.getByRole('combobox', { name: 'Media category', exact: true }).selectOption(category);
  await page.getByLabel('Choose media file', { exact: true }).setInputFiles(file);
  const completed = page.waitForResponse((response) =>
    new URL(response.url()).pathname === library && response.request().method() === 'POST');
  await page.getByRole('button', { name: 'Upload file', exact: true }).click();
  const response = await completed;
  expect(response.status()).toBe(201);
  const asset = await response.json();
  expect(asset.category).toBe(category);
  expect(asset.sizeBytes).toBeGreaterThan(0);
  if (attached) {
    await expect(page.getByRole('region', { name: 'Post attachments', exact: true })
      .getByText(asset.displayName, { exact: true })).toBeVisible();
  } else {
    await expect(page.getByText(`${asset.displayName} is ready.`, { exact: true })).toBeVisible();
  }
  return asset;
}

async function draft(request, token, title, audience) {
  const response = await write(request, token, 'POST', posts, {
    title,
    audience,
    teaser: 'The creator deliberately published this media teaser.',
    content: [{ type: 'paragraph', spans: [{ text: 'Full media test article.' }] }],
  });
  expect(response.status()).toBe(201);
  return response.json();
}

async function setAttachments(request, token, record, assets) {
  const response = await write(request, token, 'PUT', `${posts}/${record.id}/attachments`, {
    version: record.version,
    attachments: assets.map(({ id }) => ({ mediaId: id, caption: 'Fixture caption', altText: 'Studio media fixture' })),
  });
  expect(response.status()).toBe(200);
  return response.json();
}

function publicPost(slug, record) {
  return `${creators}/${slug}/posts/${record.slug}`;
}

function attachmentAccess(slug, record, attachment) {
  return `${publicPost(slug, record)}/media/${attachment.id}/access`;
}

async function publish(request, token, record, version) {
  expect((await write(request, token, 'POST', `${posts}/${record.id}/publish?version=${version}`)).ok()).toBe(true);
}

function observe(page, errors) {
  page.on('pageerror', (error) => errors.push(error.message));
  page.on('console', (message) => {
    if (message.type() === 'error' && !/Failed to load resource.*401/.test(message.text())) {
      errors.push(message.text());
    }
  });
  page.on('response', (response) => {
    const url = new URL(response.url());
    if (response.status() >= 400 && !(response.status() === 401 && url.pathname === `${auth}/refresh`)) {
      errors.push(`${response.status()} ${url.pathname}`);
    }
  });
  page.on('requestfailed', (request) => {
    if (request.failure()?.errorText !== 'net::ERR_ABORTED') {
      errors.push(`${request.failure()?.errorText} ${new URL(request.url()).pathname}`);
    }
  });
}

test('real Media Library, public attachments, playback, seeking and downloads', async ({ page, browser, request }) => {
  test.setTimeout(150_000);
  const errors = [];
  observe(page, errors);
  const owner = await createCreator(page, request, 'Browser Media Studio');
  await page.goto('/studio/media');
  await expect(page.getByRole('heading', { name: 'Media Library', exact: true })).toBeVisible();
  const fixtures = await browserFixtures(page);
  const assets = [];
  for (const { category, file } of fixtures) {
    assets.push(await uploadFromLibrary(page, category, file));
  }
  const quota = await page.request.get(`${library}/quota`, { headers: bearer(owner.token) });
  expect(quota.ok()).toBe(true);
  const usage = await quota.json();
  expect(usage.usedBytes).toBeGreaterThanOrEqual(assets.reduce((total, asset) => total + asset.sizeBytes, 0));
  expect(usage.reservedBytes).toBe(0);
  await page.reload();
  await expect(page.getByText('studio-video.webm', { exact: true }).first()).toBeVisible();

  const created = await draft(page.request, owner.token, 'Media from the studio', 'PUBLIC');
  await page.goto(`/studio/posts/${created.id}/edit`);
  const editor = page.getByRole('region', { name: 'Post attachments', exact: true });
  for (const asset of assets) {
    await editor.getByRole('button', { name: 'Attach media', exact: true }).click();
    await editor.getByRole('button', { name: `Attach ${asset.displayName}`, exact: true }).click();
  }
  await editor.getByRole('button', { name: 'Attach media', exact: true }).click();
  const inlineAsset = await uploadFromLibrary(page, 'DOCUMENT', {
    name: 'draft-extra.txt', mimeType: 'text/plain', buffer: Buffer.from('Uploaded from the draft editor.'),
  }, true);
  await editor.getByRole('textbox', { name: 'Alternative text', exact: true }).fill('Studio media fixture');
  await editor.getByRole('button', { name: 'Move studio-video.webm up', exact: true }).click();
  const attachmentSaved = page.waitForResponse((response) =>
    new URL(response.url()).pathname === `${posts}/${created.id}/attachments`
    && response.request().method() === 'PUT');
  await editor.getByRole('button', { name: 'Save attachments', exact: true }).click();
  const attachmentResponse = await attachmentSaved;
  expect(attachmentResponse.status()).toBe(200);
  const saved = await attachmentResponse.json();
  expect(saved.attachments.map(({ media }) => media.id)).toEqual(
    [assets[1], assets[0], assets[2], assets[3], inlineAsset].map(({ id }) => id),
  );
  await page.goto(`/studio/posts/${created.id}/preview`);
  const preview = page.getByRole('region', { name: 'Attachments', exact: true });
  await expect(preview.getByRole('img', { name: 'Studio media fixture', exact: true })).toBeVisible();
  expect((await request.get(attachmentAccess(owner.slug, created, saved.attachments[0]))).status()).toBe(404);
  await publish(page.request, owner.token, created, saved.version);

  const context = await browser.newContext({ baseURL: origin, colorScheme: 'dark', viewport: { width: 390, height: 844 } });
  try {
    const viewer = await context.newPage();
    observe(viewer, errors);
    await viewer.goto(`/c/${owner.slug}/posts/${created.slug}`);
    const attachments = viewer.getByRole('region', { name: 'Attachments', exact: true });
    const image = attachments.getByRole('img', { name: 'Studio media fixture', exact: true });
    await expect(image).toBeVisible();
    await expect.poll(() => image.evaluate((img) => img.naturalWidth)).toBeGreaterThan(0);
    await expect(viewer.locator('html')).toHaveAttribute('data-theme', 'dark');
    expect(await viewer.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);

    for (const tag of ['video', 'audio']) {
      const element = attachments.locator(tag);
      await expect(element).toBeVisible();
      await expect.poll(() => element.evaluate((player) => player.readyState)).toBeGreaterThanOrEqual(1);
      await element.evaluate(async (player) => {
        await player.play();
        player.pause();
        player.currentTime = 1.5;
      });
      await expect.poll(() => element.evaluate((player) => player.seeking)).toBe(false);
      expect(await element.evaluate((player) => player.currentTime)).toBeCloseTo(1.5, 1);
    }

    const videoUrl = await attachments.locator('video').getAttribute('src');
    const range = await context.request.get(videoUrl, { headers: { Range: 'bytes=0-31' } });
    expect(range.status()).toBe(206);
    expect(range.headers()['content-range']).toMatch(/^bytes 0-31\//);
    expect(await range.body()).toHaveLength(32);

    const downloadPending = viewer.waitForEvent('download');
    await attachments.getByRole('button', { name: 'Download studio-notes.txt', exact: true }).click();
    const download = await downloadPending;
    expect(download.suggestedFilename()).toBe('studio-notes.txt');
    expect(await readFile(await download.path())).toEqual(documentBytes);
    expect(errors).toEqual([]);
  } finally {
    await context.close();
  }
});

test('real follower delivery is revoked, and paid attachments stay concealed', async ({ page, browser, request }) => {
  test.setTimeout(150_000);
  const owner = await createCreator(page, request, 'Protected Media Studio');
  const image = { ...await imageFixture(page, 80, 60, '#504e72'), name: 'follower-private.png' };
  const uploaded = await write(page.request, owner.token, 'POST', library, undefined, { category: 'IMAGE', file: image });
  expect(uploaded.status()).toBe(201);
  const file = await uploaded.json();
  const post = await draft(page.request, owner.token, 'Follower media', 'FOLLOWERS_ONLY');
  const saved = await setAttachments(page.request, owner.token, post, [file]);
  const access = attachmentAccess(owner.slug, post, saved.attachments[0]);
  await publish(page.request, owner.token, post, saved.version);

  const readerContext = await browser.newContext({ baseURL: origin });
  try {
    const reader = await readerContext.newPage();
    const viewer = await verifiedAccount(reader, request, 'Media Viewer');
    const token = await signIn(reader, viewer);
    await reader.goto(`/c/${owner.slug}/posts/${post.slug}`);
    await expect(reader.getByRole('heading', { name: 'This post is locked', exact: true })).toBeVisible();
    const locked = await reader.request.get(publicPost(owner.slug, post), { headers: bearer(token) });
    expect(locked.ok()).toBe(true);
    const lockedDetails = await locked.json();
    expect(lockedDetails).not.toHaveProperty('content');
    expect(lockedDetails).not.toHaveProperty('attachments');
    expect(JSON.stringify(lockedDetails)).not.toContain('follower-private.png');
    expect((await reader.request.get(access, { headers: bearer(token) })).status()).toBe(404);
    expect((await reader.request.get(access.replace(/\/access$/, '/content'))).status()).toBe(404);

    await reader.getByRole('button', { name: 'Follow', exact: true }).click();
    const rendered = reader.getByRole('region', { name: 'Attachments', exact: true })
      .getByRole('img', { name: 'Studio media fixture', exact: true });
    await expect(rendered).toBeVisible();
    await expect.poll(() => rendered.evaluate((img) => img.naturalWidth)).toBeGreaterThan(0);
    const grantedSource = await rendered.getAttribute('src');
    await reader.getByRole('button', { name: 'Unfollow', exact: true }).click();
    await expect(rendered).toHaveCount(0);
    await expect(reader.getByRole('heading', { name: 'This post is locked', exact: true })).toBeVisible();
    expect((await reader.request.get(grantedSource)).status()).toBe(404);
    expect((await reader.request.get(access, { headers: bearer(token) })).status()).toBe(404);

    const paidMedia = await write(page.request, owner.token, 'POST', library, undefined, {
      category: 'DOCUMENT',
      file: { name: 'paid-private.txt', mimeType: 'text/plain', buffer: documentBytes },
    });
    expect(paidMedia.status()).toBe(201);
    const paid = await draft(page.request, owner.token, 'Paid media', 'MEMBERS_ONLY');
    const paidAssets = await setAttachments(page.request, owner.token, paid, [await paidMedia.json()]);
    await publish(page.request, owner.token, paid, paidAssets.version);
    expect((await write(reader.request, token, 'PUT', `${creators}/${owner.slug}/follow`)).status()).toBe(204);
    const paidAccess = attachmentAccess(owner.slug, paid, paidAssets.attachments[0]);
    expect((await reader.request.get(paidAccess, { headers: bearer(token) })).status()).toBe(404);
    const followerPaid = await reader.request.get(publicPost(owner.slug, paid), { headers: bearer(token) });
    expect((await followerPaid.json())).not.toHaveProperty('attachments');
  } finally {
    await readerContext.close();
  }
});
