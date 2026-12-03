// The stats website: sign in, then the raw numbers. Plain HTML forms, no scripts.

import { MIN_PASSWORD_LENGTH } from './auth.ts';

export type Row = Record<string, string | number>;

export interface Stats {
  activeDays: number;
  totals: Row;
  byAndroid: Row[];
  byApp: Row[];
  byNetworks: Row[];
  combinations: Row[];
  releases: Row[];
}

function escape(value: unknown): string {
  return String(value).replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`);
}

function page(title: string, body: string): string {
  return `<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1"><title>${escape(title)} · Estuary</title>
<style>
  body { font-family: system-ui, sans-serif; max-width: 60rem; margin: 2rem auto; padding: 0 1rem; color: #222 }
  table { border-collapse: collapse; margin: .5rem 0 1.5rem } td, th { border: 1px solid #ccc; padding: .25rem .6rem; text-align: left }
  th { background: #f3f3f3 } td.n { text-align: right; font-variant-numeric: tabular-nums }
  form.box { display: grid; gap: .6rem; max-width: 22rem } input { padding: .4rem; font-size: 1rem }
  .error { color: #b00020 } .note { background: #fff4ce; padding: .6rem; border-radius: 4px } nav form { display: inline }
  code { word-break: break-all }
</style></head><body><h1>${escape(title)}</h1>${body}</body></html>`;
}

function table(rows: Row[]): string {
  if (rows.length === 0) return '<p>None yet.</p>';
  const columns = Object.keys(rows[0]!);
  const head = columns.map((c) => `<th>${escape(c)}</th>`).join('');
  const body = rows
    .map((row) => `<tr>${columns.map((c) => {
      const value = row[c];
      return `<td${typeof value === 'number' ? ' class="n"' : ''}>${escape(value)}</td>`;
    }).join('')}</tr>`)
    .join('');
  return `<table><thead><tr>${head}</tr></thead><tbody>${body}</tbody></table>`;
}

export function loginPage(error?: string): string {
  return page('Estuary stats', `
    ${error ? `<p class="error">${escape(error)}</p>` : ''}
    <form class="box" method="post" action="/admin/login">
      <label>Username <input name="username" autocomplete="username" required></label>
      <label>Password <input name="password" type="password" autocomplete="current-password" required></label>
      <button>Sign in</button>
    </form>
    <p><a href="/admin/reset">Forgot the password?</a></p>`);
}

export function statsPage(stats: Stats): string {
  return page('Estuary stats', `
    <nav><a href="/admin/stats.json">JSON</a> · <a href="/admin/password">Change password</a> ·
      <form method="post" action="/admin/logout"><button>Sign out</button></form></nav>
    <p>Each install's latest report. Active: reported in the last ${stats.activeDays} days.</p>
    <h2>Totals</h2>${table([stats.totals])}
    <h2>By Android version</h2>${table(stats.byAndroid)}
    <h2>By app version</h2>${table(stats.byApp)}
    <h2>By networks (accounts per install)</h2>${table(stats.byNetworks)}
    <h2>All combinations</h2>${table(stats.combinations)}
    <h2>Releases</h2>${table(stats.releases)}`);
}

export function passwordPage(message?: { error?: string; done?: boolean }): string {
  return page('Change password', `
    <p><a href="/admin">Back to the numbers</a></p>
    ${message?.error ? `<p class="error">${escape(message.error)}</p>` : ''}
    ${message?.done ? '<p class="note">Password changed. Other sessions were signed out.</p>' : ''}
    <form class="box" method="post" action="/admin/password">
      <label>Current password <input name="current" type="password" autocomplete="current-password" required></label>
      <label>New password (at least ${MIN_PASSWORD_LENGTH} characters)
        <input name="next" type="password" autocomplete="new-password" minlength="${MIN_PASSWORD_LENGTH}" required></label>
      <button>Change password</button>
    </form>`);
}

export function resetPage(message?: { error?: string; newRecovery?: string }): string {
  if (message?.newRecovery) {
    return page('Password reset', `
      <p class="note">The password is changed. The recovery key you used is spent: this is the new one,
      shown only now. Keep it somewhere safe.</p>
      <p><code>${escape(message.newRecovery)}</code></p>
      <p><a href="/admin">Sign in</a></p>`);
  }
  return page('Reset the password', `
    ${message?.error ? `<p class="error">${escape(message.error)}</p>` : ''}
    <p>With the recovery key (given when the login was made, or after the last reset). Without it,
    run <code>node dist/admin.js reset-password</code> on the server (as the service user; see its README).</p>
    <form class="box" method="post" action="/admin/reset">
      <label>Recovery key <input name="recovery" autocomplete="off" required></label>
      <label>New password (at least ${MIN_PASSWORD_LENGTH} characters)
        <input name="next" type="password" autocomplete="new-password" minlength="${MIN_PASSWORD_LENGTH}" required></label>
      <button>Reset the password</button>
    </form>
    <p><a href="/admin">Back</a></p>`);
}
