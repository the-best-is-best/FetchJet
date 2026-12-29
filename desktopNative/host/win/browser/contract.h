#pragma once

#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>
#include <utility>

namespace fjbrowser {
constexpr std::uint32_t magic = 0x31424a46;
constexpr std::uint32_t abi = 1;
constexpr std::uint32_t timeout_ms = 20000;
constexpr std::uint32_t lifetime_ms = 600000;
constexpr int toolbar = 104;
constexpr std::size_t capacity = 2048;
enum class Exit : std::uint32_t { failure = 1, no_runtime = 2, offer = 3 };
struct Text {
    std::uint32_t length{};
    std::array<char, capacity> bytes{};
    bool set(std::string_view value) {
        if (value.empty() || value.size() > capacity) return false;
        length = static_cast<std::uint32_t>(value.copy(bytes.data(), capacity));
        return true;
    }
    std::string get() const {
        return length <= capacity ? std::string(bytes.data(), length) : std::string();
    }
};
struct Channel {
    std::uint32_t signature = magic, version = abi;
    std::uint64_t window{};
    std::uint32_t pid{};
    std::int32_t ready{}, stop{}, heartbeat{};
    Text request{}, reply{};
};
static_assert(sizeof(Channel) == 4136 && offsetof(Channel, reply) == 2084);

inline std::string origin(std::string_view url) {
    if (url.size() > capacity || !url.starts_with("https://")) return {};
    for (unsigned char c : url)
        if (c <= 32 || c >= 127 || std::string_view("\\\"<>'`").find(c) != url.npos) return {};
    auto name = url.substr(8, url.find_first_of("/?#", 8) - 8);
    if (name.size() > 253 || name.find('.') == name.npos ||
        name.ends_with(".localhost") || name.ends_with(".local")) return {};
    auto rest = name;
    for (;;) {
        auto point = rest.find('.');
        auto label = rest.substr(0, point);
        if (label.empty() || label.size() > 63 || label.front() == '-' || label.back() == '-') return {};
        for (char c : label)
            if (!(c >= 'a' && c <= 'z') && !(c >= '0' && c <= '9') && c != '-') return {};
        if (point == rest.npos) {
            if (label.find_first_not_of("abcdefghijklmnopqrstuvwxyz") != label.npos) return {};
            break;
        }
        rest.remove_prefix(point + 1);
    }
    return "https://" + std::string(name);
}

inline bool expired(std::uint64_t elapsed, bool ready) {
    return elapsed >= lifetime_ms || (!ready && elapsed >= timeout_ms);
}

inline bool valid(Channel &ch) {
    return ch.signature == magic && ch.version == abi && ch.pid && ch.window &&
           !std::atomic_ref(ch.stop).load() && !std::atomic_ref(ch.ready).load() && !ch.reply.length && !origin(ch.request.get()).empty();
}

inline bool candidate(std::string_view site, std::string_view url) {
    return !site.empty() && origin(url) == site && url.find_first_of("?#") == url.npos;
}

class Review {
    std::string site, pending;
public:
    bool begin(const std::string &url) {
        pending.clear();
        site = origin(url);
        return !site.empty();
    }
    const std::string &locked_site() const { return site; }
    void clear() { site.clear(); pending.clear(); }
    std::string finish(const Channel &ch, Exit status) {
        auto expected = std::exchange(site, {});
        pending.clear();
        if (status == Exit::offer && ch.signature == magic && ch.version == abi &&
            ch.ready == 1 && !ch.stop && candidate(expected, ch.reply.get()))
            pending = ch.reply.get();
        return pending;
    }
    std::string take(std::string_view displayed) {
        auto result = std::exchange(pending, {});
        return displayed == result ? result : std::string{};
    }
};
}
