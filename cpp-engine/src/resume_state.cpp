// Receiver resume state. See resume_state.h.
#include "resume_state.h"
#include "protocol.h"

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <sys/stat.h>

namespace myshare::resume {
namespace {
constexpr uint32_t kBitmapMagic = 0x4D534342; // "MSCB"

} // namespace

bool ensureDir(const std::string& path, std::string& error) {
    if (::mkdir(path.c_str(), 0775) == 0 || errno == EEXIST) return true;
    error = "cannot create folder " + path + ": " + std::strerror(errno);
    return false;
}

std::string partName(const FileSpec& f) {
    return proto::safeName(f.name) + "." + std::to_string(f.size) +
           "." + std::to_string(f.modifiedMs) + ".part";
}

bool loadBitmap(const std::string& bitmapPath,
                const std::string& partPath, const FileSpec& spec,
                uint32_t chunkSize, std::vector<uint8_t>& bitmap,
                const LogFn& log) {
    FILE* f = std::fopen(bitmapPath.c_str(), "rb");
    if (!f) return false;
    uint32_t magic = 0, storedChunk = 0;
    uint64_t size = 0;
    int64_t modified = 0;
    bool ok = std::fread(&magic, 4, 1, f) == 1 &&
              std::fread(&size, 8, 1, f) == 1 &&
              std::fread(&modified, 8, 1, f) == 1 &&
              std::fread(&storedChunk, 4, 1, f) == 1 &&
              magic == kBitmapMagic && size == spec.size &&
              modified == spec.modifiedMs && storedChunk == chunkSize &&
              std::fread(bitmap.data(), 1, bitmap.size(), f) ==
                  bitmap.size();
    std::fclose(f);
    struct stat st {};
    if (!ok || ::stat(partPath.c_str(), &st) != 0 ||
        uint64_t(st.st_size) < spec.size) {
        if (log) log("cpp-recv stale resume state ignored for " +
                     spec.name);
        std::fill(bitmap.begin(), bitmap.end(), 0);
        return false;
    }
    return true;
}

bool persistBitmap(const std::string& bitmapPath,
                   const FileSpec& spec, uint32_t chunkSize,
                   const std::vector<uint8_t>& bitmap,
                   std::string& error) {
    std::string tmp = bitmapPath + ".tmp";
    FILE* f = std::fopen(tmp.c_str(), "wb");
    if (!f) { error = "cannot write resume state: " + tmp; return false; }
    uint32_t magic = kBitmapMagic;
    bool ok = std::fwrite(&magic, 4, 1, f) == 1 &&
              std::fwrite(&spec.size, 8, 1, f) == 1 &&
              std::fwrite(&spec.modifiedMs, 8, 1, f) == 1 &&
              std::fwrite(&chunkSize, 4, 1, f) == 1 &&
              (bitmap.empty() ||
               std::fwrite(bitmap.data(), 1, bitmap.size(), f) ==
                   bitmap.size());
    if (std::fclose(f) != 0) ok = false;
    if (ok && std::rename(tmp.c_str(), bitmapPath.c_str()) != 0)
        ok = false;
    if (!ok) error = "cannot save resume state for " + spec.name;
    return ok;
}

std::string uniqueFinalPath(const std::string& dir,
                            const std::string& name) {
    std::string candidate = dir + "/" + name;
    struct stat st {};
    if (::stat(candidate.c_str(), &st) != 0) return candidate;
    size_t dot = name.find_last_of('.');
    std::string stem = dot == std::string::npos ? name : name.substr(0, dot);
    std::string ext = dot == std::string::npos ? "" : name.substr(dot);
    for (int i = 1; i < 10000; i++) {
        candidate = dir + "/" + stem + " (" + std::to_string(i) + ")" + ext;
        if (::stat(candidate.c_str(), &st) != 0) return candidate;
    }
    return dir + "/" + name + ".received";
}


} // namespace myshare::resume
