const assert = require('node:assert/strict');
const { mkdir, readFile, writeFile } = require('node:fs/promises');
const { join } = require('node:path');

const origin = 'http://127.0.0.1:3500';
const auth = '/api/v1/auth';
const library = '/api/v1/creators/me/media';
const output = join(__dirname, '../../.local/phase20/media');
const creator = 'perf-creator-0001';
const warmupPerOperation = 10;
const samplesPerOperation = 40;
const range = 'bytes=0-4095';

function send(path, options) {
  assert(path.startsWith('/api/v1/') && !path.includes('\\'));
  return fetch(origin + path, { redirect: 'error', signal: AbortSignal.timeout(10_000), ...options });
}

function cookie(response, name) {
  const value = response.headers.getSetCookie().find((item) => item.startsWith(`${name}=`));
  if (!value) throw new Error(`Missing ${name} cookie`);
  return value.split(';', 1)[0];
}

async function csrfHeaders() {
  const response = await send(`${auth}/csrf`);
  assert.equal(response.status, 200);
  return { Origin: origin, Cookie: cookie(response, 'CH-API-XSRF'), 'X-XSRF-TOKEN': (await response.json()).token };
}

async function ownerHeaders() {
  const login = await send(`${auth}/login`, {
    method: 'POST',
    headers: { ...await csrfHeaders(), 'Content-Type': 'application/json' },
    body: JSON.stringify({ email: 'perf_owner@example.test', password: 'CreatorHubPerfLocal-20!' }),
  });
  assert.equal(login.status, 200);
  const headers = { Authorization: `Bearer ${(await login.json()).accessToken}` };
  const profile = await send('/api/v1/creators/me', { headers });
  assert.equal(profile.status, 200);
  assert.equal((await profile.json()).slug, creator);
  return headers;
}

function syntheticWav() {
  const samples = 512 * 1024;
  const audio = Buffer.alloc(44 + samples, 128);
  audio.write('RIFF', 0);
  audio.writeUInt32LE(36 + samples, 4);
  audio.write('WAVEfmt ', 8);
  audio.writeUInt32LE(16, 16);
  audio.writeUInt16LE(1, 20);
  audio.writeUInt16LE(1, 22);
  audio.writeUInt32LE(16000, 24);
  audio.writeUInt32LE(16000, 28);
  audio.writeUInt16LE(1, 32);
  audio.writeUInt16LE(8, 34);
  audio.write('data', 36);
  audio.writeUInt32LE(samples, 40);
  return audio;
}

async function upload(headers, category, filename, mimeType, bytes) {
  const form = new FormData();
  form.set('category', category);
  form.set('file', new Blob([bytes], { type: mimeType }), filename);
  const uploadHeaders = { ...headers, ...await csrfHeaders() };
  const start = performance.now();
  const response = await send(library, { method: 'POST', headers: uploadHeaders, body: form });
  assert.equal(response.status, 201);
  const { id, sizeBytes, hasThumbnail } = await response.json();
  return { id, inputBytes: bytes.length, sizeBytes, hasThumbnail, uploadMs: performance.now() - start };
}

async function fixtures(label, headers) {
  const manifest = join(output, 'fixtures.json');
  try {
    return JSON.parse(await readFile(manifest, 'utf8'));
  } catch (error) {
    if (error.code !== 'ENOENT' || label !== 'baseline') throw error;
  }
  const wav = await upload(headers, 'AUDIO', 'phase20-synthetic.wav', 'audio/wav', syntheticWav());
  const png = Buffer.from(
    'iVBORw0KGgoAAAANSUhEUgAAAFAAAABQCAIAAAABc2X6AAAAdUlEQVR4nO3PAQkAIBDAQNMZwh72N4awP1iA3br7jGp9PwAGBgYGBgYeE3A94HrA9YDrAdcDrgdcD7gecD3gesD1gOsB1wOuB1wPuB5wPeB6wPWA6wHXA64HXA+4HnA94HrA9YDrAdcDrgdcD7gecD3gesD1HilwDpbwMSk7AAAAAElFTkSuQmCC',
    'base64',
  );
  const image = await upload(headers, 'IMAGE', 'phase20-synthetic.png', 'image/png', png);
  assert.equal(image.hasThumbnail, true);
  const assets = { wav, image };
  await writeFile(manifest, JSON.stringify(assets, null, 2), { flag: 'wx' });
  return assets;
}

