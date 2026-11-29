// CowBay Chat reference relay.
//
// Trust model: the relay, not the client, decides who a frame is from and who receives it.
// - A connection must send AUTH first. The first AUTH for a username claims it with that
//   device's 256-bit authToken (stored as a scrypt hash); later AUTHs must present the same token.
// - Sender fields on every relayed frame are overwritten with the authenticated identity.
// - A CHAT_MESSAGE goes only to the sockets of its recipientUsername, or into that user's
//   offline queue. Nothing is ever broadcast.
// - Message text and tokens are never written to the console log.

import crypto from 'node:crypto';
import fs from 'node:fs';
import http from 'node:http';
import https from 'node:https';
import path from 'node:path';
import { WebSocketServer } from 'ws';

const USERNAME_RE = /^[a-z0-9_]{3,24}$/;
const TOKEN_RE = /^[0-9a-f]{64}$/;
const MESSAGE_ID_RE = /^[A-Za-z0-9_-]{1,64}$/;
const MAX_BODY_CHARS = 4000;
const MAX_DISPLAY_NAME_CHARS = 64;
const MAX_QUEUE_PER_USER = 200;
const SEEN_IDS_PER_USER = 2000;
const AUTH_TIMEOUT_MS = 10_000;
const RATE_WINDOW_MS = 10_000;
const RATE_MAX_FRAMES = 60;
const MAX_FRAME_BYTES = 64 * 1024;

const CLOSE_AUTH_REQUIRED = 4401;
const CLOSE_AUTH_FAILED = 4403;
const CLOSE_RATE_LIMITED = 4429;

export function normalizeUsername(raw) {
  return typeof raw === 'string' ? raw.trim().replace(/^@/, '').toLowerCase() : '';
}

function cleanText(raw, maxChars) {
  if (typeof raw !== 'string') return '';
  const trimmed = raw.trim();
  return trimmed.length > maxChars ? trimmed.slice(0, maxChars) : trimmed;
}

function hashToken(token, saltHex) {
  return crypto.scryptSync(token, Buffer.from(saltHex, 'hex'), 32).toString('hex');
}

/**
 * Starts a relay. Resolves once listening with { port, close() }.
 * Pass port 0 to pick a free port (used by the tests).
 */
