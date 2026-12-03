// Starts Estuary's server. Configuration comes from the environment (see server/README.md).

import { createApp } from './app.ts';

const { app, close } = createApp({
  dataDir: process.env.DATA_DIR ?? 'data',
  publicUrl: (process.env.PUBLIC_URL ?? 'https://estuary.devs.surf').replace(/\/+$/, ''),
  uploadToken: process.env.UPLOAD_TOKEN ?? '',
  rateLimit: Number(process.env.RATE_LIMIT ?? 60),
  saveEveryMs: Number(process.env.SAVE_EVERY_MINUTES ?? 5) * 60_000,
  secureCookies: process.env.INSECURE_COOKIES !== '1',
});
if (!process.env.UPLOAD_TOKEN) console.warn('UPLOAD_TOKEN is not set: releases cannot be uploaded');

const port = Number(process.env.PORT ?? 8080);
const host = process.env.HOST ?? '127.0.0.1';
const server = app.listen(port, host, () => {
  console.log(`estuary-server listening on ${host}:${port}`);
});

// systemd stops the service with SIGTERM: write the numbers in memory first.
for (const signal of ['SIGTERM', 'SIGINT'] as const) {
  process.on(signal, () => {
    close();
    server.close(() => process.exit(0));
    setTimeout(() => process.exit(0), 5_000).unref();
  });
}
