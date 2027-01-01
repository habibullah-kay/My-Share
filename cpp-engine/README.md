# My Share C++ transfer engine (local only, not pushed)

Written 2026-12-25 at Habibullah's instruction ("সি ++ লেখ").
Nothing here has been pushed to GitHub or released.

## What it is

Kotlin keeps the UI/design, QR scan, Wi-Fi Direct discovery/group and
the authenticated control connection exactly as they are. Once the
control socket exists, Kotlin detaches its fd and hands it to the C++
engine (`libmyshare_engine.so`) with the peer host and QR token.
The engine owns the data plane:

- manifest + chunk-level resume bitmap (1 MiB chunks, persisted in
  `saveDir/.myshare-part/*.bitmap`; a dropped/cancelled transfer
  resumes only the missing chunks)
- 4 parallel TCP data streams (configurable 1–8) to an ephemeral
  receiver port; every data connection must present the QR token
- per-chunk SHA-256 and a whole-file SHA-256 verdict before the
  receiver renames `.part` into the save folder
- pause / cancel from any thread, progress + log callbacks
- every failure returns a readable error and a log line; there are
  no silent/empty catches in the native code

Protocol details are in `src/protocol.h`. Every source file is
under 500 lines (largest: `src/receive.cpp`, 395).

## Layout

- `include/myshare/engine.h` — public C++ API
- `src/send.cpp`, `src/receive.cpp`, `src/wire.cpp`, `src/sha256.cpp`,
  `src/control.cpp`, `src/jni_bridge.cpp`
- `kotlin/NativeTransfer.kt` — JNI bridge object for the app
- `jniLibs/arm64-v8a/`, `jniLibs/armeabi-v7a/` — stripped `.so`
  (436,040 and 270,740 bytes)
- `tests/engine_test.cpp` — host localhost transfer test
- `CMakeLists.txt` — host build + Android NDK build

## Verified here (2026-12-25)

- Host build with g++ and `engine_test` ALL TESTS PASSED:
  3 files (5 MiB random + small + empty) over 4 streams, byte-identical,
  hash verified; cancel at ~40% then resume reused 3,145,728 bytes and
  moved fewer bytes than the full queue; pause held progress at 0 and
  resume completed. This test caught and fixed a real hang: a cancelled
  sender left the receiver waiting forever — the receiver now fails
  cleanly with resume state saved.
- Android `.so` compiled with NDK r28b for arm64-v8a and armeabi-v7a
  (API 24), stripped; all four JNI symbols exported.
- `NativeTransfer.kt` compiles standalone with kotlinc.

## Integrated: preview26 (2026-12-25, local only)

- Wired into `repo/` at Habibullah's explicit go-ahead: protocol v6
  hello (announced only when the .so loads), message 19 + fresh
  token / 21 ack, control fd dup-detached into the engine,
  `NativeDirect.kt` progress/manifest/log callbacks into
  TransferSession, pause/resume/cancel routed to the engine.
  Receiver staging: `native-inbox/` in app storage, finished
  files then move to the normal save location + history.
- Preview APK: `My-Share-v1.1.0-preview26.apk`, 3,593,469 bytes,
  versionCode 25, same debug signing as preview25 (cert SHA-256
  match verified), both .so inside, zipalign + apksigner v2/v3 OK.
  Host `engine_test` re-run after the manifest-callback addition:
  ALL TESTS PASSED. Nothing pushed/released.
- Phone test has NOT happened; localhost simulation is not phone
  proof. Both phones need preview26 for the native path; old
  peers (v5 hello) and queues without a readable file path
  (some SAF picks) fall back to the Kotlin protocol. Removing
  one queue file during a native transfer stops the transfer
  (fixed manifest); resume state is kept. After a native queue
  finishes the link closes, so sending more needs a reconnect.
- Nearby transport is untouched and stays Kotlin.

## Preview27: LocalSend-style session semantics (2026-12-25)

Adapted concepts from LocalSend
(https://github.com/localsend/localsend, Apache-2.0, commit
c9c3e3fc01fbf96a835838b067a30f51787344bc examined; own
implementation, no code copied, not wire-compatible; see
NOTICE.txt here and in the app assets):

- LAN discovery: receiver announces JSON device info
  (alias/version/model/type/fingerprint/port/protocol) to
  UDP multicast 224.0.0.167:53318 while waiting; a sender
  whose QR address went stale listens for the announce
  matching the QR fingerprint and reconnects (QR token
  still required). Announce never carries the QR secret.
- Device info + identity fingerprint (SHA-256 of a
  per-install secret; not a TLS certificate) exchanged on
  the control socket between protocol-v7 peers (msg 22).
- MSCPP2 session protocol: manifest file ids + optional
  SHA-256 for files up to 8 MiB, receiver accept/decline
  status, session id, one 16-byte token per accepted
  file, data connections present token + session id,
  chunk frames carry the file token, either side can
  cancel explicitly with the "MSCX" control frame, and
  the receiver's 'R' ready byte gates the hash exchange.
  Preview26 (v6) peers still get MSCPP1 unchanged; the
  receiver accepts both magics.
- Not taken: LocalSend HTTP(S) REST server, TLS/self-signed
  certificates, web download, PIN. Traffic is still not
  TLS-encrypted (Wi-Fi Direct group WPA2 where that path
  is used; plain on a shared LAN, authenticated by the QR
  token + fresh session/file tokens).

Also fixed: QR payload encoder emitted a stray "}" after
the mode field, so id/name/secret/host/group were outside
the JSON object and the scanner never saw them. New QR
codes parse fully on old and new builds; old QR codes
still fall back to discovery as before.

Verified here (2026-12-25): host engine_test 22/22
(MSCPP2 transfer/resume/pause, sender + receiver cancel
frames, explicit decline, MSCPP1 compat); Kotlin pure
tests for announce/QR encode-decode and fingerprint
matching; NDK r28b .so for arm64-v8a (462,552 bytes) and
armeabi-v7a (289,092 bytes), stripped, JNI symbols
present. UDP multicast could not be simulated in this VM
(socket bind not permitted), and no phone test has
happened: multicast on real Wi-Fi, QR scan between two
phones, and transfer remain phone-only proof.
