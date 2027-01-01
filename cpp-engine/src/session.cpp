// Session helpers for MSCPP2. See session.h for the
// LocalSend concept this adapts (own implementation).
#include "session.h"
#include "sha256.h"
#include "wire.h"

#include <chrono>
#include <cstdio>
#include <cstring>
#include <sys/socket.h>
#include <unistd.h>
#include <vector>

namespace myshare::session {
namespace {
constexpr char kCancelFrame[4] = {'M', 'S', 'C', 'X'};
constexpr char kReadyByte = 'R';
} // namespace

std::string randomHex(size_t bytes) {
    std::vector<uint8_t> raw(bytes, 0);
    FILE* f = std::fopen("/dev/urandom", "rb");
    bool ok = f && std::fread(raw.data(), 1, bytes, f) == bytes;
    if (f) std::fclose(f);
    if (!ok) {
        // Urandom missing is not expected on Android/Linux;
        // mix time and pid so the id is still unpredictable
        // enough for a session label (tokens stay secret).
        uint64_t seed = uint64_t(
            std::chrono::steady_clock::now().time_since_epoch().count()) ^
            (uint64_t(::getpid()) << 32);
        for (size_t i = 0; i < bytes; i++) {
            seed = seed * 6364136223846793005ULL + 1442695040888963407ULL;
            raw[i] = uint8_t(seed >> 56);
        }
    }
    static const char* digits = "0123456789abcdef";
    std::string out;
    out.reserve(bytes * 2);
    for (uint8_t b : raw) {
        out += digits[b >> 4];
        out += digits[b & 0xF];
    }
    return out;
}

std::string fileIdFor(const std::string& token, uint32_t index,
                      const std::string& name) {
    std::string material = token + "|" + std::to_string(index) + "|" + name;
    auto digest = sha256Of(material.data(), material.size());
    return hexOf(digest).substr(0, 16);
}

std::array<uint8_t, 16> fileToken(const std::string& token,
                                  const std::string& sessionId,
                                  const std::string& fileId) {
    std::string material = token + "|" + sessionId + "|" + fileId;
    auto digest = sha256Of(material.data(), material.size());
    std::array<uint8_t, 16> out{};
    std::memcpy(out.data(), digest.data(), out.size());
    return out;
}

bool constantTimeEqual(const uint8_t* a, const uint8_t* b, size_t len) {
    uint8_t diff = 0;
    for (size_t i = 0; i < len; i++) diff |= uint8_t(a[i] ^ b[i]);
    return diff == 0;
}

bool constantTimeEqual(const std::string& a, const std::string& b) {
    if (a.size() != b.size()) return false;
    return constantTimeEqual(
        reinterpret_cast<const uint8_t*>(a.data()),
        reinterpret_cast<const uint8_t*>(b.data()), a.size());
}

void ControlMonitor::start(int controlFd,
                           std::function<void(bool)> onCancel) {
    fd_ = controlFd;
    onCancel_ = std::move(onCancel);
    running_.store(true);
    thread_ = std::thread([this] { run(); });
}

void ControlMonitor::stop() {
    running_.store(false);
    if (thread_.joinable()) thread_.join();
}

void ControlMonitor::run() {
    while (running_.load()) {
        fd_set rf;
        FD_ZERO(&rf);
        FD_SET(fd_, &rf);
        timeval tv{0, 100000};
        int rc = ::select(fd_ + 1, &rf, nullptr, nullptr, &tv);
        if (rc <= 0) continue;
        char peek[4] = {0, 0, 0, 0};
        ssize_t n = ::recv(fd_, peek, sizeof(peek),
                           MSG_PEEK | MSG_DONTWAIT);
        if (n == 0) {
            // Peer closed the control socket mid-session.
            if (running_.load() && onCancel_) onCancel_(true);
            return;
        }
        if (n < 0) {
            if (errno == EAGAIN || errno == EWOULDBLOCK ||
                errno == EINTR)
                continue;
            if (running_.load() && onCancel_) onCancel_(true);
            return;
        }
        if (n == 4 && std::memcmp(peek, kCancelFrame, 4) == 0) {
            char sink[4];
            ssize_t got = ::recv(fd_, sink, 4, MSG_DONTWAIT);
            (void)got; // frame identified by the peek above
            if (running_.load() && onCancel_) onCancel_(false);
            return;
        }
        if (peek[0] == kReadyByte) {
            char sink = 0;
            ssize_t got = ::recv(fd_, &sink, 1, MSG_DONTWAIT);
            if (got == 1) ready_.store(true);
            return;
        }
        if (n < 4 &&
            std::memcmp(peek, kCancelFrame, size_t(n)) == 0) {
            // Partial cancel frame: wait for the rest.
            std::this_thread::sleep_for(std::chrono::milliseconds(20));
            continue;
        }
        // Unknown bytes belong to the normal protocol;
        // leave them and avoid a busy loop.
        std::this_thread::sleep_for(std::chrono::milliseconds(50));
    }
}

bool sendCancel(int controlFd, std::string& error) {
    return wire::writeAll(controlFd, kCancelFrame, 4, error);
}

} // namespace myshare::session
