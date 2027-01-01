#include "myshare/engine.h"
#include "protocol.h"
#include "session.h"
#include "sha256.h"
#include "wire.h"

#include <algorithm>
#include <chrono>
#include <cstdio>
#include <mutex>
#include <thread>

namespace myshare {
namespace {

struct Task { uint32_t file; uint64_t chunk; };

bool readChunk(const std::string& path, uint64_t offset,
               uint8_t* buf, uint32_t len, std::string& error) {
    FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) { error = "cannot open file: " + path; return false; }
    bool ok = ::fseeko(f, off_t(offset), SEEK_SET) == 0 &&
              std::fread(buf, 1, len, f) == len;
    if (!ok) error = "cannot read file at offset " +
                     std::to_string(offset) + ": " + path;
    std::fclose(f);
    return ok;
}

} // namespace

Result sendFiles(int controlFd, const std::string& host,
                 const std::string& token,
                 const std::vector<FileSpec>& files,
                 const Options& options, Control& control,
                 const ProgressFn& progress, const LogFn& log) {
    Result result;
    auto fail = [&](const std::string& why) {
        result.error = why;
        result.cancelled = control.cancelled.load();
        if (log) log("cpp-send failed: " + why);
        wire::closeFd(controlFd);
        return result;
    };
    if (controlFd < 0) return fail("no control socket");
    if (files.empty()) return fail("no files to send");
    if (files.size() > proto::kMaxFiles) return fail("too many files");
    uint32_t chunkSize = std::clamp(options.chunkSize,
                                    proto::kMinChunk, proto::kMaxChunk);
    int streams = std::clamp(options.streams, 1, 8);
    wire::tune(controlFd);

    uint64_t overallTotal = 0;
    for (const auto& f : files) overallTotal += f.size;

    const bool v2 = options.protocolVersion >= 2;
    // Whole-file hashes run in the background while chunks move, so
    // hashing a large file does not delay the first byte. In
    // MSCPP2 small files are hashed up front so the manifest
    // can carry their SHA-256 (optional in LocalSend too).
    std::vector<std::array<uint8_t, 32>> hashes(files.size());
    std::vector<std::string> hashErrors(files.size());
    std::vector<bool> hashReady(files.size(), false);
    if (v2) {
        for (size_t i = 0; i < files.size(); i++) {
            if (files[i].size <= proto::kManifestHashMaxBytes)
                hashReady[i] = sha256File(files[i].path, hashes[i],
                                          hashErrors[i]);
        }
    }
    std::thread hashThread([&] {
        for (size_t i = 0; i < files.size(); i++)
            if (!hashReady[i])
                sha256File(files[i].path, hashes[i], hashErrors[i]);
    });
    std::vector<std::string> fileIds(files.size());
    for (size_t i = 0; i < files.size(); i++)
        fileIds[i] = session::fileIdFor(token, uint32_t(i), files[i].name);

    std::string error;
    bool ok = wire::writeAll(controlFd,
                             v2 ? proto::kMagicV2 : proto::kMagic, 6,
                             error) &&
              wire::writeU32(controlFd, chunkSize, error) &&
              wire::writeU32(controlFd, uint32_t(files.size()), error);
    for (size_t i = 0; i < files.size(); i++) {
        if (!ok) break;
        const auto& f = files[i];
        if (v2) ok = wire::writeStr(controlFd, fileIds[i], error);
        ok = ok &&
             wire::writeStr(controlFd, proto::safeName(f.name), error) &&
             wire::writeU64(controlFd, f.size, error) &&
             wire::writeU64(controlFd, uint64_t(f.modifiedMs), error);
        if (ok && v2) {
            uint8_t hasHash = hashReady[i] ? 1 : 0;
            ok = wire::writeAll(controlFd, &hasHash, 1, error) &&
                 (!hasHash ||
                  wire::writeAll(controlFd, hashes[i].data(), 32, error));
        }
    }
    if (!ok) { hashThread.join(); return fail("manifest: " + error); }
    if (log) log("cpp-send manifest files=" + std::to_string(files.size()) +
                 " bytes=" + std::to_string(overallTotal));

    // MSCPP2 accept reply: status, session id, per-file
    // accepted flag + file token, then resume bitmaps.
    // MSCPP1 goes straight to the bitmaps, as preview26 did.
    std::string sessionId;
    std::vector<std::array<uint8_t, 16>> fileTokens(files.size());
    if (v2) {
        uint8_t status = 2;
        if (!wire::readAll(controlFd, &status, 1, error)) {
            hashThread.join();
            return fail("accept reply: " + error);
        }
        if (status == 1) {
            hashThread.join();
            return fail("receiver declined the transfer "
                        "(not enough space?)");
        }
        if (status != 0) {
            hashThread.join();
            return fail("receiver could not accept the transfer");
        }
        if (!wire::readStr(controlFd, sessionId, 128, error)) {
            hashThread.join();
            return fail("session id: " + error);
        }
        if (log) log("cpp-send session accepted id=" + sessionId);
    }
    std::vector<std::vector<uint8_t>> bitmaps(files.size());
    std::vector<uint64_t> fileDone(files.size(), 0);
    uint64_t resumed = 0;
    for (size_t i = 0; i < files.size(); i++) {
        if (v2) {
            uint8_t accepted = 0;
            if (!wire::readAll(controlFd, &accepted, 1, error) ||
                !wire::readAll(controlFd, fileTokens[i].data(), 16,
                               error)) {
                hashThread.join();
                return fail("file accept reply: " + error);
            }
            if (!accepted) {
                hashThread.join();
                return fail("receiver declined file " + files[i].name);
            }
        }
        uint32_t len = 0;
        if (!wire::readU32(controlFd, len, error))
            { hashThread.join(); return fail("resume reply: " + error); }
        uint64_t expect = (proto::chunkCount(files[i].size, chunkSize) + 7) / 8;
        if (len != expect)
            { hashThread.join(); return fail("resume bitmap size mismatch"); }
        bitmaps[i].assign(len, 0);
        if (len > 0 && !wire::readAll(controlFd, bitmaps[i].data(), len, error))
            { hashThread.join(); return fail("resume bitmap: " + error); }
        fileDone[i] = proto::bitmapBytes(bitmaps[i], files[i].size, chunkSize);
        resumed += fileDone[i];
    }
    uint16_t dataPort = 0;
    if (!wire::readU16(controlFd, dataPort, error))
        { hashThread.join(); return fail("data port: " + error); }
    result.resumedBytes = resumed;
    if (log) log("cpp-send resume bytes=" + std::to_string(resumed) +
                 " dataPort=" + std::to_string(dataPort));

    std::vector<Task> tasks;
    for (uint32_t i = 0; i < files.size(); i++) {
        uint64_t count = proto::chunkCount(files[i].size, chunkSize);
        for (uint64_t c = 0; c < count; c++)
            if (!proto::bitGet(bitmaps[i], c)) tasks.push_back({i, c});
    }
    std::atomic<size_t> nextTask{0};
    std::atomic<uint64_t> wireBytes{0};
    std::atomic<bool> failed{false};
    std::mutex stateMutex;
    std::string firstError;
    auto report = [&](int fileIndex) {
        if (!progress) return;
        Progress p;
        p.fileIndex = fileIndex;
        p.fileTotal = files[size_t(fileIndex)].size;
        p.overallTotal = overallTotal;
        p.resumedBytes = resumed;
        std::lock_guard<std::mutex> lock(stateMutex);
        p.fileDone = fileDone[size_t(fileIndex)];
        for (uint64_t d : fileDone) p.overallDone += d;
        progress(p);
    };
    if (!files.empty()) report(0);

    std::atomic<bool> peerCancelled{false};
    std::string peerCancelError;
    session::ControlMonitor monitor;
    if (v2) {
        monitor.start(controlFd, [&](bool closed) {
            std::lock_guard<std::mutex> lock(stateMutex);
            peerCancelError = closed
                ? "receiver closed the session; resume state saved"
                : "cancelled by receiver; resume state saved";
            peerCancelled.store(true);
            failed.store(true);
            control.setPaused(false); // wake paused workers
            if (log) log("cpp-send peer cancel closed=" +
                         std::to_string(closed ? 1 : 0));
        });
    }

    auto worker = [&] {
        std::string werr;
        int fd = wire::connectTo(host, dataPort,
                                 options.connectTimeoutMs, werr);
        if (fd < 0) {
            std::lock_guard<std::mutex> lock(stateMutex);
            if (firstError.empty()) firstError = "data connect: " + werr;
            failed.store(true);
            return;
        }
        if (!wire::writeStr(fd, token, werr) ||
            (v2 && !wire::writeStr(fd, sessionId, werr))) {
            std::lock_guard<std::mutex> lock(stateMutex);
            if (firstError.empty()) firstError = "data auth: " + werr;
            failed.store(true);
            wire::closeFd(fd);
            return;
        }
        std::vector<uint8_t> buf(chunkSize);
        while (!failed.load()) {
            if (!control.waitIfPaused()) break;
            size_t t = nextTask.fetch_add(1);
            if (t >= tasks.size()) break;
            const Task task = tasks[t];
            const FileSpec& f = files[task.file];
            uint64_t offset = task.chunk * chunkSize;
            uint32_t len = proto::chunkLen(f.size, chunkSize, task.chunk);
            if (!readChunk(f.path, offset, buf.data(), len, werr)) {
                std::lock_guard<std::mutex> lock(stateMutex);
                if (firstError.empty()) firstError = werr;
                failed.store(true);
                break;
            }
            auto digest = sha256Of(buf.data(), len);
            bool sent = wire::writeU32(fd, task.file, werr) &&
                        (!v2 || wire::writeAll(
                                    fd, fileTokens[task.file].data(),
                                    16, werr)) &&
                        wire::writeU64(fd, offset, werr) &&
                        wire::writeU32(fd, len, werr) &&
                        wire::writeAll(fd, digest.data(), 32, werr) &&
                        wire::writeAll(fd, buf.data(), len, werr);
            if (!sent) {
                std::lock_guard<std::mutex> lock(stateMutex);
                if (firstError.empty())
                    firstError = "chunk send: " + werr;
                failed.store(true);
                break;
            }
            wireBytes.fetch_add(len);
            {
                std::lock_guard<std::mutex> lock(stateMutex);
                fileDone[task.file] += len;
            }
            report(int(task.file));
        }
        std::string ignored;
        if (!wire::writeU32(fd, proto::kEndFrame, ignored) && log)
            log("cpp-send end frame not delivered: " + ignored);
        wire::closeFd(fd);
    };

    int workerCount = tasks.empty() ? 0
        : std::min<int>(streams, int(tasks.size()));
    std::vector<std::thread> workers;
    for (int i = 0; i < workerCount; i++) workers.emplace_back(worker);
    for (auto& t : workers) t.join();
    result.bytesOnWire = wireBytes.load();
    hashThread.join();

    if (control.cancelled.load()) {
        if (v2) {
            std::string cancelError;
            if (session::sendCancel(controlFd, cancelError)) {
                if (log) log("cpp-send cancel frame sent session=" +
                             sessionId);
            } else if (log) {
                log("cpp-send cancel frame not delivered: " +
                    cancelError);
            }
        }
        monitor.stop();
        return fail("cancelled by user");
    }
    if (failed.load()) {
        // The peer's cancel frame can land just after its
        // data sockets break our writes; give it a moment
        // so the reported reason is the real one.
        if (v2 && !peerCancelled.load()) {
            auto deadline = std::chrono::steady_clock::now() +
                            std::chrono::seconds(2);
            while (!peerCancelled.load() &&
                   std::chrono::steady_clock::now() < deadline)
                std::this_thread::sleep_for(
                    std::chrono::milliseconds(20));
        }
        monitor.stop();
        // A peer cancel also breaks data writes; the explicit
        // cancel reason wins over the broken-pipe noise.
        return fail(peerCancelled.load() ? peerCancelError
                                         : firstError);
    }
    if (v2) {
        // Receiver sends 'R' once its data phase is complete;
        // only then may hash bytes use the control socket.
        auto deadline = std::chrono::steady_clock::now() +
                        std::chrono::seconds(30);
        while (!monitor.ready() && !peerCancelled.load() &&
               std::chrono::steady_clock::now() < deadline)
            std::this_thread::sleep_for(std::chrono::milliseconds(20));
        bool ready = monitor.ready();
        monitor.stop();
        if (!ready)
            return fail(peerCancelled.load()
                            ? peerCancelError
                            : "receiver did not confirm the data "
                              "phase; resume state saved");
    }
    for (size_t i = 0; i < files.size(); i++)
        if (!hashErrors[i].empty()) return fail(hashErrors[i]);

    // Whole-file hashes, then per-file verdict from the receiver.
    for (size_t i = 0; i < files.size(); i++) {
        if (!wire::writeAll(controlFd, hashes[i].data(), 32, error))
            return fail("hash send: " + error);
    }
    for (size_t i = 0; i < files.size(); i++) {
        uint8_t status = 2;
        if (!wire::readAll(controlFd, &status, 1, error))
            return fail("save verdict: " + error);
        if (status != 0)
            return fail(status == 1
                ? "hash mismatch on receiver for " + files[i].name
                : "receiver could not save " + files[i].name);
        if (log) log("cpp-send saved " + files[i].name +
                     " sha256=" + hexOf(hashes[i]));
    }
    wire::closeFd(controlFd);
    result.ok = true;
    return result;
}

} // namespace myshare
