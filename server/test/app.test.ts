import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdtempSync, rmSync } from 'node:fs';
import type { Server } from 'node:http';
import type { AddressInfo } from 'node:net';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, before, test } from 'node:test';
import { createApp } from '../src/app.ts';

const UPLOAD = 'upload-token';
const ID = '3f2b8c1e-9a4d-4e6f-8b2a-1c3d5e7f9a0b';
const dataDir = mkdtempSync(join(tmpdir(), 'estuary-server-'));

let base = '';
let server: Server;
let instance: ReturnType<typeof createApp>;
let login = { password: '', recovery: '' };

async function start() {
  instance = createApp({
    dataDir,
    publicUrl: 'https://example.test',
    uploadToken: UPLOAD,
    rateLimit: 1000,
    saveEveryMs: 60_000,
    secureCookies: false,
  });
  server = instance.app.listen(0, '127.0.0.1');
  await new Promise((done) => server.once('listening', done));
  base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
}

async function stop() {
  instance.close();
  await new Promise((done) => server.close(done));
}

before(async () => {
  await start();
  login = await instance.auth.create('sanyamseac');
});

after(async () => {
  await stop();
  rmSync(dataDir, { recursive: true, force: true });
});

const json = (method: string, path: string, body?: unknown, token?: string) =>
  fetch(base + path, {
    method,
    headers: {
      'content-type': 'application/json',
      ...(token ? { authorization: `Bearer ${token}` } : {}),
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });

const post = (path: string, fields: Record<string, string>, cookie = '') =>
  fetch(base + path, {
    method: 'POST',
    redirect: 'manual',
    headers: { 'content-type': 'application/x-www-form-urlencoded', cookie },
    body: new URLSearchParams(fields),
  });

async function signIn(password: string): Promise<string> {
  const response = await post('/admin/login', { username: 'sanyamseac', password });
  assert.equal(response.status, 303);
  return (response.headers.get('set-cookie') ?? '').split(';')[0]!;
}

const report = (code: number) => ({
  id: ID,
  android: '17',
  sdk: 37,
  app: '0.3.0',
  code,
  accounts: { matrix: 2, whatsapp: 1 },
});

test('releases are uploaded, published and offered', async () => {
  const apk = Buffer.from('not really an APK');
  const sha256 = createHash('sha256').update(apk).digest('hex');

  // Without the token, nothing.
  assert.equal((await fetch(`${base}/api/v1/releases/0.3.1/apk`, { method: 'PUT', body: apk })).status, 401);

  const uploaded = await fetch(`${base}/api/v1/releases/0.3.1/apk`, {
    method: 'PUT',
    headers: { authorization: `Bearer ${UPLOAD}`, 'x-version-code': '5' },
    body: apk,
  });
  assert.equal(uploaded.status, 200);
  assert.equal((await uploaded.json()).sha256, sha256);

  // A patch from an earlier release (versionCode 4), before publishing.
  const patch = Buffer.from('a zstd patch');
  const patchSha = createHash('sha256').update(patch).digest('hex');
  const oldSha = 'ab'.repeat(32);
  const putPatch = (from: string, fromSha: string, body: typeof apk) =>
    fetch(`${base}/api/v1/releases/0.3.1/patches/${from}`, {
      method: 'PUT',
      headers: { authorization: `Bearer ${UPLOAD}`, 'x-from-sha256': fromSha },
      body,
    });
  assert.equal((await putPatch('5', oldSha, patch)).status, 400);
  assert.equal((await putPatch('4', 'nope', patch)).status, 400);
  assert.equal((await putPatch('4', oldSha, patch)).status, 200);

  // Not offered before it's published, and not published without notes or with another hash.
  assert.equal((await (await fetch(`${base}/api/v1/latest`)).json()).latest, null);
  assert.equal((await json('POST', '/api/v1/releases/0.3.1/publish', { sha256 }, UPLOAD)).status, 409);
  const notes = await fetch(`${base}/api/v1/releases/0.3.1/notes`, {
    method: 'PUT',
    headers: { authorization: `Bearer ${UPLOAD}`, 'content-type': 'text/markdown' },
    body: '- Grouped spaces\n',
  });
  assert.equal(notes.status, 200);
  assert.equal((await json('POST', '/api/v1/releases/0.3.1/publish', { sha256: '0'.repeat(64) }, UPLOAD)).status, 409);
  assert.equal((await json('POST', '/api/v1/releases/0.3.1/publish', { sha256 }, UPLOAD)).status, 200);

  const latest = await (await fetch(`${base}/api/v1/latest`)).json();
  assert.equal(latest.latest.version, '0.3.1');
  assert.equal(latest.latest.notes, '- Grouped spaces');
  assert.equal(latest.latest.url, `https://example.test/download/0.3.1/Estuary-0.3.1.apk?sha256=${sha256.slice(0, 16)}`);

  const download = await fetch(latest.latest.url.replace('https://example.test', base));
  assert.equal(download.status, 200);
  assert.deepEqual(Buffer.from(await download.arrayBuffer()), apk);
  assert.equal((await fetch(`${base}/download/0.3.1/other.apk`)).status, 404);

  // The patch is offered with it, and downloads.
  assert.equal(latest.latest.patches.length, 1);
  const offered = latest.latest.patches[0];
  assert.equal(offered.from_code, 4);
  assert.equal(offered.from_sha256, oldSha);
  assert.equal(offered.sha256, patchSha);
  assert.equal(offered.size, patch.length);
  const patchDownload = await fetch(offered.url.replace('https://example.test', base));
  assert.deepEqual(Buffer.from(await patchDownload.arrayBuffer()), patch);
  // No patches once published.
  assert.equal((await putPatch('4', oldSha, patch)).status, 409);

  // A published release can be uploaded again (rebuilt under the same tag) with its versionCode,
  // not another one. It's taken down until it's published again, and keeps its notes.
  const reupload = (body: typeof apk, code: string) =>
    fetch(`${base}/api/v1/releases/0.3.1/apk`, {
      method: 'PUT',
      headers: { authorization: `Bearer ${UPLOAD}`, 'x-version-code': code },
      body,
    });
  assert.equal((await reupload(apk, '6')).status, 409);
  const rebuilt = Buffer.from('a fixed build');
  const rebuiltSha = createHash('sha256').update(rebuilt).digest('hex');
  assert.equal((await reupload(rebuilt, '5')).status, 200);
  assert.equal((await (await fetch(`${base}/api/v1/latest`)).json()).latest, null);
  assert.equal((await fetch(`${base}/download/0.3.1/Estuary-0.3.1.apk`)).status, 404);
  assert.equal((await json('POST', '/api/v1/releases/0.3.1/publish', { sha256: rebuiltSha }, UPLOAD)).status, 200);

  const replaced = await (await fetch(`${base}/api/v1/latest`)).json();
  assert.equal(replaced.latest.sha256, rebuiltSha);
  // Patches to the old APK went with it.
  assert.deepEqual(replaced.latest.patches, []);
  assert.equal(replaced.latest.notes, '- Grouped spaces');
  assert.notEqual(replaced.latest.url, latest.latest.url);
  const redownload = await fetch(replaced.latest.url.replace('https://example.test', base));
  assert.deepEqual(Buffer.from(await redownload.arrayBuffer()), rebuilt);
});

test('reports are counted, kept over a restart, and forgotten', async () => {
  // Older app: the newer release comes back; up to date: nothing newer.
  const old = await (await json('POST', '/api/v1/check', report(4))).json();
  assert.deepEqual(old.releases.map((r: { version: string }) => r.version), ['0.3.1']);
  const current = await (await json('POST', '/api/v1/check', report(5))).json();
  assert.equal(current.releases.length, 0);
  assert.equal(current.latest.version, '0.3.1');
  assert.equal((await json('POST', '/api/v1/check', { ...report(5), id: 'me' })).status, 400);
  assert.equal((await json('POST', '/api/v1/check', { ...report(5), accounts: { matrix: -1 } })).status, 400);

  // Written on shutdown, read back on start.
  await stop();
  await start();

  // The numbers need signing in.
  const page = await fetch(`${base}/admin`);
  assert.match(await page.text(), /Sign in/);
  assert.equal((await fetch(`${base}/admin/stats.json`, { redirect: 'manual' })).status, 303);
  const cookie = await signIn(login.password);
  const stats = await (await fetch(`${base}/admin/stats.json`, { headers: { cookie } })).json();
  // One install, reported twice.
  assert.equal(stats.totals.installs, 1);
  assert.equal(stats.totals.active, 1);
  assert.equal(stats.totals.matrixAccounts, 2);
  assert.deepEqual(stats.byNetworks[0], { matrix: 2, whatsapp: 1, installs: 1, active: 1 });
  assert.equal(stats.releases[0].version, '0.3.1');
  assert.match(await (await fetch(`${base}/admin`, { headers: { cookie } })).text(), /By Android version/);

  assert.equal((await fetch(`${base}/api/v1/installs/${ID}`, { method: 'DELETE' })).status, 204);
  const empty = await (await fetch(`${base}/admin/stats.json`, { headers: { cookie } })).json();
  assert.equal(empty.totals.installs, 0);
});

test('the password can be changed and reset', async () => {
  assert.equal((await post('/admin/login', { username: 'sanyamseac', password: 'wrong' })).status, 401);
  assert.equal((await post('/admin/login', { username: 'someone', password: login.password })).status, 401);

  const cookie = await signIn(login.password);
  assert.equal((await post('/admin/password', { current: 'wrong', next: 'a long new password' }, cookie)).status, 401);
  assert.equal((await post('/admin/password', { current: login.password, next: 'short' }, cookie)).status, 400);
  assert.equal((await post('/admin/password', { current: login.password, next: 'a long new password' }, cookie)).status, 200);
  await signIn('a long new password');

  // Forgot it: the recovery key sets a new one and is replaced.
  assert.equal((await post('/admin/reset', { recovery: 'wrong', next: 'another long password' })).status, 401);
  const reset = await post('/admin/reset', { recovery: login.recovery, next: 'another long password' });
  assert.equal(reset.status, 200);
  assert.match(await reset.text(), /new one/);
  assert.equal((await post('/admin/reset', { recovery: login.recovery, next: 'yet another password' })).status, 401);
  await signIn('another long password');
});
