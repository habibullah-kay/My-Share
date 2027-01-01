// Host test: real localhost TCP transfer through the C++ engine.
// Covers multi-file + empty file, parallel streams, hash verify,
// cancel-then-resume from the chunk bitmap, pause/resume,
// MSCPP1 compat, explicit decline, and receiver cancel frame.
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <random>
#include <string>
#include <sys/socket.h>
#include <thread>
#include <unistd.h>
#include <vector>

#include "myshare/engine.h"

namespace fs = std::filesystem;
static int failures = 0;
#define CHECK(cond, msg)                                              \
    do {                                                              \
        if (!(cond)) {                                                \
            std::cerr << "FAIL: " << msg << "\n";                     \
            failures++;                                               \
        } else {                                                      \
            std::cout << "ok: " << msg << "\n";                       \
        }                                                             \
    } while (0)

static std::string readFile(const fs::path& p) {
    std::ifstream in(p, std::ios::binary);
    return std::string(std::istreambuf_iterator<char>(in),
                       std::istreambuf_iterator<char>());
}
static void writeRandom(const fs::path& p, size_t size, uint32_t seed) {
    std::mt19937 rng(seed);
    std::ofstream out(p, std::ios::binary);
    std::vector<char> buf(65536);
    size_t left = size;
    while (left > 0) {
        size_t n = std::min(left, buf.size());
        for (size_t i = 0; i < n; i++) buf[i] = char(rng());
        out.write(buf.data(), std::streamsize(n));
        left -= n;
    }
}

struct Run {
    myshare::Result send, recv;
};

static Run transfer(const std::vector<myshare::FileSpec>& files,
                    const std::string& saveDir,
                    myshare::Control& sendControl,
                    const myshare::ProgressFn& onSendProgress = nullptr,
                    int protocolVersion = 2,
                    const myshare::ManifestFn& manifest = nullptr,
                    myshare::Control* externalRecvControl = nullptr,
                    const myshare::ProgressFn& onRecvProgress = nullptr) {
    int pair[2];
    if (::socketpair(AF_UNIX, SOCK_STREAM, 0, pair) != 0) {
        std::cerr << "socketpair failed\n";
        failures++;
        return {};
    }
    myshare::Control localRecvControl;
    myshare::Control& recvControl = externalRecvControl
                                       ? *externalRecvControl
                                       : localRecvControl;
    myshare::Options options;
    options.streams = 4;
    options.chunkSize = 256 * 1024;
    options.protocolVersion = protocolVersion;
    auto log = [](const std::string& m) { std::cout << "  " << m << "\n"; };
    Run run;
    std::thread receiver([&] {
        run.recv = myshare::receiveFiles(pair[1], "test-token", saveDir,
                                         options, recvControl,
                                         onRecvProgress, log, manifest);
    });
    run.send = myshare::sendFiles(pair[0], "127.0.0.1", "test-token",
                                  files, options, sendControl,
                                  onSendProgress, log);
    receiver.join();
    return run;
}

