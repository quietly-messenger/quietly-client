# quietly-client

The [Quietly](https://github.com/quietly-messenger) client, in Kotlin Multiplatform: one core
for every platform, a command-line client, and a Compose Multiplatform app for desktop and Android.

> **Status:** early. It registers an account, adds a friend by username and exchanges end-to-end
> encrypted text messages with them. Nothing here has had an external security review
> (PROTOCOL.md §17.1). Do not rely on it for anything sensitive yet.

## What it does

- **Account:** creates an account and its first device (`POST /v1/accounts`) with the proof of work,
  identity keys, identity binding, a signed prekey, 100 one-time prekeys and a delivery token.
  There is no password on the server; the device's keys are the account.
- **Local profile:** all keys, contacts and history live in one file encrypted with a key derived
  from your passphrase (Argon2id, XChaCha20-Poly1305). Lose the device or the passphrase and the
  account is gone, by design (PROTOCOL.md §2.1).
- **Contacts:** add someone by username. Their devices' identity keys are pinned on first contact
  (trust on first use). Compare the safety number in person to rule out a man in the middle. If a
  contact's keys change later, or a device appears that you have not seen before, nothing is sent to
  that device until you approve it. Pins are never forgotten, even for removed devices.
- **Messages:** X3DH on first contact, then the Double Ratchet, size-padded to the §16.1 buckets and
  wrapped in sealed sender, so the server never learns who sent a message. Messages arrive live over
  the WebSocket and from the offline queue.
- **Maintenance:** tops up one-time prekeys, rotates the signed prekey every 3 days (keeping the old
  one for the grace period) and recovers conversations after either side restarts.

## Architecture

```
core/     Kotlin Multiplatform library (JVM and Android targets)
  crypto/   QuietlyCrypto: the client's view of quietly-crypto; JNA binding in src/jvmCommon
  api/      QuietlyApi: HTTP + WebSocket per PROTOCOL.md §12-§13, request signing (§5)
  store/    encrypted profile (ProfileState, EncryptedProfileStore, JvmProfileFile)
  client/   QuietlyClient: registration, contacts, send/receive, key maintenance, sync loop
cli/      `quietly` command-line client (JVM)
dev-http/ allows http://localhost in development builds of the desktop app
app/      Compose Multiplatform UI: desktop (JVM) and Android
ui/       every screen of the new app and the interface behind them; no keys, no network, no storage
tools/
  demo/        the new screens on made-up data, for Android and desktop
  phone-check/ one-time check of what a phone's Keystore can do
native/   scripts that build libquietly_crypto from quietly-crypto
```

**No protocol code is re-implemented here.** X3DH, the ratchet, sealed sender, padding, request
signing, the proof of work and safety numbers all come from
[quietly-crypto](https://github.com/quietly-messenger/quietly-crypto), built as a C shared library
and called through its C ABI (JNA on the JVM and Android). PROTOCOL.md requires this: there is one
implementation of the protocol, and clients link it.

The client builds against quietly-crypto `main` at commit `4021725` (the merge of PR #1, pinned in
`native/build-crypto.sh`). That change adds the expected-identity parameters to
`quietly_session_respond` and `quietly_initial_message_identity`, which the client uses to refuse a
forged sender on first contact (audit H1). Move the pin to a release tag once one exists.

## Build

Requirements: JDK 17+ (21 tested), Go 1.26.5+ and a C compiler (cgo), git. For Android also the
Android SDK (platform 36) and NDK.

```bash
./gradlew :core:jvmTest          # builds libquietly_crypto, runs the tests
./gradlew :cli:installDist       # cli/build/install/quietly/bin/quietly
./gradlew :app:run               # desktop app
./gradlew :app:packageDeb        # or packageRpm / packageDmg / packageMsi on the matching OS
./gradlew :app:assembleDebug     # Android APK (needs ANDROID_HOME or local.properties sdk.dir)
```

The screens of version 2 can be tried without a server:

```bash
./gradlew :demo:run              # desktop; passphrase "demo demo demo", PIN 111222, 999000 erases
./gradlew :demo:assembleDebug    # Android APK in tools/demo/build/outputs/apk/debug
./gradlew :demo:desktopTest --tests '*Renders*' -Prenders=/some/folder   # a picture of every screen
```

`native/build-crypto.sh` clones quietly-crypto at the pinned commit into `native/src` and builds it.
Set `QUIETLY_CRYPTO_DIR=/path/to/quietly-crypto` to build an existing checkout instead, or
`QUIETLY_CRYPTO_REF=<commit>` to build another commit.

## Use

### Command line

```bash
quietly register alice --server https://quietly.example
quietly chat
```

In `chat`: `/add bob`, then type to send. `/verify bob` shows the safety numbers to compare,
`/help` lists the rest. If a registration was interrupted, `quietly chat` finishes it when the
server did create the account; `quietly delete-profile` removes a profile you no longer want. Profiles live in `$XDG_DATA_HOME/quietly/<profile>.qstate` (Linux) or
`~/.quietly/` (elsewhere); `--profile name` keeps several.

### Desktop and Android

Start the app, enter the server address, a username and a passphrase. After that, the app asks only
for the passphrase. Add a contact by username from the contact list.

### Against a local development server

Servers must be `https://`. Only development builds accept plain `http://`, and only for addresses
that are not on the internet. A release build does not contain the code that allows it, and CI
checks that. No build has an option to ignore certificate errors.

| What you test | How |
|---|---|
| Desktop app, server on the same computer | `QUIETLY_ALLOW_INSECURE_LOCAL=1 ./gradlew :app:run`, then `http://localhost:8080`. For a package: `./gradlew :app:packageRpm -PquietlyDev`. |
| Phone on a USB cable (recommended) | `tools/phone-server.sh 8080`, then `http://localhost:8080` in the debug app. Nothing travels over the network. |
| Phone over Wi-Fi | debug app, `http://` and the computer's private address, for example `http://192.168.0.7:8080` |
| Emulator | debug app, `http://10.0.2.2:8080` |
| TLS itself | debug app, with your own certificate authority installed on the phone |
| Command line | `quietly register alice --server http://localhost:8080 --insecure-local` |

The debug app is called "Quietly test" and installs next to a release build.

The integration tests run against a real quietly-server when you point them at one:

```bash
QUIETLY_TEST_SERVER=http://127.0.0.1:8080 ./gradlew :core:jvmTest
```

Use a throwaway local server: the tests register accounts.

## Security notes

- **Sender authenticity (§10.4):** the sender named in a sealed envelope is untrusted until the inner
  message decrypts. A first message is accepted only if its identity keys equal the keys pinned for
  that sender or, for someone new, the keys the server has registered for that device; the crypto
  library checks this again. Nothing is shown or stored as coming from a contact before that.
- **Replays:** envelopes are deduplicated by id, and accepted first messages by hash, so a lost ack or
  a server that re-queues an old blob cannot fork a session.
- **Keys at rest:** the profile is encrypted; on desktop the file and its folder are owner-only and
  symlinks are refused; on Android it sits in app-private storage and is excluded from backups.
- **Transport:** TLS 1.3 only (the JDK HttpClient on desktop, OkHttp on Android; Ktor's CIO engine is
  not used because it stops at TLS 1.2), no redirects followed, every response size-capped and
  version-checked, and every value that ends up in a URL path is validated first.
- **Sessions:** each contact device keeps its current session and a few earlier ones, and incoming
  messages are tried against all of them, so two people who write to each other at the same moment
  still end up with a working conversation.
- **Abuse:** unsolicited first messages can cost at most a bounded number of directory lookups per
  hour; messages whose sender cannot be checked right now are kept locally and retried instead of
  blocking the queue. Unknown senders are capped in number and in stored messages.
- **One process per profile:** the profile is locked while open, so the CLI and the desktop app
  cannot run on the same profile at once and overwrite each other's keys.
- **Display:** message text is stripped of control, bidi-override and invisible characters, and the
  CLI indents continuation lines so a message cannot fake a line from another sender.

## Known limits

- **Sessions are not persisted.** quietly-crypto keeps ratchet sessions in memory and has no export,
  so a restart starts new sessions. The client recovers automatically (see `session_reset` in
  `QuietlyClient`), but a message that arrives for a lost session is dropped and the sender is asked
  to resend. Session export/import in quietly-crypto would fix this properly.
- **History lives in the profile file.** The whole profile is re-encrypted on every change, so history
  is capped (5000 messages, 4 million characters). A real message store (per-conversation files or
  SQLCipher) is the next step.
- **One device per account.** Linking a second device (`POST /v1/devices`) is not implemented, and
  messages are not synced to your own other devices.
- **No push.** Messages arrive while the app is open (WebSocket) or on the next start. UnifiedPush
  registration (§12.12) is not wired up.
- **Text only.** No attachments, groups, read receipts or typing indicators (none exist in v1).
- **iOS** needs a cinterop binding of the same C ABI; `commonMain` is ready for it.
- **Delivery token header:** quietly-server compares the raw `X-Quietly-Delivery-Token` header, so
  this client generates tokens made of base64url characters (192 bits). A peer whose token contains
  other bytes cannot be messaged until the server decodes the header.

## License

AGPL-3.0, see [LICENSE](./LICENSE).
