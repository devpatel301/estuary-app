# Estuary's site

`https://estuary.devs.surf`: what Estuary is (`/`) and its privacy policy (`/privacy`, the one the
Google Play listing and Settings › About link to). Static: SvelteKit 3 with adapter-static, every
page prerendered to plain HTML and CSS, no JavaScript in the pages. Caddy serves the files; there
is no server code, nothing is stored and Caddy keeps no access log.

All dependencies are MIT-licensed and pinned exactly in `package.json`: `@sveltejs/kit`,
`@sveltejs/adapter-static`, `@sveltejs/vite-plugin-svelte`, `svelte` and `vite`.

## Build

```sh
npm ci
npm run build      # → build/
npm run dev        # local preview while editing
```

SvelteKit 3 takes its configuration in `vite.config.js` (there is no `svelte.config.js`), and
`#lib/…` (declared in `package.json` › `imports`) replaces `$lib/…`.

## Deploy

The machine (`ssh ubuntu@estuary.devs.surf`, Ubuntu; on campus Wi-Fi port 22 needs Cloudflare
WARP) runs Caddy from Caddy's apt repository.

1. Copy `build/` to the server and put it in place:
   ```sh
   scp -r build ubuntu@estuary.devs.surf:/tmp/estuary-site
   ssh ubuntu@estuary.devs.surf 'sudo rm -rf /var/www/estuary && sudo mkdir -p /var/www && sudo mv /tmp/estuary-site /var/www/estuary && sudo chown -R root:root /var/www/estuary && sudo chmod -R a+rX /var/www/estuary'
   ```
2. Only when `deploy/Caddyfile` changed: copy it to `/etc/caddy/Caddyfile`, then
   `sudo caddy validate --config /etc/caddy/Caddyfile && sudo systemctl reload caddy`.

First setup of HTTPS (done once, 2026-12-03): `deploy/caddy-zerossl.conf` goes to
`/etc/systemd/system/caddy.service.d/zerossl.conf`, and `/etc/caddy/zerossl.env` (root, mode 600)
holds `ZEROSSL_EAB_KID=…` and `ZEROSSL_EAB_HMAC=…` from a free ZeroSSL account (Developer › EAB
credentials), so Caddy can fall back to ZeroSSL when Let's Encrypt's limits for devs.surf are hit.
Ports 80 and 443 are open in the machine's iptables (saved with netfilter-persistent).
