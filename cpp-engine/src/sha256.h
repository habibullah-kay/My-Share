#pragma once
#include <array>
#include <cstddef>
#include <cstdint>
#include <string>

namespace myshare {

// Minimal SHA-256 (FIPS 180-4), streaming so large files are hashed
// in one pass without loading them into memory.
class Sha256 {
  public:
    Sha256() { reset(); }
    void reset();
    void update(const void* data, size_t len);
    std::array<uint8_t, 32> finish();

  private:
    void block(const uint8_t* p);
    uint32_t state_[8];
    uint64_t total_ = 0;
    uint8_t buf_[64];
    size_t bufLen_ = 0;
};

std::array<uint8_t, 32> sha256Of(const void* data, size_t len);
std::string hexOf(const std::array<uint8_t, 32>& digest);
// Hashes a whole file; returns false and sets error on I/O failure.
bool sha256File(const std::string& path,
                std::array<uint8_t, 32>& out, std::string& error);

} // namespace myshare
