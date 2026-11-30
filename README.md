# CowBay Chat

An Android chat app (Kotlin, Jetpack Compose, Room) with a small Node.js relay server.
Messages are stored on the phone first, then sent through the relay to the other user's phone.

| Folder | What it is |
|---|---|
| `app/` | The Android app (`com.aistudio.pulsechat.qmvwkt`). |
| `app/schemas/` | Room database schema for each version, exported by the build. Commit changes to it. |
| `relay-server/` | The WebSocket relay. Protocol, guarantees and options are in [relay-server/README.md](relay-server/README.md). |

## Build and test

Needs JDK 21 and the Android SDK (API 36).

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. With a phone connected over
USB debugging, `.\gradlew.bat :app:installDebug` installs it.

CI (`.github/workflows/ci.yml`) runs the same commands plus the relay tests on every pull request.

## Run it on a real phone

1. Start the relay on your computer:

   ```powershell
   cd relay-server
   npm install
   npm start
   ```

   It prints `listening on ws://0.0.0.0:8080/ws`.

2. Make the relay reachable from the phone. Pick one:

   | Setup | What to do | Relay address in the app |
   |---|---|---|
   | Phone on USB (easiest) | `adb reverse tcp:8080 tcp:8080`. Repeat it whenever the cable is reconnected. | `ws://127.0.0.1:8080/ws` |
   | Phone on the same Wi-Fi | Allow inbound TCP 8080 in the computer's firewall and find its LAN IP (`ipconfig`). | `ws://<LAN IP>:8080/ws` |
   | Android emulator | Nothing. | `ws://10.0.2.2:8080/ws` |
   | Release build, any network | Host the relay with TLS (`TLS_CERT` and `TLS_KEY`, or behind an HTTPS reverse proxy). | `wss://<your host>/ws` |

   Debug builds accept `ws://` and `wss://`. Release builds accept only `wss://`; the app refuses
   anything else before it opens a connection.

3. In the app, sign in or create an account, open **Sync & Profile**, enter the relay address in
   **WebSocket Server Endpoint** and tap **Connect**. The badge turns **WS Live** once the relay has
   accepted the sign-in.

4. To check delivery without a second phone, send a message from a throwaway relay account:

   ```powershell
   cd relay-server
   node scripts/send-as.js alice <your username> "hello from alice"
   ```

### If it does not connect

| The app shows | Meaning and fix |
|---|---|
| `Reconnecting...` with a retry countdown | The relay is not reachable. Check it is running and that `adb reverse` is still active (`adb reverse --list`). The app keeps retrying on its own, up to every 30 s. |
| Error saying the username is registered to a different device | Each username belongs to the first phone that used it on this relay. Use another username, or reset the relay by deleting `relay-server/data/relay-state.json`. |
| Error about `wss://` | A release build was given a `ws://` address. Use `wss://`, or install the debug build. |

## Database changes

The Room schema for each database version is exported to `app/schemas/` by the build. When you change
an entity:

1. Bump `version` in `AppDatabase`.
2. Add a `Migration` and list it in `AppDatabase.ALL_MIGRATIONS`.
3. Build, then commit the new `app/schemas/.../<version>.json`.
4. Extend `MigrationTest` to upgrade from the previous version.

An upgrade without a migration fails when the app starts instead of deleting users' chats. Only a
downgrade (installing an older build over a newer one) clears the database.
