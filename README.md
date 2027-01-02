# quietly-client

The [Quietly](https://github.com/quietly-messenger) messenger for Android and desktop, in Kotlin Multiplatform and
Compose. It speaks protocol version 2, which keeps today's conversations secret even from somebody who owns a large
quantum computer one day.

> **Status:** early. Nothing here has had an external security review. Do not rely on it for anything sensitive yet.

## What it does

- **Account:** a username on a server of your choice. No phone number, no email. A recovery code on paper brings the
  username back on a new device; messages it does not bring back.
- **Messages:** text, photos, files, replies, reactions, edits, and deleting for both. Somebody new can only send text
  until you accept them.
- **Search:** over all messages, names, photos, files and links, on the device alone.
- **Lock:** a PIN of your own (digits or words), a fingerprint on Android if you want one, and a passphrase on a
  computer. A second PIN erases everything on the device. Ten wrong PINs do the same.
- **Second device:** the phone links up to four more, by QR code or by a code that is copied, with six digits to compare
  on both. They show what comes from then on. If the phone is lost, one of them can take its place with the recovery code.
- **Notifications:** always just "New message". A locked app holds no keys and learns only that something has arrived,
  over its own connection or over UnifiedPush, and never through Google.

Groups, calls and read receipts are not planned for the first version.

## Parts

```
core/        the protocol as the client sees it, without a screen
  crypto/      binding of quietly-crypto (JNA)
  api/         HTTP and WebSocket
  db/          encrypted database and full-text search (SQLCipher)
  lock/        PIN, passphrase, fingerprint, erasing
  media/       preview of a photo in a few bytes
  engine/      account, sessions, contacts, sending, receiving, files, waking
ui/          every screen, and the interface behind them; no keys, no network, no storage
app/         puts the two together for Android and desktop
dev-http/    allows http://localhost in development builds of the desktop app
tools/demo/        the screens on made-up data
tools/phone-check/ a one-time check of what a phone's Keystore can do
native/      scripts that build libquietly_crypto
```

**No cryptography of the protocol is implemented here.** Identities, sessions, sealing, attachments, safety numbers and
proofs of work come from [quietly-crypto](https://github.com/quietly-messenger/quietly-crypto), built as a C library at
the commit that is pinned in `native/build-crypto.sh`. The client does what the library leaves to it: it stores a
session in the same database transaction as the message, decides in which session to send, keeps what is not confirmed
apart, and sends again what may be lost (sections 5 and 9 of `PROTOCOL.md`, version 2).

## Build

JDK 17 or later (21 tested), Go 1.27.5 or later, a C compiler and git. For Android also the SDK (platform 36) and NDK.

```bash
./gradlew :app:run               # desktop, development build
./gradlew :app:packageDeb        # or packageRpm, packageDmg, packageMsi on the matching system
./gradlew :app:assembleDebug     # Android, app/build/outputs/apk/debug (needs ANDROID_HOME or local.properties)
```

The screens can be tried without a server:

```bash
./gradlew :demo:run              # passphrase "demo demo demo", PIN 111222, 999000 erases
./gradlew :demo:desktopTest --tests '*Renders*' -Prenders=/some/folder   # a picture of every screen
```

`QUIETLY_CRYPTO_DIR=/path/to/quietly-crypto` builds an existing checkout of the library, `QUIETLY_CRYPTO_REF=<commit>`
another commit.

## Try it with a server on your computer

Start one in a checkout of quietly-server with `make dev-server`. It needs PostgreSQL, keeps everything in a temporary
folder and listens on `http://localhost:8080`.

**Two people on one computer.** Each gets a profile of their own:

```bash
QUIETLY_PROFILE=olena ./gradlew :app:run
QUIETLY_PROFILE=denys ./gradlew :app:run      # in a second terminal
```

Create an account in both windows, and add one from the other by username. `QUIETLY_SERVER` changes the address that is
filled in. A profile lives in `~/.local/share/quietly/<profile>.v2` on Linux, `%APPDATA%\Quietly` on Windows and
`~/Library/Application Support/Quietly` on a Mac. Delete that folder to start anew.

**A phone or an emulator.** Use the debug app. It is called "Quietly test" and installs next to a release build.

| Where | How |
|---|---|
| Phone on a USB cable, or an emulator | `tools/phone-server.sh 8080`, then `http://localhost:8080` in the app. Nothing travels over the network. |
| Phone over Wi-Fi | `http://` and the computer's private address, for example `http://192.168.0.7:8080`. `make dev-server` is not reachable there: the server has to listen on that address and to have it in `SERVER_HOSTS`. |
| TLS itself | your own certificate authority, installed on the phone |

All who write to each other use the same address, because an account belongs to the name of its server: `localhost:8080`
and `192.168.0.7:8080` are two different servers.

Servers must be `https://`. Only development builds accept plain `http://`, and only for addresses that are not on the
internet; the app shows a red mark then. A release build does not contain the code that allows it, and CI checks that.
No build can ignore certificate errors. A desktop package for such tests is made with `-PquietlyDev` and started with
`QUIETLY_ALLOW_INSECURE_LOCAL=1`.

## Tests

```bash
./gradlew :core:jvmTest :ui:jvmTest :app:desktopTest :demo:desktopTest
./gradlew :core:connectedDebugAndroidTest :app:connectedDebugAndroidTest      # on a phone or an emulator
```

Two and more people who write to each other, lose connections, restart, restore accounts and get notifications are
tested against a real server, and left out without one:

```bash
QUIETLY_TEST_SERVER=http://localhost:8080 ./gradlew :core:jvmTest :app:desktopTest
tools/phone-server.sh 8080
QUIETLY_PHONE_SERVER=http://localhost:8080 ./gradlew :app:connectedDebugAndroidTest   # goes through the screens of the app
```

Use a throwaway server: the tests register accounts.

## Security notes

- **On the device** everything is in one database, encrypted with a random key. That key is wrapped by the PIN together
  with a key of the phone's security chip, which allows one try for each new key, or by the passphrase on a computer.
  The list is in `CLIENT_SECURITY.md` of the specification.
- **On a computer** the passphrase is the only thing that protects a stolen disk, because there is no such chip. The PIN
  opens the app while it runs.
- **Sender:** nothing is shown as coming from a contact before it decrypted with keys that belong to their pinned
  account key. Compare the safety number in person to rule out somebody in the middle. When an account key changes,
  nothing is sent to a verified contact until you agree.
- **Photos** are encoded anew before sending, without place, time and camera. Sent as a file, they stay as they are.
- **Names and texts** lose control, direction and invisible characters before they are shown.
- **Transport** is TLS 1.3 without redirects, and every answer is limited in size.
- **Screenshots** and the list of recent apps show nothing, unless you allow it in the settings.

## License

AGPL-3.0, see [LICENSE](./LICENSE). The suggested words for passphrases have their own notes in
`app/src/desktopMain/resources/words-licence.txt`.
