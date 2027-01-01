# My Share

Send files directly between two nearby Android phones — no internet, no
cable, no account.

## What it does

- **Nearby mode** — simple and stable, uses Google Nearby Connections
  (Bluetooth + Wi-Fi, still fully offline between the phones).
- **Wi-Fi Direct mode** — maximum speed, direct socket link, resumable
  interrupted transfers.
- **QR pairing** — scan the other phone's QR code, then confirm the same
  short code on both screens (HMAC proof, so a third phone cannot join).
- **Categories and folders** — photos, videos, audio, documents, APKs,
  or browse manually; thumbnails included.
- **Share sheet** — send straight from Gallery, a file manager, or any
  app's Share button.
- Files are checked with **SHA-256** after transfer; a mismatch resends.

Received files land in `Download/My Share`.

## Requirements

- Android 7.0 (API 24) or newer, `compileSdk`/`targetSdk` 36
- Both phones need My Share installed
- Nearby-device, Bluetooth/Wi-Fi, and file permissions must be granted

## Build

CI builds every push to `main` (see `.github/workflows/build.yml`) and
attaches a debug APK plus a release `.aab`. Pushing a tag `v*` creates a
GitHub Release with a signed APK (`release.yml`).

Locally:

```sh
./gradlew assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
./gradlew bundleRelease      # app/build/outputs/bundle/release/app-release.aab
```

Signing keys are never committed. CI reads `myshare.jks` (base64) and
`KEYSTORE_PASSWORD` from repository secrets and only uses them when both
are present; without them the release build stays unsigned.

Outside CI the version code is derived from the clock, so a locally built
APK can be installed over an older one (`GITHUB_RUN_NUMBER` is used when
present).

## Privacy

- No analytics, no accounts, no tracking. Nothing is uploaded.
- Transfer history and settings stay on the device.
- Outbound network calls are HTTPS only:
  - the update check (`api.github.com` releases)
  - the optional promo banner (`ad.json` + image from this repository)

## Layout

```
app/src/main/java/com/habibitservice/myshare/
  MainActivity.kt      app shell, state, wiring
  DirectTransfer.kt    Wi-Fi Direct socket protocol (group owner / client)
  NearbyTransfer.kt    Nearby Connections transport
  TransferSession.kt   session state and progress
  TransferService.kt   foreground service + notification
  FileStorage.kt       saving received files, safe filenames
  FileSelection.kt     picking files by category or folder
  QrFlow.kt            QR pairing, HMAC proof
  RadarView.kt         radar animation
  security/            SHA-256 integrity checks
```