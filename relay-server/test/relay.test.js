import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { after, before, describe, test } from 'node:test';
import WebSocket from 'ws';
import { createRelay } from '../src/relay.js';

const quiet = () => {};
const newToken = () => crypto.randomBytes(32).toString('hex');

/** Test client that records every frame and lets a test wait for a matching one. */
async function connect(port) {
  const ws = new WebSocket(`ws://127.0.0.1:${port}/ws`);
  const inbox = [];
  const waiters = [];
  let closeInfo = null;
  ws.on('message', (data) => {
    const frame = JSON.parse(data.toString());
    inbox.push(frame);
    for (const w of [...waiters]) {
      if (w.pred(frame)) {
        waiters.splice(waiters.indexOf(w), 1);
        w.resolve(frame);
      }
    }
  });
  const closed = new Promise((resolve) => ws.on('close', (code) => resolve((closeInfo = code))));
  await new Promise((resolve, reject) => {
    ws.once('open', resolve);
    ws.once('error', reject);
  });
  return {
    ws,
    inbox,
    closed,
    send: (frame) => ws.send(JSON.stringify(frame)),
    waitFor(pred, ms = 2000) {
      const hit = inbox.find(pred);
      if (hit) return Promise.resolve(hit);
      return new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error('timed out waiting for frame')), ms);
        waiters.push({ pred, resolve: (f) => (clearTimeout(timer), resolve(f)) });
      });
    },
    get closeCode() {
      return closeInfo;
    },
  };
}

async function login(port, username, token) {
  const client = await connect(port);
  client.send({ type: 'AUTH', id: `auth_${username}`, senderUsername: username, senderDisplayName: username, authToken: token });
  const reply = await client.waitFor((f) => f.type === 'AUTH_OK' || f.type === 'AUTH_ERROR');
  return { client, reply };
}

const settle = (ms = 150) => new Promise((r) => setTimeout(r, ms));

/** Closes clients and waits until the server has seen each close. */
async function closeAll(...clients) {
  for (const c of clients) c.ws.close();
  await Promise.all(clients.map((c) => c.closed));
}
const chats = (client) => client.inbox.filter((f) => f.type === 'CHAT_MESSAGE');