export function createRelay({
  port = 8080,
  host = '0.0.0.0',
  wsPath = '/ws',
  dataFile = null,
  tls = null,
  log = (line) => console.log(`[relay] ${line}`),
} = {}) {
  const state = loadState(dataFile);
  /** username -> Set<WebSocket> of authenticated connections */
  const online = new Map();
  /** username -> { ids: Set<string>, order: string[] } recently accepted message ids */
  const seen = new Map();

  function saveState() {
    if (!dataFile) return;
    fs.mkdirSync(path.dirname(dataFile), { recursive: true });
    const tmp = `${dataFile}.tmp`;
    fs.writeFileSync(tmp, JSON.stringify(state, null, 2));
    fs.renameSync(tmp, dataFile);
  }

  function send(ws, frame) {
    if (ws.readyState === ws.OPEN) ws.send(JSON.stringify({ timestamp: Date.now(), ...frame }));
  }

  function sendError(ws, code, message, id = '') {
    send(ws, { type: 'ERROR', id, status: code, body: message });
  }

  function markSeen(username, id) {
    let entry = seen.get(username);
    if (!entry) {
      entry = { ids: new Set(), order: [] };
      seen.set(username, entry);
    }
    if (entry.ids.has(id)) return false;
    entry.ids.add(id);
    entry.order.push(id);
    if (entry.order.length > SEEN_IDS_PER_USER) entry.ids.delete(entry.order.shift());
    return true;
  }

  /** Sends to every open socket of `username`; returns true if at least one received it. */
  function pushToUser(username, frame) {
    const sockets = online.get(username);
    if (!sockets) return false;
    let delivered = false;
    for (const ws of sockets) {
      // A socket that is already closing would silently drop the frame, so it does not count.
      if (ws.readyState !== ws.OPEN) continue;
      send(ws, frame);
      delivered = true;
    }
    return delivered;
  }

  /** Live delivery, else offline queue. Returns 'DELIVERED', 'QUEUED' or 'QUEUE_FULL'. */
  function deliverOrQueue(username, frame) {
    if (pushToUser(username, frame)) return 'DELIVERED';
    const queue = (state.queues[username] ??= []);
    if (queue.length >= MAX_QUEUE_PER_USER) return 'QUEUE_FULL';
    queue.push(frame);
    saveState();
    return 'QUEUED';
  }

  function receiptFor(frame, fromAccount) {
    return {
      type: 'DELIVERED',
      id: frame.id,
      senderId: fromAccount.id,
      senderUsername: fromAccount.username,
      recipientUsername: frame.senderUsername,
    };
  }

  function flushQueue(username) {
    const queue = state.queues[username];
    if (!queue || queue.length === 0) return;
    delete state.queues[username];
    saveState();
    const account = state.accounts[username];
    for (const frame of queue) {
      pushToUser(username, frame);
      if (frame.type === 'CHAT_MESSAGE') {
        deliverOrQueue(frame.senderUsername, receiptFor(frame, account));
      }
    }
    log(`flushed ${queue.length} queued frame(s) to @${username}`);
  }

  function authenticate(env) {
    const username = normalizeUsername(env.senderUsername);
    if (!USERNAME_RE.test(username)) {
      return { ok: false, code: 'BAD_USERNAME', message: 'Username must be 3-24 lowercase letters, numbers or underscores.' };
    }
    const token = typeof env.authToken === 'string' ? env.authToken.toLowerCase() : '';
    if (!TOKEN_RE.test(token)) {
      return { ok: false, code: 'BAD_TOKEN', message: 'authToken must be 64 hex characters.' };
    }
    const displayName = cleanText(env.senderDisplayName, MAX_DISPLAY_NAME_CHARS) || username;
    const existing = state.accounts[username];
    if (!existing) {
      const salt = crypto.randomBytes(16).toString('hex');
      const account = {
        id: `acct_${crypto.randomUUID()}`,
        username,
        displayName,
        salt,
        tokenHash: hashToken(token, salt),
        createdAt: Date.now(),
      };
      state.accounts[username] = account;
      saveState();
      return { ok: true, created: true, account };
    }
    const expected = Buffer.from(existing.tokenHash, 'hex');
    const actual = Buffer.from(hashToken(token, existing.salt), 'hex');
    if (expected.length !== actual.length || !crypto.timingSafeEqual(expected, actual)) {
      return { ok: false, code: 'BAD_CREDENTIALS', message: `@${username} is registered to a different device.` };
    }
    if (existing.displayName !== displayName) {
      existing.displayName = displayName;
      saveState();
    }
    return { ok: true, created: false, account: existing };
  }

  function handleChat(ws, account, env) {
    const id = typeof env.id === 'string' ? env.id : '';
    if (!MESSAGE_ID_RE.test(id)) return sendError(ws, 'BAD_ID', 'Message id must be 1-64 letters, digits, _ or -.');
    const to = normalizeUsername(env.recipientUsername);
    if (!USERNAME_RE.test(to)) return sendError(ws, 'BAD_RECIPIENT', 'recipientUsername is missing or invalid.', id);
    if (to === account.username) return sendError(ws, 'BAD_RECIPIENT', 'Cannot message yourself.', id);
    const body = typeof env.body === 'string' ? env.body : '';
    if (body.trim().length === 0 || body.length > MAX_BODY_CHARS) {
      return sendError(ws, 'BAD_BODY', `Message body must be 1-${MAX_BODY_CHARS} characters.`, id);
    }
    const replyToBody = typeof env.replyToBody === 'string' ? env.replyToBody.slice(0, MAX_BODY_CHARS) : null;

    if (!markSeen(account.username, id)) {
      // Client retried a message we already accepted: confirm again, relay nothing.
      return send(ws, { type: 'ACK', id, status: 'DUPLICATE' });
    }

    const frame = {
      type: 'CHAT_MESSAGE',
      id,
      conversationId: '',
      senderId: account.id,
      senderUsername: account.username,
      senderDisplayName: account.displayName,
      // Recipients match on username; the sender's local id for them means nothing here.
      recipientId: '',
      recipientUsername: to,
      body,
      replyToBody,
      status: 'RELAYED',
      timestamp: Date.now(),
    };
    const outcome = deliverOrQueue(to, frame);
    log(`@${account.username} -> @${to} ${id} ${outcome}`);
    if (outcome === 'DELIVERED') send(ws, { type: 'ACK', id, recipientUsername: to, status: 'DELIVERED' });
    else if (outcome === 'QUEUED') send(ws, { type: 'QUEUED', id, recipientUsername: to, status: 'QUEUED' });
    else sendError(ws, 'QUEUE_FULL', `@${to} has too many undelivered messages.`, id);
  }

  function handleReceipt(ws, account, env, type) {
    const id = typeof env.id === 'string' ? env.id : '';
    const to = normalizeUsername(env.recipientUsername);
    if (!MESSAGE_ID_RE.test(id) || !USERNAME_RE.test(to)) {
      return sendError(ws, 'BAD_RECEIPT', 'Receipts need a message id and recipientUsername.', id);
    }
    deliverOrQueue(to, {
      type,
      id,
      senderId: account.id,
      senderUsername: account.username,
      recipientUsername: to,
    });
  }

  function handleTyping(account, env) {
    const to = normalizeUsername(env.recipientUsername);
    if (!USERNAME_RE.test(to)) return;
    pushToUser(to, { type: 'TYPING', senderId: account.id, senderUsername: account.username, recipientUsername: to });
  }

  const server = tls
    ? https.createServer({ cert: tls.cert, key: tls.key }, healthHandler)
    : http.createServer(healthHandler);
  const wss = new WebSocketServer({ server, path: wsPath, maxPayload: MAX_FRAME_BYTES });

  wss.on('connection', (ws, req) => {
    let account = null;
    let windowStart = Date.now();
    let framesInWindow = 0;
    const remote = req.socket.remoteAddress;
    const authTimer = setTimeout(() => {
      if (!account) ws.close(CLOSE_AUTH_REQUIRED, 'AUTH required');
    }, AUTH_TIMEOUT_MS);

    ws.on('message', (data, isBinary) => {
      const now = Date.now();
      if (now - windowStart > RATE_WINDOW_MS) {
        windowStart = now;
        framesInWindow = 0;
      }
      if (++framesInWindow > RATE_MAX_FRAMES) return ws.close(CLOSE_RATE_LIMITED, 'Rate limited');
      if (isBinary) return sendError(ws, 'BAD_FRAME', 'Only text frames are supported.');

      let env;
      try {
        env = JSON.parse(data.toString('utf8'));
      } catch {
        return sendError(ws, 'BAD_JSON', 'Frame is not valid JSON.');
      }
      if (!env || typeof env !== 'object' || typeof env.type !== 'string') {
        return sendError(ws, 'BAD_FRAME', 'Frame needs a string "type".');
      }
      const type = env.type.toUpperCase();

      if (!account) {
        if (type !== 'AUTH') {
          sendError(ws, 'AUTH_REQUIRED', 'Send AUTH before any other frame.');
          return ws.close(CLOSE_AUTH_REQUIRED, 'AUTH required');
        }
        const result = authenticate(env);
        if (!result.ok) {
          log(`auth rejected from ${remote}: ${result.code}`);
          send(ws, { type: 'AUTH_ERROR', id: typeof env.id === 'string' ? env.id : '', status: result.code, body: result.message });
          return ws.close(CLOSE_AUTH_FAILED, result.code);
        }
        clearTimeout(authTimer);
        account = result.account;
        if (!online.has(account.username)) online.set(account.username, new Set());
        online.get(account.username).add(ws);
        log(`@${account.username} ${result.created ? 'registered' : 'authenticated'} from ${remote}`);
        send(ws, {
          type: 'AUTH_OK',
          id: typeof env.id === 'string' ? env.id : '',
          recipientId: account.id,
          recipientUsername: account.username,
          status: result.created ? 'REGISTERED' : 'VERIFIED',
        });
        flushQueue(account.username);
        return;
      }

      switch (type) {
        case 'AUTH':
          return sendError(ws, 'ALREADY_AUTHENTICATED', 'This connection is already authenticated.');
        case 'CHAT_MESSAGE':
          return handleChat(ws, account, env);
        case 'DELIVERED':
        case 'READ_RECEIPT':
          return handleReceipt(ws, account, env, type);
        case 'TYPING':
          return handleTyping(account, env);
        default:
          return sendError(ws, 'UNSUPPORTED_TYPE', `Frame type ${type} is not supported.`);
      }
    });

    ws.on('close', () => {
      clearTimeout(authTimer);
      if (!account) return;
      const sockets = online.get(account.username);
      sockets?.delete(ws);
      if (sockets && sockets.size === 0) online.delete(account.username);
    });
    ws.on('error', () => {});
  });

  return new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(port, host, () => {
      const actualPort = server.address().port;
      log(`listening on ${tls ? 'wss' : 'ws'}://${host}:${actualPort}${wsPath}`);
      resolve({
        port: actualPort,
        close: () =>
          new Promise((done) => {
            for (const client of wss.clients) client.terminate();
            wss.close(() => server.close(() => done()));
          }),
      });
    });
  });
}

function healthHandler(req, res) {
  if (req.url === '/healthz') {
    res.writeHead(200, { 'content-type': 'text/plain' });
    return res.end('ok');
  }
  res.writeHead(404);
  res.end();
}

function loadState(dataFile) {
  const empty = { accounts: {}, queues: {} };
  if (!dataFile || !fs.existsSync(dataFile)) return empty;
  const parsed = JSON.parse(fs.readFileSync(dataFile, 'utf8'));
  return { accounts: parsed.accounts ?? {}, queues: parsed.queues ?? {} };
}
