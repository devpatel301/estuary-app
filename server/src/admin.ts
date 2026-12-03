// The stats page's login, from the command line (on the server, as the service's user):
//
//   node dist/admin.js init <username>   makes the login: prints a random password and recovery key
//   node dist/admin.js reset-password    prints a new random password (the recovery key stays)
//
// DATA_DIR says where `auth.json` lives (default: ./data).

import { mkdirSync } from 'node:fs';
import { join } from 'node:path';
import { Auth } from './auth.ts';

const dataDir = process.env.DATA_DIR ?? 'data';
mkdirSync(dataDir, { recursive: true });
const auth = new Auth(join(dataDir, 'auth.json'));
const [command, username] = process.argv.slice(2);

if (command === 'init' && username) {
  const { password, recovery } = await auth.create(username, process.argv.includes('--force'));
  console.log(`username:     ${username}\npassword:     ${password}\nrecovery key: ${recovery}`);
  console.log('Keep the recovery key somewhere safe: it resets the password from the website.');
} else if (command === 'reset-password') {
  console.log(`new password: ${await auth.resetPassword()}`);
} else {
  console.error('usage: node dist/admin.js init <username> [--force] | reset-password');
  process.exit(2);
}
