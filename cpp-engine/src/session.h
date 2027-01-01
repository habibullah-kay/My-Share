#pragma once
// Session helpers for protocol MSCPP2.
//
// Adapted concept (own code, nothing copied): LocalSend
// (https://github.com/localsend/localsend, Apache-2.0) gives
// every accepted transfer a session id plus one token per
// accepted file, and lets either side cancel the session
// explicitly instead of just dropping the connection. My
// Share maps that onto its existing binary control socket:
// the receiver issues the session id and per-file tokens in
// its manifest reply, data connections present the session
// token + session id, every chunk frame carries its file
// token, and either side may send the cancel frame "MSCX"
// on the control socket while data is moving.
#include <array>
#include <atomic>
#include <cstdint>
#include <functional>
#include <string>
#include <thread>

namespace myshare::session {

// Random lowercase hex (2*bytes chars) from /dev/urandom;
// falls back to a time/pid mix with a log-free best effort
// only if urandom is unavailable (never empty).
std::string randomHex(size_t bytes);

// Stable per-file id for one transfer, derived from the
// fresh session token so ids never repeat across sessions.
std::string fileIdFor(const std::string& token, uint32_t index,
                      const std::string& name);

// 16-byte per-file token: first half of
// SHA-256(token | sessionId | fileId). Only the two peers
// (who know the fresh token) can derive it.
std::array<uint8_t, 16> fileToken(const std::string& token,
                                  const std::string& sessionId,
                                  const std::string& fileId);

bool constantTimeEqual(const uint8_t* a, const uint8_t* b, size_t len);
bool constantTimeEqual(const std::string& a, const std::string& b);

// Watches the control socket during the data phase without
// consuming protocol bytes: peeks (MSG_PEEK) and only eats
// the 4-byte cancel frame "MSCX" or, on the sender, the
// receiver's 1-byte data-phase-ready 'R'. Anything else is
// left in the socket for the normal protocol reader.
class ControlMonitor {
  public:
    // onCancel runs on the monitor thread when the peer
    // sends the cancel frame or closes the control socket.
    void start(int controlFd, std::function<void(bool closed)> onCancel);
    void stop();
    bool ready() const { return ready_.load(); }
    ~ControlMonitor() { stop(); }

  private:
    void run();
    int fd_ = -1;
    std::atomic<bool> running_{false};
    std::atomic<bool> ready_{false};
    std::function<void(bool)> onCancel_;
    std::thread thread_;
};

// Best-effort cancel frame; returns false (with error text)
// when the peer is already gone. Caller logs the result.
bool sendCancel(int controlFd, std::string& error);

} // namespace myshare::session
