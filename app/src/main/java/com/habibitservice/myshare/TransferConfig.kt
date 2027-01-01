
package com.habibitservice.myshare

internal object TransferConfig {

    const val APP_NAME = "My Share"

    const val SERVICE_ID = "com.habibitservice.myshare"

    const val DIRECT_PORT = 8988

    const val SAVE_FOLDER = "My Share"

    const val BUFFER_SIZE = 256 * 1024

    const val RESUME_MESSAGE =
        "Reconnect and tap Send to continue where it stopped"

    const val MESSAGE_FILE_START = 1
    const val MESSAGE_SAVE_ACK = 2
    const val MESSAGE_RESUME_OFFSET = 3

    const val CONNECTION_RETRIES = 30

    // Direct protocol v7: device-info exchange (message 22)
    // plus C++ MSCPP2 session protocol (accept status,
    // session id, per-file tokens, explicit cancel frame;
    // LocalSend-style semantics, see NOTICE). v6 peers get
    // MSCPP1 exactly as preview26. v6: C++ native engine
    // (message 19/21) when the queue has real file paths.
    // v5: queue manifest with file list + per-file
    // removal, plus v4 overall progress, v2/v3 hello handshake,
    // parallel range streams, per-range resume offsets and
    // single-pass SHA-256. Peers without the hello get v1.
    const val PROTOCOL_VERSION = 7
    const val PARALLEL_STREAMS = 4
    const val PARALLEL_MIN_BYTES = 8L * 1024 * 1024
    const val STREAM_BUFFER = 512 * 1024
    const val SOCKET_BUFFER = 1024 * 1024

    // Auto-reconnect after a mid-transfer drop (both transports).
    const val RECONNECT_ATTEMPTS = 3

    // Dedup/delta (Direct only): block-aligned delta, single stream,
    // full SHA-256 verification, fallback to full transfer on doubt.
    const val DELTA_MIN_BYTES = 1024L * 1024

    // Dedup/delta need a full-file SHA-256 pass on BOTH phones
    // before any byte moves. On a 1.64 GB video that silent pass
    // (plus the receiver hashing its own copy) outlasted the
    // sender's reply timeout, so the transfer sat at
    // "Preparing…" and retried forever. Above this size the
    // check is skipped and bytes stream immediately; resume and
    // in-stream integrity hashes still apply.
    const val DEDUP_MAX_BYTES = 256L * 1024 * 1024

    // How long the sender waits for the receiver's ranges reply,
    // with a visible countdown, before failing with a clear
    // message instead of hanging silently.
    const val REPLY_TIMEOUT_SECONDS = 90
    const val DELTA_ABORT_RATIO = 0.8

    // Above this queue size, Nearby users get a Wi-Fi Direct tip.
    const val LARGE_FILE_HINT_BYTES = 200L * 1024 * 1024
}
