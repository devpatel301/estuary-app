/**
 * Estuary's server (estuary.devs.surf): tells the app whether a newer version exists, serves the
 * APKs, and keeps anonymous usage numbers from the installs that share them.
 *
 * **What is stored.** An install that shares usage numbers sends, at most about once a day
 * (`POST /api/v1/check`): a random install id (made on the phone when the user chose, tied to
 * nothing else), the Android version, the app version, and how many Matrix and WhatsApp accounts
 * it has. The server keeps the latest report per install, with dates but no times, in memory,
 * and writes it to `state.json` every few minutes. Opting out deletes the install's report
 * (`DELETE /api/v1/installs/:id`). Installs that don't share ask `GET /api/v1/latest`, which
 * stores nothing. No IP addresses or other request details are stored or logged (rate limits
 * count per address in memory and forget it within minutes).
 *
 * **The numbers** are on `/admin`, after signing in (see `src/admin.ts` for making the login).
 *
 * **Releases** come from CI over HTTPS: `PUT` the APK and its notes, then publish with the APK's
 * SHA-256 (bearer token `UPLOAD_TOKEN`). Published APKs are served under `/download/`. Uploading
 * a published version again, with the same versionCode, replaces it once it's published again.
 */

import { createHash, randomUUID, timingSafeEqual } from 'node:crypto';
import { createWriteStream, mkdirSync, renameSync, rmSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { Transform, type TransformCallback } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import express, { type NextFunction, type Request, type RequestHandler, type Response } from 'express';
import { Auth, MIN_PASSWORD_LENGTH } from './auth.ts';
import { loginPage, passwordPage, resetPage, statsPage, type Row, type Stats } from './pages.ts';
import { Store, type ReleaseRow } from './store.ts';

export interface Config {
  /** Where `state.json`, `auth.json` and the APKs live. */
  dataDir: string;
  /** The server's public address, for download links (no trailing slash). */
  publicUrl: string;
  /** Bearer token for uploading and publishing releases (CI); empty: disabled. */
  uploadToken: string;
  /** API requests per minute per address. */
  rateLimit: number;
  /** How often the numbers are written to disk. */
  saveEveryMs: number;
  /** The session cookie is HTTPS-only (off only for tests over plain HTTP). */
  secureCookies: boolean;
}

/** A release as the app sees it. */
export interface Release {
  version: string;
  code: number;
  size: number;
  sha256: string;
  url: string;
  /** What's new, in Markdown. */
  notes: string;
  /** Publication date, `YYYY-MM-DD`. */
  published: string;
  /** Patches from earlier releases (the app applies one to its installed APK). */
  patches: Patch[];
}

/** A patch as the app sees it. */
export interface Patch {
  from_code: number;
  from_sha256: string;
  size: number;
  sha256: string;
  url: string;
}

const VERSION = /^\d{1,3}\.\d{1,3}(\.\d{1,3})?$/;
/** A random (version 4) UUID, as the app makes them. */
const INSTALL_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const ANDROID_VERSION = /^[0-9A-Za-z.]{1,16}$/;
const MAX_APK_BYTES = 300 * 1024 * 1024;
/** Releases listed with their notes. */
const RELEASES_SHOWN = 10;
/** An install counts as active if it reported within this many days. */
const ACTIVE_DAYS = 30;
const SESSION_COOKIE = 'estuary_session';

class HttpError extends Error {
  status: number;

  constructor(status: number, message: string) {
    super(message);
    this.status = status;
  }
}

function today(): string {
  return new Date().toISOString().slice(0, 10);
}

function daysAgo(days: number): string {
  return new Date(Date.now() - days * 86_400_000).toISOString().slice(0, 10);
}

function safeEqual(a: string, b: string): boolean {
  const left = createHash('sha256').update(a).digest();
  const right = createHash('sha256').update(b).digest();
  return timingSafeEqual(left, right);
}

function count(value: unknown, max: number, what: string): number {
  if (typeof value !== 'number' || !Number.isInteger(value) || value < 0 || value > max) {
    throw new HttpError(400, `bad ${what}`);
  }
  return value;
}

/** A route parameter (Express types allow a list, for wildcards). */
function param(req: Request, name: string): string {
  const value = req.params[name];
  return typeof value === 'string' ? value : '';
}

/** A field of a submitted form. */
function field(req: Request, name: string): string {
  const value = (req.body as Record<string, unknown> | undefined)?.[name];
  return typeof value === 'string' ? value : '';
}

/**
 * Streams an upload to `dir/file` (through a temporary name, so a broken upload leaves nothing),
 * with its size and SHA-256.
 */
async function receive(req: Request, dir: string, file: string): Promise<{ size: number; sha256: string }> {
  mkdirSync(dir, { recursive: true });
  const partial = join(dir, `.upload-${randomUUID()}`);
  const hash = createHash('sha256');
  let size = 0;
  const meter = new Transform({
    transform(chunk: Buffer, _encoding: BufferEncoding, done: TransformCallback) {
      size += chunk.length;
      if (size > MAX_APK_BYTES) {
        done(new HttpError(413, 'the upload is too large'));
        return;
      }
      hash.update(chunk);
      done(null, chunk);
    },
  });
  try {
    await pipeline(req, meter, createWriteStream(partial));
    if (size === 0) throw new HttpError(400, 'empty upload');
  } catch (error) {
    rmSync(partial, { force: true });
    throw error;
  }
  renameSync(partial, join(dir, file));
  return { size, sha256: hash.digest('hex') };
}

function checkVersion(value: string): string {
  if (!VERSION.test(value)) throw new HttpError(400, 'bad version');
  return value;
}

function cookie(req: Request, name: string): string | undefined {
  for (const part of (req.get('cookie') ?? '').split(';')) {
    const [key, ...value] = part.trim().split('=');
    if (key === name) return value.join('=');
  }
  return undefined;
}

/** Counts per value of [key] (all installs, and those active since [since]), most first. */
function grouped(installs: Iterable<Record<string, unknown>>, keys: string[], since: string): Row[] {
  const groups = new Map<string, Row>();
  for (const install of installs) {
    const id = JSON.stringify(keys.map((k) => install[k]));
    const row = groups.get(id) ?? Object.fromEntries([...keys.map((k) => [k, install[k] as string | number]), ['installs', 0], ['active', 0]]);
    (row.installs as number)++;
    if ((install.lastSeen as string) >= since) (row.active as number)++;
    groups.set(id, row);
  }
  return [...groups.values()].sort((a, b) => (b.installs as number) - (a.installs as number));
}

function parseReport(body: unknown) {
  if (typeof body !== 'object' || body === null) throw new HttpError(400, 'expected a JSON object');
  const b = body as Record<string, unknown>;
  const accounts = (typeof b.accounts === 'object' && b.accounts !== null ? b.accounts : {}) as Record<string, unknown>;
  if (typeof b.id !== 'string' || !INSTALL_ID.test(b.id)) throw new HttpError(400, 'bad id');
  if (typeof b.android !== 'string' || !ANDROID_VERSION.test(b.android)) throw new HttpError(400, 'bad android');
  if (typeof b.app !== 'string' || !VERSION.test(b.app)) throw new HttpError(400, 'bad app');
  return {
    id: b.id,
    install: {
      android: b.android,
      sdk: count(b.sdk, 1000, 'sdk'),
      app: b.app,
      code: count(b.code, 1_000_000_000, 'code'),
      matrix: count(accounts.matrix ?? 0, 100, 'matrix'),
      whatsapp: count(accounts.whatsapp ?? 0, 100, 'whatsapp'),
    },
  };
}

export function createApp(config: Config) {
  const releasesDir = resolve(config.dataDir, 'releases');
  mkdirSync(releasesDir, { recursive: true });
  const store = new Store(join(config.dataDir, 'state.json'));
  const auth = new Auth(join(config.dataDir, 'auth.json'));
  const saving = setInterval(() => store.save(), config.saveEveryMs);
  saving.unref();

  const info = (row: ReleaseRow): Release => ({
    version: row.version,
    code: row.code,
    size: row.size,
    sha256: row.sha256,
    // The hash in the link: downloads are cached as immutable, and a version can be replaced.
    url: `${config.publicUrl}/download/${row.version}/${row.file}?sha256=${row.sha256.slice(0, 16)}`,
    notes: row.notes,
    published: row.published ?? today(),
    patches: (row.patches ?? []).map((patch) => ({
      from_code: patch.from,
      from_sha256: patch.fromSha256,
      size: patch.size,
      sha256: patch.sha256,
      url: `${config.publicUrl}/download/${row.version}/${patch.file}?sha256=${patch.sha256.slice(0, 16)}`,
    })),
  });

  const stats = (): Stats => {
    const since = daysAgo(ACTIVE_DAYS);
    const installs = [...store.installs.values()] as unknown as Record<string, unknown>[];
    const sum = (pick: (i: Record<string, unknown>) => number) => installs.reduce((total, i) => total + pick(i), 0);
    const matrix = (i: Record<string, unknown>) => i.matrix as number;
    const whatsapp = (i: Record<string, unknown>) => i.whatsapp as number;
    return {
      activeDays: ACTIVE_DAYS,
      totals: {
        installs: installs.length,
        active: sum((i) => ((i.lastSeen as string) >= since ? 1 : 0)),
        withMatrix: sum((i) => (matrix(i) > 0 ? 1 : 0)),
        withWhatsApp: sum((i) => (whatsapp(i) > 0 ? 1 : 0)),
        withBoth: sum((i) => (matrix(i) > 0 && whatsapp(i) > 0 ? 1 : 0)),
        matrixAccounts: sum(matrix),
        whatsappAccounts: sum(whatsapp),
      },
      byAndroid: grouped(installs, ['android'], since),
      byApp: grouped(installs, ['app'], since),
      byNetworks: grouped(installs, ['matrix', 'whatsapp'], since),
      combinations: grouped(installs, ['android', 'app', 'matrix', 'whatsapp'], since),
      releases: [...store.releases]
        .sort((a, b) => b.code - a.code)
        .map((r) => ({ version: r.version, code: r.code, published: r.published ?? 'not yet', size: r.size, sha256: r.sha256 })),
    };
  };

  // In memory only, cleared every minute: no address is kept.
  const hits = new Map<string, number>();
  setInterval(() => hits.clear(), 60_000).unref();
  const limited: RequestHandler = (req, res, next) => {
    const key = req.ip ?? '';
    const hitCount = (hits.get(key) ?? 0) + 1;
    hits.set(key, hitCount);
    if (hitCount > config.rateLimit) {
      res.status(429).json({ error: 'too many requests' });
      return;
    }
    next();
  };
  const uploader: RequestHandler = (req, _res, next) => {
    const given = /^Bearer (.+)$/.exec(req.get('authorization') ?? '')?.[1] ?? '';
    if (!config.uploadToken || !safeEqual(given, config.uploadToken)) throw new HttpError(401, 'unauthorized');
    next();
  };
  const admin: RequestHandler = (req, res, next) => {
    res.set({
      'Cache-Control': 'no-store',
      'X-Frame-Options': 'DENY',
      'Referrer-Policy': 'no-referrer',
      'Content-Security-Policy': "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'",
    });
    next();
  };
  const signedIn: RequestHandler = (req, res, next) => {
    if (!auth.signedIn(cookie(req, SESSION_COOKIE))) {
      res.redirect(303, '/admin');
      return;
    }
    next();
  };
  const form = express.urlencoded({ extended: false, limit: '4kb' });
  const setSession = (res: Response, token: string, maxAge: number) => {
    res.append('Set-Cookie', `${SESSION_COOKIE}=${token}; Path=/admin; HttpOnly; SameSite=Strict; Max-Age=${maxAge}${config.secureCookies ? '; Secure' : ''}`);
  };

  const app = express();
  app.disable('x-powered-by');
  // Behind a reverse proxy on the same machine, whose address isn't the client's.
  app.set('trust proxy', 'loopback');

  app.get('/healthz', (_req, res) => {
    res.type('text').send('ok');
  });

  // A page for installing by hand (sharing the app with someone).
  app.get('/', (_req, res) => {
    const latest = store.published()[0];
    const download = latest
      ? `<p><a href="${info(latest).url}">Download Estuary ${latest.version}</a>
         (${(latest.size / 1_048_576).toFixed(1)} MB, published ${latest.published})</p>
         <p><small>SHA-256 ${latest.sha256}</small></p>`
      : '<p>No release yet.</p>';
    res.type('html').send(`<!doctype html><html lang="en"><head><meta charset="utf-8">
      <meta name="viewport" content="width=device-width, initial-scale=1"><title>Estuary</title></head>
      <body style="font-family: system-ui, sans-serif; max-width: 40rem; margin: 3rem auto; padding: 0 1rem">
      <h1>Estuary</h1><p>Matrix and WhatsApp in one Android app.</p>${download}</body></html>`);
  });

  // ---- The app ----

  // Anonymous: the newest releases, nothing stored.
  app.get('/api/v1/latest', limited, (_req, res) => {
    const rows = store.published().slice(0, RELEASES_SHOWN);
    res.set('Cache-Control', 'public, max-age=300');
    res.json({ latest: rows[0] ? info(rows[0]) : null, releases: rows.map(info) });
  });

  // An install that shares usage numbers: keeps its report, answers with what's newer.
  app.post('/api/v1/check', limited, express.json({ limit: '2kb' }), (req, res) => {
    const { id, install } = parseReport(req.body);
    store.report(id, install, today());
    const published = store.published();
    res.set('Cache-Control', 'no-store');
    res.json({
      latest: published[0] ? info(published[0]) : null,
      releases: published.filter((r) => r.code > install.code).slice(0, RELEASES_SHOWN).map(info),
    });
  });

  // Opting out: the install's report is deleted.
  app.delete('/api/v1/installs/:id', limited, (req, res) => {
    const id = param(req, 'id');
    if (!INSTALL_ID.test(id)) throw new HttpError(400, 'bad id');
    store.forget(id);
    res.status(204).end();
  });

  app.get('/download/:version/:file', (req, res, next) => {
    const row = store.release(param(req, 'version'));
    const file = param(req, 'file');
    const known = row?.file === file || row?.patches?.some((patch) => patch.file === file);
    if (!row?.published || !known) throw new HttpError(404, 'not found');
    res.attachment(file);
    res.sendFile(file, {
      root: join(releasesDir, row.version),
      headers: { 'Cache-Control': 'public, max-age=31536000, immutable' },
    }, (error) => {
      if (error) next(error);
    });
  });

  // ---- CI ----

  // Step 1: the APK, streamed to disk with its hash.
  app.put('/api/v1/releases/:version/apk', uploader, async (req, res) => {
    const version = checkVersion(param(req, 'version'));
    const code = Number(req.get('x-version-code'));
    if (!Number.isInteger(code) || code < 1) throw new HttpError(400, 'X-Version-Code must be the versionCode');
    // A published version can be uploaded again (a release rebuilt under the same tag), with the
    // same versionCode: it's taken down until it's published again, so nobody is offered an APK
    // CI hasn't confirmed.
    const existing = store.release(version);
    if (existing?.published && existing.code !== code) {
      throw new HttpError(409, `${version} was published with versionCode ${existing.code}`);
    }
    const sameCode = store.releaseWithCode(code);
    if (sameCode && sameCode.version !== version) throw new HttpError(409, `versionCode ${code} belongs to ${sameCode.version}`);
    const dir = join(releasesDir, version);
    const file = `Estuary-${version}.apk`;
    const { size, sha256 } = await receive(req, dir, file);
    // A new APK: patches to the old one don't make it.
    store.putRelease({ version, code, file, size, sha256, notes: store.release(version)?.notes ?? '', published: null, patches: [] });
    res.json({ version, code, size, sha256 });
  });

  // Step 1b (optional): a patch from an earlier release's APK (`zstd --patch-from`), whose
  // versionCode is in the path and SHA-256 in X-From-Sha256. Only before publishing.
  app.put('/api/v1/releases/:version/patches/:from', uploader, async (req, res) => {
    const version = checkVersion(param(req, 'version'));
    const from = Number(param(req, 'from'));
    const fromSha256 = (req.get('x-from-sha256') ?? '').toLowerCase();
    if (!/^[0-9a-f]{64}$/.test(fromSha256)) throw new HttpError(400, 'X-From-Sha256 must be the SHA-256 of the earlier APK');
    const row = store.release(version);
    if (!row) throw new HttpError(404, 'upload the APK first');
    if (row.published) throw new HttpError(409, `${version} is already published`);
    if (!Number.isInteger(from) || from < 1 || from >= row.code) throw new HttpError(400, 'a patch comes from an earlier versionCode');
    const file = `Estuary-${version}-from-${from}.zst`;
    const { size, sha256 } = await receive(req, join(releasesDir, version), file);
    const patches = (row.patches ?? []).filter((patch) => patch.from !== from);
    patches.push({ from, fromSha256, file, size, sha256 });
    store.putRelease({ ...store.release(version)!, patches });
    res.json({ version, from, size, sha256 });
  });

  // Step 2: what's new (Markdown).
  app.put('/api/v1/releases/:version/notes', uploader, express.text({ type: '*/*', limit: '64kb' }), (req, res) => {
    const version = checkVersion(param(req, 'version'));
    const notes = typeof req.body === 'string' ? req.body.trim() : '';
    if (!notes) throw new HttpError(400, 'empty notes');
    const row = store.release(version);
    if (!row) throw new HttpError(404, 'upload the APK first');
    if (row.published) throw new HttpError(409, `${version} is already published`);
    store.putRelease({ ...row, notes });
    res.json({ version, notes: notes.length });
  });

  // Step 3: publish, if the APK on the server is the one CI built.
  app.post('/api/v1/releases/:version/publish', uploader, express.json({ limit: '1kb' }), (req, res) => {
    const version = checkVersion(param(req, 'version'));
    const row = store.release(version);
    if (!row) throw new HttpError(404, 'no such release');
    const sha256 = (req.body as { sha256?: unknown } | undefined)?.sha256;
    if (typeof sha256 !== 'string' || sha256.toLowerCase() !== row.sha256) {
      throw new HttpError(409, "the APK on the server doesn't match that SHA-256");
    }
    if (!row.notes) throw new HttpError(409, 'the release has no notes');
    const published = { ...row, published: row.published ?? today() };
    if (!row.published) store.putRelease(published);
    res.json(info(published));
  });

  // ---- The numbers, after signing in ----

  app.get('/admin', admin, (req, res) => {
    res.type('html').send(auth.signedIn(cookie(req, SESSION_COOKIE)) ? statsPage(stats()) : loginPage());
  });

  app.post('/admin/login', admin, form, async (req, res) => {
    const address = req.ip ?? '';
    if (auth.lockedOut(address)) {
      res.status(429).type('html').send(loginPage('Too many tries. Wait 15 minutes.'));
      return;
    }
    const token = await auth.login(address, field(req, 'username'), field(req, 'password'));
    if (!token) {
      res.status(401).type('html').send(loginPage('Wrong username or password.'));
      return;
    }
    setSession(res, token, 12 * 60 * 60);
    res.redirect(303, '/admin');
  });

  app.post('/admin/logout', admin, (req, res) => {
    auth.logout(cookie(req, SESSION_COOKIE));
    setSession(res, '', 0);
    res.redirect(303, '/admin');
  });

  app.get('/admin/stats.json', admin, signedIn, (_req, res) => {
    res.json(stats());
  });

  app.get('/admin/password', admin, signedIn, (_req, res) => {
    res.type('html').send(passwordPage());
  });

  app.post('/admin/password', admin, signedIn, form, async (req, res) => {
    const next = field(req, 'next');
    if (next.length < MIN_PASSWORD_LENGTH) {
      res.status(400).type('html').send(passwordPage({ error: `The new password needs at least ${MIN_PASSWORD_LENGTH} characters.` }));
      return;
    }
    const changed = await auth.changePassword(cookie(req, SESSION_COOKIE) ?? '', field(req, 'current'), next);
    res.status(changed ? 200 : 401).type('html').send(passwordPage(changed ? { done: true } : { error: 'The current password is wrong.' }));
  });

  app.get('/admin/reset', admin, (_req, res) => {
    res.type('html').send(resetPage());
  });

  app.post('/admin/reset', admin, form, async (req, res) => {
    const address = req.ip ?? '';
    const next = field(req, 'next');
    if (next.length < MIN_PASSWORD_LENGTH) {
      res.status(400).type('html').send(resetPage({ error: `The new password needs at least ${MIN_PASSWORD_LENGTH} characters.` }));
      return;
    }
    if (auth.lockedOut(address)) {
      res.status(429).type('html').send(resetPage({ error: 'Too many tries. Wait 15 minutes.' }));
      return;
    }
    const newRecovery = await auth.reset(address, field(req, 'recovery').trim(), next);
    if (!newRecovery) {
      res.status(401).type('html').send(resetPage({ error: 'Wrong recovery key.' }));
      return;
    }
    res.type('html').send(resetPage({ newRecovery }));
  });

  app.use(() => {
    throw new HttpError(404, 'not found');
  });
  app.use((error: unknown, _req: Request, res: Response, _next: NextFunction) => {
    if (error instanceof HttpError) {
      res.status(error.status).json({ error: error.message });
      return;
    }
    // Body parser errors (malformed JSON, too large) carry their status.
    const status = typeof (error as { status?: unknown }).status === 'number' ? (error as { status: number }).status : 500;
    if (status >= 500) console.error('request failed:', error instanceof Error ? error.message : error);
    if (!res.headersSent) res.status(status).json({ error: status >= 500 ? 'server error' : 'bad request' });
  });

  /** Stops the timer and writes what's in memory (on shutdown). */
  const close = () => {
    clearInterval(saving);
    store.save();
  };

  return { app, store, auth, close };
}
