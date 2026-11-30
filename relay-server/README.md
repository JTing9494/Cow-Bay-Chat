# CowBay Chat relay server

Reference WebSocket relay for the Android app. It is the part of the system that decides who a
message is from and who receives it, so the app no longer has to trust other clients.

## What it guarantees

| Rule | How |
|---|---|
| Only the owner of a username can sign in as it | The first `AUTH` for a username claims it with that device's 256-bit `authToken`. The relay stores a scrypt hash of the token, never the token, and later sign-ins must present the same token (else `AUTH_ERROR` + close `4403`). |
| No frame is accepted before sign-in | Anything other than `AUTH` first closes the socket with `4401`; no `AUTH` within 10 s also closes it. |
| Senders cannot be spoofed | `senderId`, `senderUsername` and `senderDisplayName` on every relayed frame are overwritten with the authenticated account. |
| Private messages reach only their recipient | A `CHAT_MESSAGE` is sent only to the sockets of `recipientUsername`, or to that user's offline queue. Nothing is broadcast. |
| Retries are not duplicated | A message id already accepted from that sender is acknowledged again (`ACK` / `DUPLICATE`) and not relayed. |
| Logs hold no secrets | The console log records usernames, message ids and outcomes, never message text or tokens. |

One device per username: the token lives on the phone that first claimed the name. Signing in to
the same username from a second phone is rejected by design.

## Protocol

All frames are JSON objects with a `type`.

| Direction | `type` | Meaning |
|---|---|---|
| app → relay | `AUTH` | `senderUsername`, `senderDisplayName`, `authToken` (64 hex). |
| relay → app | `AUTH_OK` | Signed in. `recipientId` is the relay account id; `status` is `REGISTERED` or `VERIFIED`. The app treats the socket as connected only after this. |
| relay → app | `AUTH_ERROR` | `status` = `BAD_USERNAME`, `BAD_TOKEN` or `BAD_CREDENTIALS`; socket closes. |
| app → relay | `CHAT_MESSAGE` | `id`, `recipientUsername`, `body` (1–4000 chars), optional `replyToBody`. |
| relay → app | `CHAT_MESSAGE` | Same message with relay-verified sender fields and `recipientId` = `""`. |
| relay → sender | `ACK` / `QUEUED` | Delivered live / stored for an offline recipient. |
| relay → sender | `DELIVERED` | A queued message reached the recipient. |
| app ↔ relay | `READ_RECEIPT` | `id` of the read message, `recipientUsername` = its sender. |
| relay → app | `ERROR` | `status` names the problem (`BAD_RECIPIENT`, `QUEUE_FULL`, …). |

## Run it

Needs Node.js 20 or newer.

```powershell
cd relay-server
npm install
npm start
```

It listens on `ws://0.0.0.0:8080/ws` and keeps accounts and the offline queue in
`data/relay-state.json` (git-ignored). Environment variables: `PORT`, `HOST`, `DATA_FILE`, and
`TLS_CERT` + `TLS_KEY` (PEM paths) to serve `wss://`. Health check: `GET /healthz`.

Release builds of the app only accept `wss://`. Debug builds also accept `ws://` for local testing.

### Point the app at it

| Where the app runs | Relay URL to enter on the Sync & Profile tab |
|---|---|
| Android emulator | `ws://10.0.2.2:8080/ws` |
| Phone over USB | Run `adb reverse tcp:8080 tcp:8080`, then use `ws://127.0.0.1:8080/ws` |
| Phone on the same Wi-Fi | `ws://<computer's LAN IP>:8080/ws` (allow port 8080 in the firewall) |

## Test it

```powershell
npm test
```

The tests sign in Alice, Bob and Carol and check isolation, spoofing, token theft, sign-in
gating, the offline queue, duplicate ids, receipts and persistence across restarts.

For manual QA, send a message from a throwaway account to a user signed in on the phone:

```powershell
node scripts/send-as.js alice <phone username> "hello from alice"
```