async function grant(headers, id, variant) {
  const path = `${library}/${id}/${variant === 'thumbnail' ? 'thumbnail' : 'content'}`;
  const response = await send(`${library}/${id}/access?variant=${variant}`, { headers });
  assert.equal(response.status, 200);
  assert.equal((await response.json()).url, path);
  return { path, options: { headers: { Cookie: cookie(response, 'CH-MEDIA') } } };
}

async function measure(operation) {
  for (let i = 0; i < warmupPerOperation; i++) await operation();
  const samplesMs = [];
  for (let i = 0; i < samplesPerOperation; i++) {
    const start = performance.now();
    await operation();
    samplesMs.push(performance.now() - start);
  }
  const sorted = samplesMs.toSorted((a, b) => a - b);
  return {
    averageMs: samplesMs.reduce((sum, item) => sum + item, 0) / samplesMs.length,
    p50Ms: sorted[Math.ceil(sorted.length * 0.5) - 1],
    p95Ms: sorted[Math.ceil(sorted.length * 0.95) - 1],
    errors: 0,
    samplesMs,
  };
}

async function download(path, options, status, expectedBodyBytes, expectedRange) {
  const response = await send(path, options);
  assert.equal(response.status, status);
  if (expectedRange) assert.equal(response.headers.get('content-range'), expectedRange);
  const bytes = Buffer.from(await response.arrayBuffer());
  assert.equal(bytes.length, expectedBodyBytes);
  return bytes;
}

async function main() {
  const label = process.argv[2];
  if (!/^[a-z0-9][a-z0-9-]*$/.test(label ?? '')) throw new Error('Supply a local run label, starting with baseline.');
  await mkdir(output, { recursive: true });
  const headers = await ownerHeaders();
  const { wav, image } = await fixtures(label, headers);
  assert.equal(wav.sizeBytes, syntheticWav().length);
  const audio = await grant(headers, wav.id, 'original');
  const thumbnail = await grant(headers, image.id, 'thumbnail');
  const unauthorized = await send(audio.path);
  assert.equal(unauthorized.status, 404);
  await unauthorized.arrayBuffer();
  const head = await send(thumbnail.path, { ...thumbnail.options, method: 'HEAD' });
  assert.equal(head.status, 200);
  assert.equal(head.headers.get('content-type'), 'image/jpeg');
  const thumbnailBytes = Number(head.headers.get('content-length'));
  assert(thumbnailBytes > 0);

  const fullAudio = () => download(audio.path, audio.options, 200, wav.sizeBytes);
  const audioRange = () => download(audio.path, { headers: { ...audio.options.headers, Range: range } },
    206, 4096, `bytes 0-4095/${wav.sizeBytes}`);
  assert((await fullAudio()).equals(syntheticWav()), 'Full audio differs from the original fixture');
  assert((await audioRange()).equals(syntheticWav().subarray(0, 4096)), 'Range audio differs from the original fixture');

  const audioHead = await measure(async () => {
    const response = await send(audio.path, { ...audio.options, method: 'HEAD' });
    assert.equal(response.status, 200);
    assert.equal(Number(response.headers.get('content-length')), wav.sizeBytes);
    assert.equal((await response.arrayBuffer()).byteLength, 0);
  });
  const results = {
    warmupPerOperation, samplesPerOperation, audioBytes: wav.sizeBytes, rangeBytes: 4096, thumbnailBytes,
    audioHead,
    audioFull: await measure(fullAudio),
    audioRange: await measure(audioRange),
    imageThumbnail: await measure(() => download(thumbnail.path, thumbnail.options, 200, thumbnailBytes)),
  };
  await writeFile(join(output, `${label}.json`), JSON.stringify(results, null, 2), { flag: 'wx' });
  console.log(`Measured four media operations with ${samplesPerOperation} samples each (zero errors).`);
}

main().catch((error) => {
  console.error(`Media benchmark did not complete: ${error.message}`);
  process.exitCode = 1;
});
