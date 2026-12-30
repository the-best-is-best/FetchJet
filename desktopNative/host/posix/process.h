#pragma once
#include "../win/browser/contract.h"
#include <algorithm>
#include <cerrno>
#include <cstdlib>
#include <chrono>
#include <fcntl.h>
#include <signal.h>
#include <spawn.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>
#include <vector>

namespace fjhost::browser_tool {
#ifdef __APPLE__
constexpr char program[] = "/Library/FetchJetTools/Browser-v1/FetchJetBrowser.app/Contents/MacOS/FetchJetBrowser";
#else
constexpr char program[] = "/opt/fetchjet/browser-v1/FetchJetBrowser";
#endif

inline bool protected_path() {
    std::string path = program;
    for (;;) {
        struct stat st{};
        if (lstat(path.c_str(), &st) || st.st_uid || (st.st_mode & 0022)) return false;
        if (path == program) {
            if (!S_ISREG(st.st_mode) || st.st_nlink != 1 || !(st.st_mode & 0001) ||
                (st.st_mode & (S_ISUID | S_ISGID))) return false;
        } else if (!S_ISDIR(st.st_mode)) return false;
        if (path == "/") return true;
        path.resize(std::max<size_t>(1, path.rfind('/')));
    }
}

class Process {
    using Clock = std::chrono::steady_clock;
    Clock::time_point birth = Clock::now();
    int fd = -1;
    pid_t pid = -1;
    std::string buffer;
    static constexpr std::string_view hello = "FJ1 READY tabs review\n";
public:
    Process() = default;
    Process(const Process &) = delete;
    ~Process() {
        if (fd >= 0) ::close(fd);
        if (pid > 0 && waitpid(pid, nullptr, WNOHANG) == 0) {
            kill(pid, SIGKILL);
            while (waitpid(pid, nullptr, 0) < 0 && errno == EINTR) {}
        }
    }
    bool launch(const std::string &url) {
        if (fjbrowser::origin(url).empty() || !protected_path() || !geteuid()) return false;
        int pair[2];
        if (socketpair(AF_UNIX, SOCK_STREAM, 0, pair)) return false;
        fd = pair[0];
        auto finish = [&](bool ok) { ::close(pair[1]); return ok; };
        if (fcntl(fd, F_SETFD, FD_CLOEXEC) || fcntl(pair[1], F_SETFD, FD_CLOEXEC)) return finish(false);
        auto request = "FJ1 " + url + "\n";
        if (send(fd, request.data(), request.size(), MSG_DONTWAIT) != ssize_t(request.size())) return finish(false);
        posix_spawn_file_actions_t actions;
        if (posix_spawn_file_actions_init(&actions)) return finish(false);
        std::vector<std::string> vars{"PATH=/usr/bin:/bin"};
        for (auto name : {"HOME","LANG","DISPLAY","WAYLAND_DISPLAY","XDG_RUNTIME_DIR","XAUTHORITY","TMPDIR"}) {
            if (auto value = getenv(name)) vars.push_back(std::string(name)+"="+value);
        }
        std::vector<char *> env;
        for (auto &v : vars) env.push_back(v.data());
        env.push_back(nullptr);
        char *args[]{const_cast<char *>(program), nullptr};
        pid_t child = -1;
        bool ok = !posix_spawn_file_actions_adddup2(&actions, pair[1], 3);
#ifdef __APPLE__
        posix_spawnattr_t attr;
        if (!posix_spawnattr_init(&attr)) {
            ok = ok && !posix_spawnattr_setflags(&attr, POSIX_SPAWN_CLOEXEC_DEFAULT) &&
                 !posix_spawn(&child, program, &actions, &attr, args, env.data());
            posix_spawnattr_destroy(&attr);
        } else ok = false;
#else
        ok = ok && !posix_spawn_file_actions_addclosefrom_np(&actions, 4) &&
             !posix_spawn(&child, program, &actions, nullptr, args, env.data());
#endif
        posix_spawn_file_actions_destroy(&actions);
        if (ok) pid = child;
        return finish(ok);
    }
    bool ready() const { return buffer.starts_with(hello); }
    bool running(std::string &offer) {
        auto elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now()-birth).count();
        if (fjbrowser::expired(elapsed, ready())) return false;
        char bytes[2100];
        auto size = recv(fd, bytes, sizeof bytes, MSG_DONTWAIT);
        if (size > 0) {
            buffer.append(bytes, size);
            return buffer.size() <= hello.size()+11+fjbrowser::capacity;
        }
        if (size < 0) return errno == EAGAIN || errno == EINTR || errno == EWOULDBLOCK;
        int status = 0;
        auto rc = waitpid(pid, &status, WNOHANG);
        if (rc == 0 || (rc < 0 && errno == EINTR)) return true;
        pid = -1;
        if (rc > 0 && WIFEXITED(status) && WEXITSTATUS(status) == 3 && ready() &&
            buffer.substr(hello.size()).starts_with("FJ1 OFFER ") && buffer.ends_with('\n'))
            offer = buffer.substr(hello.size()+10, buffer.size()-hello.size()-11);
        return false;
    }
};
}
