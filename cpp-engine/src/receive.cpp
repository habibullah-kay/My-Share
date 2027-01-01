#include "myshare/engine.h"
#include "protocol.h"
#include "resume_state.h"
#include "session.h"
#include "sha256.h"
#include "wire.h"

#include <algorithm>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <mutex>
#include <sys/socket.h>
#include <sys/stat.h>
#include <thread>
#include <unistd.h>

namespace myshare {
namespace {

struct Incoming {
    FileSpec spec;
    std::string fileId;                 // MSCPP2 manifest id
    bool hasManifestHash = false;       // MSCPP2 small files
    std::array<uint8_t, 32> manifestHash{};
    std::array<uint8_t, 16> fileToken{};
    std::string partPath;
    std::string bitmapPath;
    std::vector<uint8_t> bitmap;
    uint64_t done = 0;
    int fd = -1;
};

} // namespace

Result receiveFiles(int controlFd, const std::string& token,
                    const std::string& saveDir,
                    const Options& options, Control& control,
                    const ProgressFn& progress, const LogFn& log,
                    const ManifestFn& manifest) {
    Result result;
    std::vector<Incoming> files;
    auto cleanup = [&] {
        for (auto& in : files) if (in.fd >= 0) ::close(in.fd);
    };
    auto fail = [&](const std::string& why) {
        result.error = why;
        result.cancelled = control.cancelled.load();
        if (log) log("cpp-recv failed: " + why);
        cleanup();
        wire::closeFd(controlFd);
        return result;
    };
    if (controlFd < 0) return fail("no control socket");
    wire::tune(controlFd);
    std::string error;
    std::string partDir = saveDir + "/.myshare-part";
    if (!resume::ensureDir(partDir, error)) return fail(error);

    char magic[6];
    uint32_t chunkSize = 0, count = 0;
    if (!wire::readAll(controlFd, magic, 6, error))
        return fail("bad manifest magic: " + error);
    const bool v2 = std::memcmp(magic, proto::kMagicV2, 6) == 0;
    if (!v2 && std::memcmp(magic, proto::kMagic, 6) != 0)
        return fail("bad manifest magic: unknown protocol");
    if (!wire::readU32(controlFd, chunkSize, error) ||
        !wire::readU32(controlFd, count, error))
        return fail("manifest header: " + error);
    if (chunkSize < proto::kMinChunk || chunkSize > proto::kMaxChunk)
        return fail("chunk size out of range");
    if (count == 0 || count > proto::kMaxFiles)
        return fail("file count out of range");

    uint64_t overallTotal = 0, resumed = 0, remainingChunks = 0;
    files.resize(count);
    for (uint32_t i = 0; i < count; i++) {
        Incoming& in = files[i];
        uint64_t modified = 0;
        if (v2 && !wire::readStr(controlFd, in.fileId, 128, error))
            return fail("manifest file id: " + error);
        if (!wire::readStr(controlFd, in.spec.name, 1024, error) ||
            !wire::readU64(controlFd, in.spec.size, error) ||
            !wire::readU64(controlFd, modified, error))
            return fail("manifest file: " + error);
        if (v2) {
            uint8_t hasHash = 0;
            if (!wire::readAll(controlFd, &hasHash, 1, error))
                return fail("manifest hash flag: " + error);
            in.hasManifestHash = hasHash != 0;
            if (in.hasManifestHash &&
                !wire::readAll(controlFd, in.manifestHash.data(), 32,
                               error))
                return fail("manifest hash: " + error);
        }
        in.spec.name = proto::safeName(in.spec.name);
        in.spec.modifiedMs = int64_t(modified);
        in.partPath = partDir + "/" + resume::partName(in.spec);
        in.bitmapPath = in.partPath + ".bitmap";
        in.bitmap.assign(
            size_t((proto::chunkCount(in.spec.size, chunkSize) + 7) / 8),
            0);
        resume::loadBitmap(in.bitmapPath, in.partPath, in.spec,
                           chunkSize, in.bitmap, log);
        in.fd = ::open(in.partPath.c_str(), O_CREAT | O_RDWR, 0664);
        if (in.fd < 0)
            return fail("cannot open partial file for " + in.spec.name +
                        ": " + std::strerror(errno));
        if (::ftruncate(in.fd, off_t(in.spec.size)) != 0)
            return fail("cannot size partial file for " + in.spec.name +
                        ": " + std::strerror(errno));
        in.done = proto::bitmapBytes(in.bitmap, in.spec.size, chunkSize);
        resumed += in.done;
        overallTotal += in.spec.size;
        uint64_t chunks = proto::chunkCount(in.spec.size, chunkSize);
        for (uint64_t c = 0; c < chunks; c++)
            if (!proto::bitGet(in.bitmap, c)) remainingChunks++;
    }
    result.resumedBytes = resumed;
    if (log) log("cpp-recv manifest files=" + std::to_string(count) +
                 " bytes=" + std::to_string(overallTotal) +
                 " resume=" + std::to_string(resumed));
    if (manifest) {
        std::vector<FileSpec> specs;
        specs.reserve(files.size());
        for (const auto& in : files) specs.push_back(in.spec);
        if (!manifest(specs)) {
            if (v2) {
                uint8_t declined = 1;
                std::string replyError;
                if (!wire::writeAll(controlFd, &declined, 1,
                                    replyError) && log)
                    log("cpp-recv decline reply not delivered: " +
                        replyError);
            }
            return fail("receiver declined the transfer "
                        "(not enough space?)");
        }
    }

    uint16_t dataPort = 0;
    int listenFd = wire::listenEphemeral(dataPort, error);
    if (listenFd < 0) {
        if (v2) {
            uint8_t status = 2;
            std::string replyError;
            if (!wire::writeAll(controlFd, &status, 1, replyError) &&
                log)
                log("cpp-recv error reply not delivered: " + replyError);
        }
        return fail(error);
    }
    // MSCPP2 accept reply: status + session id, then per
    // file accepted flag + file token + resume bitmap.
    const std::string sessionId = v2 ? session::randomHex(8) : "";
    if (v2) {
        uint8_t status = 0;
        if (!wire::writeAll(controlFd, &status, 1, error) ||
            !wire::writeStr(controlFd, sessionId, error)) {
            wire::closeFd(listenFd);
            return fail("accept reply: " + error);
        }
        if (log) log("cpp-recv session accepted id=" + sessionId);
    }
    for (auto& in : files) {
        if (v2) {
            in.fileToken =
                session::fileToken(token, sessionId, in.fileId);
            uint8_t accepted = 1;
            if (!wire::writeAll(controlFd, &accepted, 1, error) ||
                !wire::writeAll(controlFd, in.fileToken.data(), 16,
                                error)) {
                wire::closeFd(listenFd);
                return fail("file accept reply: " + error);
            }
        }
        if (!wire::writeU32(controlFd, uint32_t(in.bitmap.size()), error) ||
            (!in.bitmap.empty() &&
             !wire::writeAll(controlFd, in.bitmap.data(),
                             in.bitmap.size(), error))) {
            wire::closeFd(listenFd);
            return fail("resume reply: " + error);
        }
    }
    if (!wire::writeU16(controlFd, dataPort, error)) {
        wire::closeFd(listenFd);
        return fail("data port reply: " + error);
    }

    std::atomic<uint64_t> remaining{remainingChunks};
    std::atomic<uint64_t> wireBytes{0};
    std::atomic<bool> failed{false};
    std::atomic<bool> accepting{true};
    std::atomic<int> activeStreams{0};
    std::atomic<bool> everConnected{false};
    std::mutex stateMutex;
    std::string firstError;
    std::vector<int> dataFds;
    std::vector<std::thread> streamThreads;

    auto setFailed = [&](const std::string& why) {
        std::lock_guard<std::mutex> lock(stateMutex);
        if (firstError.empty()) firstError = why;
        failed.store(true);
    };
    auto report = [&](int fileIndex) {
        if (!progress) return;
        Progress p;
        p.fileIndex = fileIndex;
        p.fileTotal = files[size_t(fileIndex)].spec.size;
        p.overallTotal = overallTotal;
        p.resumedBytes = resumed;
        std::lock_guard<std::mutex> lock(stateMutex);
        p.fileDone = files[size_t(fileIndex)].done;
        for (const auto& in : files) p.overallDone += in.done;
        progress(p);
    };
    if (!files.empty()) report(0);

    auto streamWorker = [&](int fd) {
        std::string werr, presented, presentedSession;
        bool authOk = wire::readStr(fd, presented, 256, werr) &&
                      session::constantTimeEqual(presented, token);
        if (authOk && v2)
            authOk = wire::readStr(fd, presentedSession, 128, werr) &&
                     session::constantTimeEqual(presentedSession,
                                                sessionId);
        if (!authOk) {
            if (log) log("cpp-recv data connection rejected: "
                         "bad session token");
            setFailed("data connection rejected: bad session token");
            wire::closeFd(fd);
            return;
        }
        std::vector<uint8_t> buf(chunkSize);
        while (!failed.load() && !control.cancelled.load()) {
            uint32_t fileIndex = 0;
            if (!wire::readU32(fd, fileIndex, werr)) {
                if (remaining.load() > 0)
                    setFailed("data stream ended early: " + werr);
                break;
            }
            if (fileIndex == proto::kEndFrame) break;
            if (v2) {
                std::array<uint8_t, 16> presentedToken{};
                if (!wire::readAll(fd, presentedToken.data(), 16,
                                   werr) ||
                    fileIndex >= files.size() ||
                    !session::constantTimeEqual(
                        presentedToken.data(),
                        files[fileIndex].fileToken.data(), 16)) {
                    if (log) log("cpp-recv chunk rejected: "
                                 "bad file token");
                    setFailed("chunk rejected: bad file token");
                    break;
                }
            }
            uint64_t offset = 0;
            uint32_t len = 0;
            std::array<uint8_t, 32> digest{};
            if (fileIndex >= files.size() ||
                !wire::readU64(fd, offset, werr) ||
                !wire::readU32(fd, len, werr) ||
                !wire::readAll(fd, digest.data(), 32, werr)) {
                setFailed("bad chunk header: " + werr);
                break;
            }
            Incoming& in = files[fileIndex];
            uint64_t chunkIndex = chunkSize ? offset / chunkSize : 0;
            bool shapeOk = offset % chunkSize == 0 &&
                len == proto::chunkLen(in.spec.size, chunkSize, chunkIndex) &&
                offset + len <= in.spec.size;
            if (!shapeOk) { setFailed("chunk shape invalid"); break; }
            if (!control.waitIfPaused()) break;
            if (!wire::readAll(fd, buf.data(), len, werr)) {
                setFailed("chunk payload: " + werr);
                break;
            }
            if (sha256Of(buf.data(), len) != digest) {
                setFailed("chunk hash mismatch in " + in.spec.name);
                break;
            }
            ssize_t written = ::pwrite(in.fd, buf.data(), len, off_t(offset));
            if (written != ssize_t(len) || ::fdatasync(in.fd) != 0) {
                setFailed("cannot write partial file " + in.spec.name +
                          ": " + std::strerror(errno));
                break;
            }
            bool duplicate = false;
            {
                std::lock_guard<std::mutex> lock(stateMutex);
                duplicate = proto::bitGet(in.bitmap, chunkIndex);
                if (!duplicate) {
                    proto::bitSet(in.bitmap, chunkIndex);
                    in.done += len;
                    std::string perr;
                    if (!resume::persistBitmap(in.bitmapPath, in.spec,
                                              chunkSize, in.bitmap,
                                              perr))
                        firstError = perr, failed.store(true);
                }
            }
            if (failed.load()) break;
            if (!duplicate) {
                wireBytes.fetch_add(len);
                remaining.fetch_sub(1);
                report(int(fileIndex));
            }
        }
        wire::closeFd(fd);
    };

    std::atomic<bool> peerCancelled{false};
    std::string peerCancelError;
    session::ControlMonitor monitor;
    if (v2) {
        monitor.start(controlFd, [&](bool closed) {
            {
                std::lock_guard<std::mutex> lock(stateMutex);
                peerCancelError = closed
                    ? "sender closed the session; resume state saved"
                    : "cancelled by sender; resume state saved";
            }
            peerCancelled.store(true);
            setFailed(peerCancelError);
            control.setPaused(false); // wake paused workers
            if (log) log("cpp-recv peer cancel closed=" +
                         std::to_string(closed ? 1 : 0));
        });
    }

    std::thread acceptThread([&] {
        while (accepting.load() && remaining.load() > 0 &&
               !failed.load() && !control.cancelled.load()) {
            fd_set rf;
            FD_ZERO(&rf); FD_SET(listenFd, &rf);
            timeval tv{0, 200000};
            int rc = ::select(listenFd + 1, &rf, nullptr, nullptr, &tv);
            if (rc <= 0) continue;
            int fd = ::accept(listenFd, nullptr, nullptr);
            if (fd < 0) {
                if (errno != EINTR)
                    setFailed(std::string("accept failed: ") +
                              std::strerror(errno));
                continue;
            }
            wire::tune(fd);
            {
                std::lock_guard<std::mutex> lock(stateMutex);
                dataFds.push_back(fd);
            }
            activeStreams.fetch_add(1);
            everConnected.store(true);
            streamThreads.emplace_back([&, fd] {
                streamWorker(fd);
                activeStreams.fetch_sub(1);
            });
        }
    });

    while (remaining.load() > 0 && !failed.load() &&
           !control.cancelled.load()) {
        // Sender cancelled or died: every data stream ended while
        // chunks are still missing. Fail instead of waiting forever;
        // the bitmap on disk makes the next run resume.
        if (everConnected.load() && activeStreams.load() == 0) {
            setFailed("sender stopped with " +
                      std::to_string(remaining.load()) +
                      " chunk(s) missing; resume state saved");
            break;
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(50));
    }
    accepting.store(false);
    if (failed.load() || control.cancelled.load()) {
        std::lock_guard<std::mutex> lock(stateMutex);
        for (int fd : dataFds) ::shutdown(fd, SHUT_RDWR);
    }
    acceptThread.join();
    wire::closeFd(listenFd);
    for (auto& t : streamThreads) if (t.joinable()) t.join();
    result.bytesOnWire = wireBytes.load();
    if (v2 && failed.load() && !control.cancelled.load() &&
        !peerCancelled.load()) {
        auto deadline = std::chrono::steady_clock::now() +
                        std::chrono::seconds(2);
        while (!peerCancelled.load() &&
               std::chrono::steady_clock::now() < deadline)
            std::this_thread::sleep_for(std::chrono::milliseconds(20));
    }
    monitor.stop();

    if (control.cancelled.load()) {
        if (v2) {
            std::string cancelError;
            if (session::sendCancel(controlFd, cancelError)) {
                if (log) log("cpp-recv cancel frame sent session=" +
                             sessionId);
            } else if (log) {
                log("cpp-recv cancel frame not delivered: " +
                    cancelError);
            }
        }
        return fail("cancelled by user");
    }
    if (failed.load())
        return fail(peerCancelled.load() ? peerCancelError
                                         : firstError);
    if (v2) {
        // Data phase complete: tell the sender hash bytes may
        // now use the control socket (see session.h).
        char ready = 'R';
        if (!wire::writeAll(controlFd, &ready, 1, error))
            return fail("ready reply: " + error);
    }

    // Whole-file verdicts.
    for (auto& in : files) {
        std::array<uint8_t, 32> expected{}, actual{};
        uint8_t status = 0;
        if (!wire::readAll(controlFd, expected.data(), 32, error))
            return fail("hash receive: " + error);
        if (::fsync(in.fd) != 0)
            status = 2;
        ::close(in.fd);
        in.fd = -1;
        std::string hashError;
        if (status == 0 &&
            !sha256File(in.partPath, actual, hashError)) {
            if (log) log("cpp-recv hash failed: " + hashError);
            status = 2;
        }
        if (status == 0 && in.hasManifestHash &&
            expected != in.manifestHash) {
            status = 1;
            if (log) log("cpp-recv final hash differs from "
                         "manifest hash for " + in.spec.name);
        }
        if (status == 0 && actual != expected) {
            status = 1;
            // Force a full re-fetch next time; bytes cannot be trusted.
            std::remove(in.bitmapPath.c_str());
            if (log) log("cpp-recv hash mismatch " + in.spec.name +
                         " expected=" + hexOf(expected) +
                         " actual=" + hexOf(actual));
        }
        if (status == 0) {
            std::string finalPath = resume::uniqueFinalPath(saveDir, in.spec.name);
            if (std::rename(in.partPath.c_str(), finalPath.c_str()) != 0) {
                status = 2;
                if (log) log("cpp-recv rename failed for " + in.spec.name +
                             ": " + std::strerror(errno));
            } else {
                std::remove(in.bitmapPath.c_str());
                result.savedPaths.push_back(finalPath);
                if (log) log("cpp-recv saved " + finalPath +
                             " sha256=" + hexOf(actual));
            }
        }
        if (!wire::writeAll(controlFd, &status, 1, error))
            return fail("verdict send: " + error);
        if (status != 0)
            return fail(status == 1 ? "hash mismatch for " + in.spec.name
                                    : "could not save " + in.spec.name);
    }
    (void)options;
    wire::closeFd(controlFd);
    result.ok = true;
    return result;
}

} // namespace myshare
