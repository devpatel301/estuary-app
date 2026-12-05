// The server's data, kept in memory and written to one JSON file (`state.json` in the data
// directory): the usage numbers every few minutes and on shutdown, releases at once.

import { existsSync, mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { dirname } from 'node:path';

/** The latest report of one install (dates `YYYY-MM-DD`, no times). */
export interface Install {
  android: string;
  sdk: number;
  app: string;
  code: number;
  matrix: number;
  whatsapp: number;
  firstSeen: string;
  lastSeen: string;
}

export interface ReleaseRow {
  version: string;
  code: number;
  file: string;
  size: number;
  sha256: string;
  notes: string;
  /** Date it was published; `null` while CI is still uploading it. */
  published: string | null;
  /** Patches from earlier releases' APKs to this one (smaller downloads). */
  patches?: PatchRow[];
}

/** A zstd patch (`zstd --patch-from`) from the APK of release `from` (whose SHA-256 is `fromSha256`). */
export interface PatchRow {
  from: number;
  fromSha256: string;
  file: string;
  size: number;
  sha256: string;
}

interface Saved {
  installs?: Record<string, Install>;
  releases?: ReleaseRow[];
}

export class Store {
  readonly installs = new Map<string, Install>();
  releases: ReleaseRow[] = [];
  private readonly file: string;
  private dirty = false;

  constructor(file: string) {
    this.file = file;
    if (existsSync(file)) {
      const saved = JSON.parse(readFileSync(file, 'utf8')) as Saved;
      for (const [id, install] of Object.entries(saved.installs ?? {})) this.installs.set(id, install);
      this.releases = saved.releases ?? [];
    }
  }

  report(id: string, report: Omit<Install, 'firstSeen' | 'lastSeen'>, day: string): void {
    const firstSeen = this.installs.get(id)?.firstSeen ?? day;
    this.installs.set(id, { ...report, firstSeen, lastSeen: day });
    this.dirty = true;
  }

  forget(id: string): void {
    if (this.installs.delete(id)) this.dirty = true;
  }

  release(version: string): ReleaseRow | undefined {
    return this.releases.find((r) => r.version === version);
  }

  releaseWithCode(code: number): ReleaseRow | undefined {
    return this.releases.find((r) => r.code === code);
  }

  /** Published releases, newest first. */
  published(): ReleaseRow[] {
    return this.releases.filter((r) => r.published !== null).sort((a, b) => b.code - a.code);
  }

  /** Adds or replaces a release, and writes the file at once. */
  putRelease(row: ReleaseRow): void {
    this.releases = [...this.releases.filter((r) => r.version !== row.version), row];
    this.dirty = true;
    this.save();
  }

  /** Writes the file if anything changed (atomically: a temporary file, then a rename). */
  save(): void {
    if (!this.dirty) return;
    const saved: Saved = { installs: Object.fromEntries(this.installs), releases: this.releases };
    mkdirSync(dirname(this.file), { recursive: true });
    const partial = `${this.file}.tmp`;
    writeFileSync(partial, JSON.stringify(saved));
    renameSync(partial, this.file);
    this.dirty = false;
  }
}
