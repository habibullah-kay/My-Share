#pragma once
// Wire protocols between two native engines.
//
// MSCPP2 (preview27, both peers protocol v7): LocalSend-style
// session semantics adapted to this binary protocol (own
// code; see session.h and NOTICE). Sender manifest entries
// carry a file id and, for small files, the whole-file
// SHA-256 up front. Receiver replies with an accept status
// (0 accepted / 1 declined / 2 error); on accept it issues a
// session id and one 16-byte token per file beside the
// resume bitmaps and data port. Data connections present
// token + session id; chunk frames carry the file token.
// Either side may send "MSCX" on the control socket to
// cancel the session explicitly; after the data phase the
// receiver sends 'R' before the hash verdict exchange.
//
// MSCPP1 (preview26 peer, protocol v6): unchanged below.
// Control socket (already authenticated by Kotlin/QR):
//   sender -> "MSCPP1" u32 chunkSize u32 fileCount
//             per file: str name, u64 size, i64 modifiedMs
//   receiver -> per file: u32 bitmapLen, bitmap bytes (1 bit/chunk,
//             bit set = chunk already on disk, resume skips it)
//             u16 dataPort
//   sender -> per file: 32-byte whole-file SHA-256   (after data)
//   receiver -> per file: u8 status (0 ok, 1 hash mismatch, 2 error)
// Data connections (sender -> receiver dataPort), each:
//   str token, then chunk frames until a frame with fileIndex=0xFFFFFFFF:
//   u32 fileIndex, u64 offset, u32 len, 32-byte chunk SHA-256, payload
#include <cstdint>
#include <string>
#include <vector>

namespace myshare::proto {

inline constexpr char kMagic[7] = "MSCPP1";
inline constexpr char kMagicV2[7] = "MSCPP2";
// Files up to this size carry their SHA-256 in the MSCPP2
// manifest (LocalSend FileDto.sha256 is likewise optional);
// larger files keep the background hash + final verdict so
// the first byte is never delayed by a full-file pass.
inline constexpr uint64_t kManifestHashMaxBytes = 8ull << 20;
inline constexpr uint32_t kEndFrame = 0xFFFFFFFFu;
inline constexpr uint32_t kMaxFiles = 10000;
inline constexpr uint32_t kMinChunk = 64 * 1024;
inline constexpr uint32_t kMaxChunk = 16 * 1024 * 1024;

inline uint64_t chunkCount(uint64_t size, uint32_t chunkSize) {
    if (size == 0) return 0;
    return (size + chunkSize - 1) / chunkSize;
}
inline uint32_t chunkLen(uint64_t size, uint32_t chunkSize, uint64_t index) {
    uint64_t off = index * chunkSize;
    uint64_t left = size - off;
    return uint32_t(left < chunkSize ? left : chunkSize);
}
inline bool bitGet(const std::vector<uint8_t>& bits, uint64_t i) {
    return (bits[size_t(i / 8)] >> (i % 8)) & 1;
}
inline void bitSet(std::vector<uint8_t>& bits, uint64_t i) {
    bits[size_t(i / 8)] |= uint8_t(1u << (i % 8));
}
// Bytes represented by set bits (last chunk may be short).
inline uint64_t bitmapBytes(const std::vector<uint8_t>& bits,
                            uint64_t size, uint32_t chunkSize) {
    uint64_t total = 0, count = chunkCount(size, chunkSize);
    for (uint64_t i = 0; i < count; i++)
        if (bitGet(bits, i)) total += chunkLen(size, chunkSize, i);
    return total;
}
// Strips any directory part; never returns empty or dot names.
inline std::string safeName(const std::string& raw) {
    std::string name = raw;
    size_t slash = name.find_last_of("/\\");
    if (slash != std::string::npos) name = name.substr(slash + 1);
    std::string clean;
    for (char c : name)
        clean += (c == '\0' || c == '/' || c == '\\') ? '_' : c;
    if (clean.empty() || clean == "." || clean == "..")
        clean = "received-file";
    return clean;
}

} // namespace myshare::proto