describe('relay', () => {
  let relay;
  let dataFile;
  const tokens = { alice: newToken(), bob: newToken(), carol: newToken() };

  before(async () => {
    dataFile = path.join(fs.mkdtempSync(path.join(os.tmpdir(), 'cowbay-relay-')), 'state.json');
    relay = await createRelay({ port: 0, host: '127.0.0.1', dataFile, log: quiet });
  });

  after(async () => {
    await relay.close();
  });

  test('Alice to Bob reaches Bob only; Carol sees nothing', async () => {
    const alice = (await login(relay.port, 'alice', tokens.alice)).client;
    const bob = (await login(relay.port, 'bob', tokens.bob)).client;
    const carol = (await login(relay.port, 'carol', tokens.carol)).client;

    alice.send({ type: 'CHAT_MESSAGE', id: 'm_iso_1', recipientUsername: 'bob', body: 'secret for bob' });

    const got = await bob.waitFor((f) => f.type === 'CHAT_MESSAGE' && f.id === 'm_iso_1');
    assert.equal(got.body, 'secret for bob');
    assert.equal(got.senderUsername, 'alice');
    assert.equal(got.recipientUsername, 'bob');
    const ack = await alice.waitFor((f) => f.type === 'ACK' && f.id === 'm_iso_1');
    assert.equal(ack.status, 'DELIVERED');

    await settle();
    assert.equal(chats(carol).length, 0);
    assert.ok(!JSON.stringify(carol.inbox).includes('secret for bob'));
    await closeAll(alice, bob, carol);
  });

  test('sender fields are overwritten with the authenticated identity', async () => {
    const bob = (await login(relay.port, 'bob', tokens.bob)).client;
    const carol = (await login(relay.port, 'carol', tokens.carol)).client;

    carol.send({
      type: 'CHAT_MESSAGE',
      id: 'm_spoof_1',
      senderId: 'usr_alice',
      senderUsername: 'alice',
      senderDisplayName: 'Alice',
      recipientUsername: 'bob',
      body: 'pretending to be alice',
    });

    const got = await bob.waitFor((f) => f.id === 'm_spoof_1');
    assert.equal(got.senderUsername, 'carol');
    assert.notEqual(got.senderId, 'usr_alice');
    assert.match(got.senderId, /^acct_/);
    await closeAll(bob, carol);
  });

  test('a claimed username rejects a different device token', async () => {
    const { client, reply } = await login(relay.port, 'alice', newToken());
    assert.equal(reply.type, 'AUTH_ERROR');
    assert.equal(reply.status, 'BAD_CREDENTIALS');
    assert.equal(await client.closed, 4403);
  });

  test('frames before AUTH close the connection', async () => {
    const client = await connect(relay.port);
    client.send({ type: 'CHAT_MESSAGE', id: 'm_noauth', recipientUsername: 'bob', body: 'hi' });
    assert.equal(await client.closed, 4401);
  });

  test('messages to an offline user are queued, then delivered with a receipt', async () => {
    const alice = (await login(relay.port, 'alice', tokens.alice)).client;
    alice.send({ type: 'CHAT_MESSAGE', id: 'm_queue_1', recipientUsername: 'bob', body: 'while you were away' });
    const queued = await alice.waitFor((f) => f.id === 'm_queue_1');
    assert.equal(queued.type, 'QUEUED');

    const bob = (await login(relay.port, 'bob', tokens.bob)).client;
    const got = await bob.waitFor((f) => f.type === 'CHAT_MESSAGE' && f.id === 'm_queue_1');
    assert.equal(got.body, 'while you were away');
    const receipt = await alice.waitFor((f) => f.type === 'DELIVERED' && f.id === 'm_queue_1');
    assert.equal(receipt.senderUsername, 'bob');
    await closeAll(alice, bob);
  });

  test('a retried message id is delivered once', async () => {
    const alice = (await login(relay.port, 'alice', tokens.alice)).client;
    const bob = (await login(relay.port, 'bob', tokens.bob)).client;
    const frame = { type: 'CHAT_MESSAGE', id: 'm_dup_1', recipientUsername: 'bob', body: 'only once' };

    alice.send(frame);
    alice.send(frame);

    const dup = await alice.waitFor((f) => f.type === 'ACK' && f.id === 'm_dup_1' && f.status === 'DUPLICATE');
    assert.ok(dup);
    await settle();
    assert.equal(chats(bob).filter((f) => f.id === 'm_dup_1').length, 1);
    await closeAll(alice, bob);
  });

  test('read receipts are routed to the named user with the real sender', async () => {
    const alice = (await login(relay.port, 'alice', tokens.alice)).client;
    const bob = (await login(relay.port, 'bob', tokens.bob)).client;

    bob.send({ type: 'READ_RECEIPT', id: 'm_iso_1', senderUsername: 'carol', recipientUsername: 'alice' });

    const receipt = await alice.waitFor((f) => f.type === 'READ_RECEIPT' && f.id === 'm_iso_1');
    assert.equal(receipt.senderUsername, 'bob');
    await closeAll(alice, bob);
  });

  test('accounts survive a restart', async () => {
    await relay.close();
    relay = await createRelay({ port: 0, host: '127.0.0.1', dataFile, log: quiet });

    const ok = await login(relay.port, 'bob', tokens.bob);
    assert.equal(ok.reply.type, 'AUTH_OK');
    assert.equal(ok.reply.status, 'VERIFIED');
    await closeAll(ok.client);

    const stolen = await login(relay.port, 'bob', newToken());
    assert.equal(stolen.reply.status, 'BAD_CREDENTIALS');
    const saved = fs.readFileSync(dataFile, 'utf8');
    assert.ok(!saved.includes(tokens.bob), 'raw tokens must not be stored');
  });
});
