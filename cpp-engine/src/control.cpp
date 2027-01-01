#include "myshare/engine.h"

namespace myshare {

void Control::setPaused(bool value) {
    {
        std::lock_guard<std::mutex> lock(mutex);
        paused.store(value);
    }
    cv.notify_all();
}

void Control::cancel() {
    {
        std::lock_guard<std::mutex> lock(mutex);
        cancelled.store(true);
        paused.store(false);
    }
    cv.notify_all();
}

bool Control::waitIfPaused() {
    std::unique_lock<std::mutex> lock(mutex);
    cv.wait(lock, [&] { return !paused.load() || cancelled.load(); });
    return !cancelled.load();
}

} // namespace myshare
