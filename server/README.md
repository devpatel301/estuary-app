# Estuary server

The small server at `estuary.devs.surf` that the app asks for updates. It:

- says whether a newer version exists, with what's new;
- serves the APKs;
- keeps anonymous usage numbers from installs that share them;
- shows those numbers on a password-protected page.

It is one Express app in TypeScript. Its only runtime dependency is `express`. It keeps everything in memory and writes it to `state.json` in the data directory:

- the usage numbers every few minutes (`SAVE_EVERY_MINUTES`) and when it stops;
- releases as soon as they're uploaded.

## What it stores

What the app sends depends on the user's choice:

- **Shares usage numbers:** the app sends `POST /api/v1/check` at most about once a day. The report has:
  - a random install ID, made on the phone when the user chose and tied to nothing else;
  - the Android version and SDK level;
  - the app version;
  - how many Matrix and WhatsApp accounts are signed in.

  The server keeps the latest report for each install, with dates but no times. Opting out sends `DELETE /api/v1/installs/<id>`, which removes that install's report.
- **Doesn't share:** the app asks `GET /api/v1/latest`, which stores nothing.

No IP addresses are stored or logged. Rate limits count requests per address in memory and forget them within minutes, and Caddy keeps no access log.

## The numbers

Open `https://estuary.devs.surf/admin` and sign in. It shows the raw counts:

- totals;
- by Android version;
- by app version;
- by networks (accounts per install);
- every combination of these;
- the releases.

Each count covers all installs, and those active in the last 30 days. `/admin/stats.json` gives the same as JSON.

The login is one user. The password and a recovery key are stored only as scrypt hashes, in `auth.json` in the data directory. Sessions last 12 hours and are kept in memory, so a restart signs you out. After 5 wrong tries, an address waits 15 minutes.

- **Change the password:** on the page, when signed in.
- **Forgot the password:** "Forgot the password?" sets a new one with the recovery key. The key is then spent, and the page shows a new one, once.
- **Lost both:** reset the password on the server:

  ```sh
  cd /opt/estuary-server
  sudo -u estuary env DATA_DIR=/var/lib/estuary-server node dist/admin.js reset-password
  ```

  `init <username> --force` makes a new login, with a new recovery key.

## API

| Request | Who | What |
|---|---|---|
| `GET /api/v1/latest` | anyone | The newest published releases with their notes. |
| `POST /api/v1/check` | the app, if sharing | Stores the report and returns the newer releases. |
| `DELETE /api/v1/installs/:id` | the app, on opt-out | Deletes the report. |
| `GET /download/:version/Estuary-:version.apk` | anyone | The APK. |
| `PUT /api/v1/releases/:version/apk` | `UPLOAD_TOKEN` | Uploads the APK (CI). Needs the header `X-Version-Code`. |
| `PUT /api/v1/releases/:version/patches/:from` | `UPLOAD_TOKEN` | Uploads a zstd patch from the APK of versionCode `:from` (CI, before publishing). Needs the header `X-From-Sha256`: that APK's SHA-256. Listed with the release as `patches`; uploading the APK again drops them. |
| `PUT /api/v1/releases/:version/notes` | `UPLOAD_TOKEN` | Uploads what's new, in Markdown (CI). |
| `POST /api/v1/releases/:version/publish` | `UPLOAD_TOKEN` | Publishes the release (CI). Send `{"sha256": …}`; the APK on the server must have that hash. |

CI uploads over HTTPS with the token; it never needs SSH. `GET /` is a page with a download link, for installing by hand.

## Develop

```sh
npm ci
npm test          # node:test, against a temporary data directory (Node 23.6+ runs the .ts files)
npm run check     # TypeScript type check
npm run dev       # runs src/ directly (Node 23.6+)
npm run build     # the JavaScript that's deployed, in dist/
```

Ubuntu's Node 22 is built without TypeScript support, so the server deploys the compiled `dist/`.

## Deploy

On Ubuntu, with its own `nodejs` package (patched by Ubuntu) and Caddy from Caddy's own apt repository (Ubuntu's Caddy 2.6 is too old for ARI renewals).

1. Build locally: `npm run build`. Then copy `dist/`, `deploy/`, `package.json` and `package-lock.json` to `/opt/estuary-server`, and run `npm ci --omit=dev` there. Copying a local `node_modules` from `npm ci --omit=dev` also works: it is plain JavaScript.
2. Create the user and data directory:
   - `useradd --system --home-dir /var/lib/estuary-server --shell /usr/sbin/nologin estuary`
   - `install -d -o estuary -g estuary -m 700 /var/lib/estuary-server`
3. Copy `deploy/estuary-server.env.example` to `/etc/estuary-server.env` (mode 600) and set `UPLOAD_TOKEN` (`openssl rand -hex 32`). The same value goes in the Woodpecker secret `estuary_server_token`.
4. Make the login, which prints the password and recovery key once:
   `sudo -u estuary env DATA_DIR=/var/lib/estuary-server node dist/admin.js init <username>`
5. Install `deploy/estuary-server.service` and run `systemctl enable --now estuary-server`.
6. Install Caddy from its repository (caddyserver.com/docs/install, "Debian, Ubuntu"). Then:
   - put `deploy/caddy-zerossl.conf` in `/etc/systemd/system/caddy.service.d/zerossl.conf`;
   - write `/etc/caddy/zerossl.env` (mode 600) with `ZEROSSL_EAB_KID=…` and `ZEROSSL_EAB_HMAC=…`, from a free ZeroSSL account (Developer › EAB credentials);
   - put `deploy/Caddyfile` in `/etc/caddy/Caddyfile`;
   - run `systemctl daemon-reload && systemctl restart caddy`.
   Caddy gets and renews the certificate.
7. Open the firewall for ports 80 and 443. The Oracle Cloud Ubuntu image rejects everything but SSH in iptables:
   - `iptables -I INPUT 5 -p tcp -m state --state NEW -m tcp --dport 443 -j ACCEPT`, then the same for 80;
   - `netfilter-persistent save`.

**Certificates:** these come from Let's Encrypt first, and from ZeroSSL if Let's Encrypt can't issue one.
- Let's Encrypt allows 50 new certificates per registered domain per week, and `devs.surf` has other subdomains, so a new certificate can be refused for a while (`rateLimited` in `journalctl -u caddy`).
- Renewals through ARI, which Caddy 2.8 and newer uses, are exempt from Let's Encrypt's rate limits.
- ZeroSSL has its own limits and is the fallback for both cases.
- Watch the expiry from outside anyway: a free uptime monitor with certificate alerts, on `https://estuary.devs.surf/healthz`.