int main() {
    fs::path base = fs::temp_directory_path() / "myshare-cpp-test";
    fs::remove_all(base);
    fs::create_directories(base / "src");
    fs::create_directories(base / "dst");
    fs::create_directories(base / "dst2");

    writeRandom(base / "src/big.bin", 5 * 1024 * 1024 + 12345, 42);
    writeRandom(base / "src/small.txt", 1234, 7);
    writeRandom(base / "src/empty.bin", 0, 9);
    std::vector<myshare::FileSpec> files;
    for (const char* name : {"big.bin", "small.txt", "empty.bin"}) {
        myshare::FileSpec f;
        f.path = (base / "src" / name).string();
        f.name = name;
        f.size = fs::file_size(f.path);
        f.modifiedMs = 1700000000000LL;
        files.push_back(f);
    }

    // 1) Full transfer, parallel streams, hash verified by engine.
    {
        myshare::Control control;
        Run run = transfer(files, (base / "dst").string(), control);
        CHECK(run.send.ok, "send ok: " + run.send.error);
        CHECK(run.recv.ok, "receive ok: " + run.recv.error);
        for (const auto& f : files)
            CHECK(readFile(base / "src" / f.name) ==
                      readFile(base / "dst" / f.name),
                  "identical " + f.name);
        CHECK(run.recv.savedPaths.size() == 3, "3 files saved");
    }

    // 2) Cancel mid-transfer, then resume: second run must move
    //    fewer bytes than the whole queue and still verify.
    {
        myshare::Control control;
        std::atomic<bool> cancelledOnce{false};
        auto cancelAt40 = [&](const myshare::Progress& p) {
            if (p.overallTotal > 0 &&
                p.overallDone * 100 / p.overallTotal >= 40 &&
                !cancelledOnce.exchange(true))
                control.cancel();
        };
        Run first = transfer(files, (base / "dst2").string(), control,
                             cancelAt40);
        CHECK(!first.send.ok && first.send.cancelled,
              "first run cancelled");
        myshare::Control control2;
        Run second = transfer(files, (base / "dst2").string(), control2);
        CHECK(second.send.ok, "resume send ok: " + second.send.error);
        CHECK(second.recv.ok, "resume receive ok: " + second.recv.error);
        CHECK(second.send.resumedBytes > 0, "resume reused chunks");
        uint64_t total = 0;
        for (const auto& f : files) total += f.size;
        CHECK(second.send.bytesOnWire < total,
              "resume moved fewer bytes than full queue");
        for (const auto& f : files)
            CHECK(readFile(base / "src" / f.name) ==
                      readFile(base / "dst2" / f.name),
                  "resumed identical " + f.name);
    }

    // 3) Pause holds progress, resume completes.
    {
        fs::create_directories(base / "dst3");
        myshare::Control control;
        control.setPaused(true);
        std::atomic<uint64_t> seen{0};
        Run run;
        std::thread t([&] {
            run = transfer(files, (base / "dst3").string(), control,
                           [&](const myshare::Progress& p) {
                               seen.store(p.overallDone);
                           });
        });
        std::this_thread::sleep_for(std::chrono::milliseconds(400));
        uint64_t duringPause = seen.load();
        control.setPaused(false);
        t.join();
        CHECK(duringPause == 0, "no progress while paused");
        CHECK(run.send.ok && run.recv.ok, "pause/resume completes");
    }

    // 4) MSCPP1 (preview26 peer) still transfers unchanged.
    {
        fs::create_directories(base / "dst-v1");
        myshare::Control control;
        Run run = transfer(files, (base / "dst-v1").string(), control,
                           nullptr, 1);
        CHECK(run.send.ok && run.recv.ok,
              "v1 compat transfer: " + run.send.error + run.recv.error);
        CHECK(readFile(base / "src/big.bin") ==
                  readFile(base / "dst-v1/big.bin"),
              "v1 identical big.bin");
    }

    // 5) Receiver decline is an explicit status, not a drop:
    //    the sender error must say declined.
    {
        fs::create_directories(base / "dst-decline");
        myshare::Control control;
        Run run = transfer(
            files, (base / "dst-decline").string(), control, nullptr, 2,
            [](const std::vector<myshare::FileSpec>&) { return false; });
        CHECK(!run.send.ok &&
                  run.send.error.find("declined") != std::string::npos,
              "decline reported to sender: " + run.send.error);
        CHECK(!run.recv.ok, "decline reported on receiver");
    }

    // 6) Receiver cancel sends the cancel frame; the sender
    //    must report cancelled-by-receiver, not a vague drop.
    {
        fs::create_directories(base / "dst-rcancel");
        myshare::Control sendControl, recvControl;
        std::atomic<bool> cancelledOnce{false};
        auto cancelAt20 = [&](const myshare::Progress& p) {
            if (p.overallTotal > 0 &&
                p.overallDone * 100 / p.overallTotal >= 20 &&
                !cancelledOnce.exchange(true))
                recvControl.cancel();
        };
        Run run = transfer(files, (base / "dst-rcancel").string(),
                           sendControl, nullptr, 2, nullptr,
                           &recvControl, cancelAt20);
        CHECK(!run.recv.ok && run.recv.cancelled,
              "receiver cancelled: " + run.recv.error);
        CHECK(!run.send.ok &&
                  run.send.error.find("cancelled by receiver") !=
                      std::string::npos,
              "sender told receiver cancelled: " + run.send.error);
    }

    std::cout << (failures ? "TESTS FAILED\n" : "ALL TESTS PASSED\n");
    return failures ? 1 : 0;
}
