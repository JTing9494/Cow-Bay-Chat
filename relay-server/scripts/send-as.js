// Manual QA helper: sign in to the relay as a throwaway account and send one message.
//   node scripts/send-as.js <fromUsername> <toUsername> "<text>" [ws://127.0.0.1:8080/ws]
// The account's device token is kept in data/qa-tokens.json so repeated runs reuse it.
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import WebSocket from 'ws';

const [from, to, text, url = 'ws://127.0.0.1:8080/ws'] = process.argv.slice(2);
if (!from || !to || !text) {
  console.error('usage: node scripts/send-as.js <from> <to> "<text>" [url]');
  process.exit(2);
}

const tokenFile = path.resolve('data/qa-tokens.json');
const tokens = fs.existsSync(tokenFile) ? JSON.parse(fs.readFileSync(tokenFile, 'utf8')) : {};
tokens[from] ??= crypto.randomBytes(32).toString('hex');
fs.mkdirSync(path.dirname(tokenFile), { recursive: true });
fs.writeFileSync(tokenFile, JSON.stringify(tokens, null, 2));

const id = `qa_${crypto.randomUUID().slice(0, 12)}`;
const ws = new WebSocket(url);
const timer = setTimeout(() => {
  console.error('timed out');
  process.exit(1);
}, 10_000);

ws.on('open', () => {
  ws.send(JSON.stringify({ type: 'AUTH', id: 'auth_qa', senderUsername: from, senderDisplayName: from, authToken: tokens[from] }));
});
ws.on('message', (data) => {
  const frame = JSON.parse(data.toString());
  if (frame.type === 'AUTH_OK') {
    ws.send(JSON.stringify({ type: 'CHAT_MESSAGE', id, recipientUsername: to, body: text }));
  } else if (frame.type === 'AUTH_ERROR' || frame.type === 'ERROR') {
    console.error(`${frame.type}: ${frame.status} ${frame.body}`);
    process.exit(1);
  } else if (frame.id === id && (frame.type === 'ACK' || frame.type === 'QUEUED')) {
    console.log(`@${from} -> @${to} ${id}: ${frame.status}`);
    clearTimeout(timer);
    ws.close();
  }
});
ws.on('error', (err) => {
  console.error(err.message);
  process.exit(1);
});
