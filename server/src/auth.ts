// The stats page's login: one user, with a password and a recovery key, both stored only as
// scrypt hashes in `auth.json` in the data directory (made by `src/admin.ts init`). Sessions live
// in memory, so a restart signs out.

import { randomBytes, scrypt, timingSafeEqual } from 'node:crypto';
import { existsSync, readFileSync, renameSync, writeFileSync } from 'node:fs';

interface Credentials {
  username: string;
  /** `scrypt:<salt hex>:<key hex>` */
  password: string;
  recovery: string;
}

const SESSION_MS = 12 * 60 * 60 * 1000;
/** Failed logins from one address before it has to wait. */
const MAX_FAILURES = 5;
const LOCKOUT_MS = 15 * 60 * 1000;
export const MIN_PASSWORD_LENGTH = 12;

function derive(secret: string, salt: Buffer): Promise<Buffer> {
  return new Promise((resolve, reject) => {
    scrypt(secret, salt, 32, (error, key) => (error ? reject(error) : resolve(key)));
  });
}

async function hash(secret: string): Promise<string> {
  const salt = randomBytes(16);
  return `scrypt:${salt.toString('hex')}:${(await derive(secret, salt)).toString('hex')}`;
}

async function matches(secret: string, stored: string): Promise<boolean> {
  const [kind, salt, key] = stored.split(':');
  if (kind !== 'scrypt' || !salt || !key) return false;
  const expected = Buffer.from(key, 'hex');
  const actual = await derive(secret, Buffer.from(salt, 'hex'));
  return actual.length === expected.length && timingSafeEqual(actual, expected);
}

/** A random password or recovery key. */
export function randomSecret(bytes = 18): string {
  return randomBytes(bytes).toString('base64url');
}

export class Auth {
  private readonly file: string;
  private readonly sessions = new Map<string, number>();
  private readonly failures = new Map<string, { count: number; until: number }>();

  constructor(file: string) {
    this.file = file;
  }

  /** Read on every use, so a reset from the command line applies at once. */
  private read(): Credentials | null {
    if (!existsSync(this.file)) return null;
    return JSON.parse(readFileSync(this.file, 'utf8')) as Credentials;
  }

  private write(credentials: Credentials): void {
    const partial = `${this.file}.tmp`;
    writeFileSync(partial, JSON.stringify(credentials), { mode: 0o600 });
    renameSync(partial, this.file);
  }

  /** Creates the login (or replaces it with [force]); returns the new password and recovery key. */
  async create(username: string, force = false): Promise<{ password: string; recovery: string }> {
    if (!force && existsSync(this.file)) throw new Error(`${this.file} exists already`);
    const password = randomSecret();
    const recovery = randomSecret(24);
    this.write({ username, password: await hash(password), recovery: await hash(recovery) });
    return { password, recovery };
  }

  /** A new random password (from the command line); the recovery key stays. */
  async resetPassword(): Promise<string> {
    const credentials = this.read();
    if (!credentials) throw new Error(`no login yet: run "init" first`);
    const password = randomSecret();
    this.write({ ...credentials, password: await hash(password) });
    this.sessions.clear();
    return password;
  }

  /** Whether [address] tried too often; it waits a while. */
  lockedOut(address: string): boolean {
    const entry = this.failures.get(address);
    return entry !== undefined && entry.count >= MAX_FAILURES && entry.until > Date.now();
  }

  private failed(address: string): void {
    const entry = this.failures.get(address);
    const count = entry && entry.until > Date.now() ? entry.count + 1 : 1;
    this.failures.set(address, { count, until: Date.now() + LOCKOUT_MS });
  }

  /** A session token if the username and password are right; `null` otherwise. */
  async login(address: string, username: string, password: string): Promise<string | null> {
    const credentials = this.read();
    if (!credentials || this.lockedOut(address)) return null;
    const ok = (await matches(password, credentials.password)) && username === credentials.username;
    if (!ok) {
      this.failed(address);
      return null;
    }
    this.failures.delete(address);
    const token = randomBytes(32).toString('base64url');
    this.sessions.set(token, Date.now() + SESSION_MS);
    return token;
  }

  signedIn(token: string | undefined): boolean {
    if (!token) return false;
    const expires = this.sessions.get(token);
    if (expires === undefined) return false;
    if (expires < Date.now()) {
      this.sessions.delete(token);
      return false;
    }
    return true;
  }

  logout(token: string | undefined): void {
    if (token) this.sessions.delete(token);
  }

  /** Changes the password (signed in, knowing the current one). Other sessions end. */
  async changePassword(token: string, current: string, next: string): Promise<boolean> {
    const credentials = this.read();
    if (!credentials || !(await matches(current, credentials.password))) return false;
    this.write({ ...credentials, password: await hash(next) });
    for (const other of [...this.sessions.keys()]) if (other !== token) this.sessions.delete(other);
    return true;
  }

  /**
   * "Forgot password": with the recovery key, sets [next] as the password. The key is used up:
   * returns a new one (shown once), or `null` if the key was wrong.
   */
  async reset(address: string, recovery: string, next: string): Promise<string | null> {
    const credentials = this.read();
    if (!credentials || this.lockedOut(address)) return null;
    if (!(await matches(recovery, credentials.recovery))) {
      this.failed(address);
      return null;
    }
    this.failures.delete(address);
    const newRecovery = randomSecret(24);
    this.write({ ...credentials, password: await hash(next), recovery: await hash(newRecovery) });
    this.sessions.clear();
    return newRecovery;
  }
}
