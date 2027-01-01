#pragma once
#include <cstddef>
#include <cstdint>
#include <string>

namespace myshare::wire {

// All integers on the wire are big-endian.
bool writeAll(int fd, const void* data, size_t len, std::string& error);
bool readAll(int fd, void* data, size_t len, std::string& error);
bool writeU16(int fd, uint16_t v, std::string& error);
bool writeU32(int fd, uint32_t v, std::string& error);
bool writeU64(int fd, uint64_t v, std::string& error);
bool readU16(int fd, uint16_t& v, std::string& error);
bool readU32(int fd, uint32_t& v, std::string& error);
bool readU64(int fd, uint64_t& v, std::string& error);
bool writeStr(int fd, const std::string& s, std::string& error);
bool readStr(int fd, std::string& s, size_t maxLen, std::string& error);

// Connects to host:port (IPv4 literal or hostname) with a timeout.
int connectTo(const std::string& host, uint16_t port, int timeoutMs,
              std::string& error);
// Listens on an ephemeral port; returns fd and sets portOut.
int listenEphemeral(uint16_t& portOut, std::string& error);
void tune(int fd); // TCP_NODELAY + large buffers, best effort
void closeFd(int& fd);

} // namespace myshare::wire
