#pragma once
// My Share native (C++) transfer engine.
//
// Kotlin keeps everything Android-specific: UI, QR scan, Wi-Fi Direct
// group/discovery and the authenticated control connection. Once the
// control socket exists, Kotlin detaches its fd and hands it to this
// engine together with the peer host and the QR session token.
// The engine then owns the data plane:
//   * manifest + per-file resume bitmap (chunk level, survives drops)
//   * parallel TCP data streams to an ephemeral receiver port
//   * per-chunk SHA-256 plus a whole-file SHA-256 check before ACK
//   * pause / cancel, progress and log callbacks (no silent failures)
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <functional>
#include <mutex>
#include <string>
#include <vector>

namespace myshare {

struct FileSpec {
    std::string path;       // sender: local path. receiver: unused.
    std::string name;       // display/file name sent in the manifest.
    uint64_t size = 0;
    int64_t modifiedMs = 0; // part of the resume identity.
};

struct Progress {
    int fileIndex = -1;
    uint64_t fileDone = 0;
    uint64_t fileTotal = 0;
    uint64_t overallDone = 0;
    uint64_t overallTotal = 0;
    uint64_t resumedBytes = 0; // bytes already present before this run
};

using ProgressFn = std::function<void(const Progress&)>;
using LogFn = std::function<void(const std::string&)>;
// Receiver only: called with the manifest before any data moves.
// Return false to decline (e.g. not enough free space).
using ManifestFn = std::function<bool(const std::vector<FileSpec>&)>;

// Shared control block: Kotlin (via JNI) flips these from the UI thread
// while send/receive run on a worker thread.
struct Control {
    std::atomic<bool> paused{false};
    std::atomic<bool> cancelled{false};
    std::mutex mutex;
    std::condition_variable cv;

    void setPaused(bool value);
    void cancel();
    // Blocks while paused. Returns false when cancelled.
    bool waitIfPaused();
};

struct Options {
    int streams = 4;                 // parallel data connections
    uint32_t chunkSize = 1u << 20;   // 1 MiB resume/verify unit
    int connectTimeoutMs = 5000;
    // Sender only: 2 = MSCPP2 session protocol (peer v7),
    // 1 = MSCPP1 exactly as preview26 (peer v6). The
    // receiver accepts both magics either way.
    int protocolVersion = 2;
};

struct Result {
    bool ok = false;
    bool cancelled = false;
    std::string error;               // empty when ok
    uint64_t bytesOnWire = 0;        // payload bytes moved this run
    uint64_t resumedBytes = 0;
    std::vector<std::string> savedPaths; // receiver: final paths
};

// controlFd: connected, already-authenticated TCP socket (detached).
// host: peer address for the extra data connections (sender only).
// token: QR session token; data connections must present it.
// The engine takes ownership of controlFd and closes it.
Result sendFiles(int controlFd, const std::string& host,
                 const std::string& token,
                 const std::vector<FileSpec>& files,
                 const Options& options, Control& control,
                 const ProgressFn& progress, const LogFn& log);

// saveDir must exist. Partial files live in saveDir/.myshare-part and
// are renamed into saveDir only after the whole-file hash matches.
Result receiveFiles(int controlFd, const std::string& token,
                    const std::string& saveDir,
                    const Options& options, Control& control,
                    const ProgressFn& progress, const LogFn& log,
                    const ManifestFn& manifest = nullptr);

} // namespace myshare
