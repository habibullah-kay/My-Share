#pragma once
// Receiver resume state: partial-file naming, chunk bitmap
// persistence and final-path choice. Split out of
// receive.cpp to keep every source file under 500 lines.
#include "myshare/engine.h"

#include <cstdint>
#include <string>
#include <vector>

namespace myshare::resume {

bool ensureDir(const std::string& path, std::string& error);
std::string partName(const FileSpec& f);

// Loads the chunk bitmap for a partial file into `bitmap`
// (sized by the caller). Returns false and zeroes the
// bitmap when state is missing or stale.
bool loadBitmap(const std::string& bitmapPath,
                const std::string& partPath, const FileSpec& spec,
                uint32_t chunkSize, std::vector<uint8_t>& bitmap,
                const LogFn& log);
bool persistBitmap(const std::string& bitmapPath,
                   const FileSpec& spec, uint32_t chunkSize,
                   const std::vector<uint8_t>& bitmap,
                   std::string& error);
std::string uniqueFinalPath(const std::string& dir,
                            const std::string& name);

} // namespace myshare::resume
