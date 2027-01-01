#include "wire.h"

#include <arpa/inet.h>
#include <cerrno>
#include <cstring>
#include <fcntl.h>
#include <netdb.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <sys/socket.h>
#include <unistd.h>

namespace myshare::wire {
namespace {
std::string errnoText(const char* what) {
    return std::string(what) + ": " + std::strerror(errno);
}
} // namespace

bool writeAll(int fd, const void* data, size_t len, std::string& error) {
    const uint8_t* p = static_cast<const uint8_t*>(data);
    while (len > 0) {
        ssize_t n = ::send(fd, p, len, MSG_NOSIGNAL);
        if (n < 0) {
            if (errno == EINTR) continue;
            error = errnoText("send failed");
            return false;
        }
        if (n == 0) { error = "send failed: connection closed"; return false; }
        p += n; len -= size_t(n);
    }
    return true;
}

bool readAll(int fd, void* data, size_t len, std::string& error) {
    uint8_t* p = static_cast<uint8_t*>(data);
    while (len > 0) {
        ssize_t n = ::recv(fd, p, len, 0);
        if (n < 0) {
            if (errno == EINTR) continue;
            error = errnoText("receive failed");
            return false;
        }
        if (n == 0) { error = "peer closed the connection"; return false; }
        p += n; len -= size_t(n);
    }
    return true;
}

bool writeU16(int fd, uint16_t v, std::string& e) {
    uint8_t b[2] = {uint8_t(v >> 8), uint8_t(v)};
    return writeAll(fd, b, 2, e);
}
bool writeU32(int fd, uint32_t v, std::string& e) {
    uint8_t b[4];
    for (int i = 0; i < 4; i++) b[i] = uint8_t(v >> (24 - i * 8));
    return writeAll(fd, b, 4, e);
}
bool writeU64(int fd, uint64_t v, std::string& e) {
    uint8_t b[8];
    for (int i = 0; i < 8; i++) b[i] = uint8_t(v >> (56 - i * 8));
    return writeAll(fd, b, 8, e);
}
bool readU16(int fd, uint16_t& v, std::string& e) {
    uint8_t b[2];
    if (!readAll(fd, b, 2, e)) return false;
    v = uint16_t((b[0] << 8) | b[1]);
    return true;
}
bool readU32(int fd, uint32_t& v, std::string& e) {
    uint8_t b[4];
    if (!readAll(fd, b, 4, e)) return false;
    v = 0;
    for (int i = 0; i < 4; i++) v = (v << 8) | b[i];
    return true;
}
bool readU64(int fd, uint64_t& v, std::string& e) {
    uint8_t b[8];
    if (!readAll(fd, b, 8, e)) return false;
    v = 0;
    for (int i = 0; i < 8; i++) v = (v << 8) | b[i];
    return true;
}
bool writeStr(int fd, const std::string& s, std::string& e) {
    if (s.size() > 65535) { e = "string too long to send"; return false; }
    return writeU16(fd, uint16_t(s.size()), e) &&
           (s.empty() || writeAll(fd, s.data(), s.size(), e));
}
bool readStr(int fd, std::string& s, size_t maxLen, std::string& e) {
    uint16_t len = 0;
    if (!readU16(fd, len, e)) return false;
    if (len > maxLen) { e = "string longer than allowed"; return false; }
    s.assign(len, '\0');
    return len == 0 || readAll(fd, s.data(), len, e);
}

void tune(int fd) {
    int one = 1;
    if (::setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof(one)) != 0) {
        // Best effort only; a failed tune must not kill the transfer.
    }
    int buf = 1 << 20;
    ::setsockopt(fd, SOL_SOCKET, SO_SNDBUF, &buf, sizeof(buf));
    ::setsockopt(fd, SOL_SOCKET, SO_RCVBUF, &buf, sizeof(buf));
}

int connectTo(const std::string& host, uint16_t port, int timeoutMs,
              std::string& error) {
    addrinfo hints{};
    hints.ai_family = AF_INET;
    hints.ai_socktype = SOCK_STREAM;
    addrinfo* res = nullptr;
    std::string portStr = std::to_string(port);
    int gai = ::getaddrinfo(host.c_str(), portStr.c_str(), &hints, &res);
    if (gai != 0) {
        error = "cannot resolve peer " + host + ": " + gai_strerror(gai);
        return -1;
    }
    int fd = -1;
    for (addrinfo* ai = res; ai; ai = ai->ai_next) {
        fd = ::socket(ai->ai_family, ai->ai_socktype, ai->ai_protocol);
        if (fd < 0) continue;
        int flags = ::fcntl(fd, F_GETFL, 0);
        ::fcntl(fd, F_SETFL, flags | O_NONBLOCK);
        int rc = ::connect(fd, ai->ai_addr, ai->ai_addrlen);
        if (rc != 0 && errno == EINPROGRESS) {
            fd_set wf;
            FD_ZERO(&wf); FD_SET(fd, &wf);
            timeval tv{timeoutMs / 1000, (timeoutMs % 1000) * 1000};
            rc = ::select(fd + 1, nullptr, &wf, nullptr, &tv);
            int soErr = 0; socklen_t sl = sizeof(soErr);
            if (rc > 0 &&
                ::getsockopt(fd, SOL_SOCKET, SO_ERROR, &soErr, &sl) == 0 &&
                soErr == 0) {
                rc = 0;
            } else {
                errno = soErr ? soErr : ETIMEDOUT;
                rc = -1;
            }
        }
        ::fcntl(fd, F_SETFL, flags);
        if (rc == 0) break;
        error = errnoText("connect failed");
        ::close(fd);
        fd = -1;
    }
    ::freeaddrinfo(res);
    if (fd >= 0) tune(fd);
    return fd;
}

int listenEphemeral(uint16_t& portOut, std::string& error) {
    int fd = ::socket(AF_INET, SOCK_STREAM, 0);
    if (fd < 0) { error = errnoText("socket failed"); return -1; }
    int one = 1;
    ::setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
    sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = htonl(INADDR_ANY);
    addr.sin_port = 0;
    if (::bind(fd, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) != 0 ||
        ::listen(fd, 16) != 0) {
        error = errnoText("listen failed");
        ::close(fd);
        return -1;
    }
    socklen_t len = sizeof(addr);
    if (::getsockname(fd, reinterpret_cast<sockaddr*>(&addr), &len) != 0) {
        error = errnoText("getsockname failed");
        ::close(fd);
        return -1;
    }
    portOut = ntohs(addr.sin_port);
    return fd;
}

void closeFd(int& fd) {
    if (fd >= 0) { ::shutdown(fd, SHUT_RDWR); ::close(fd); fd = -1; }
}

} // namespace myshare::wire
