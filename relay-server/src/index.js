import fs from 'node:fs';
import path from 'node:path';
import { createRelay } from './relay.js';

const port = Number.parseInt(process.env.PORT ?? '8080', 10);
const host = process.env.HOST ?? '0.0.0.0';
const dataFile = path.resolve(process.env.DATA_FILE ?? 'data/relay-state.json');
const tls =
  process.env.TLS_CERT && process.env.TLS_KEY
    ? { cert: fs.readFileSync(process.env.TLS_CERT), key: fs.readFileSync(process.env.TLS_KEY) }
    : null;

const relay = await createRelay({ port, host, dataFile, tls });

for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, async () => {
    await relay.close();
    process.exit(0);
  });
}
