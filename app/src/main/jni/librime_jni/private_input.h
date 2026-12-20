#pragma once

#include <atomic>

// JNI 与静态链接进同一库的 Rime 共用。独立词典工具默认使用普通模式。
inline std::atomic_bool& XimePrivateFlag() noexcept {
    static std::atomic_bool enabled{false};
    return enabled;
}

inline bool XimePrivateInput() noexcept {
    return XimePrivateFlag().load(std::memory_order_relaxed);
}
