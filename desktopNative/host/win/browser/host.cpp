#define NOMINMAX
#include <windows.h>
#include <shlobj.h>
#include <softpub.h>
#include <wintrust.h>

#include "app_host.h"
#include "browser_tool.h"
#include "contract.h"

#include <atomic>
#include <chrono>
#include <memory>
#include <vector>

namespace fjhost::browser_tool {
namespace {
using namespace fjbrowser;
static_assert(std::atomic_ref<std::int32_t>::is_always_lock_free);

struct Handle {
    HANDLE value = nullptr;
    Handle() = default;
    Handle(const Handle &) = delete;
    ~Handle() { reset(); }
    void reset() {
        if (value && value != INVALID_HANDLE_VALUE) CloseHandle(value);
        value = nullptr;
    }
};

std::wstring known(REFKNOWNFOLDERID id) {
    PWSTR value = nullptr;
    auto hr = SHGetKnownFolderPath(id, KF_FLAG_DEFAULT, nullptr, &value);
    std::wstring path = SUCCEEDED(hr) && value ? value : L"";
    CoTaskMemFree(value);
    return path;
}

bool trusted(HANDLE file, const std::wstring &name) {
    WINTRUST_FILE_INFO target{};
    target.cbStruct = sizeof(target);
    target.pcwszFilePath = name.c_str();
    target.hFile = file;
    WINTRUST_DATA data{};
    data.cbStruct = sizeof(data);
    data.dwUIChoice = WTD_UI_NONE;
    data.fdwRevocationChecks = WTD_REVOKE_WHOLECHAIN;
    data.dwUnionChoice = WTD_CHOICE_FILE;
    data.pFile = &target;
    data.dwStateAction = WTD_STATEACTION_VERIFY;
    data.dwProvFlags = WTD_CACHE_ONLY_URL_RETRIEVAL | WTD_REVOCATION_CHECK_CHAIN_EXCLUDE_ROOT;
    GUID policy = WINTRUST_ACTION_GENERIC_VERIFY_V2;
    auto result = WinVerifyTrust(reinterpret_cast<HWND>(INVALID_HANDLE_VALUE), &policy, &data);
    data.dwStateAction = WTD_STATEACTION_CLOSE;
    WinVerifyTrust(reinterpret_cast<HWND>(INVALID_HANDLE_VALUE), &policy, &data);
    return result == ERROR_SUCCESS;
}

struct Package {
    Handle root, folder, file;
    std::wstring path;

    bool lock(Handle &handle, bool directory) {
        handle.value = CreateFileW(path.c_str(), directory ? FILE_READ_ATTRIBUTES : GENERIC_READ,
            FILE_SHARE_READ, nullptr, OPEN_EXISTING,
            FILE_FLAG_OPEN_REPARSE_POINT | (directory ? FILE_FLAG_BACKUP_SEMANTICS : 0), nullptr);
        BY_HANDLE_FILE_INFORMATION info{};
        if (handle.value == INVALID_HANDLE_VALUE || !GetFileInformationByHandle(handle.value, &info) ||
            (info.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT) ||
            bool(info.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) != directory) return false;
        wchar_t finalPath[512]{};
        auto length = GetFinalPathNameByHandleW(handle.value, finalPath, 512, FILE_NAME_NORMALIZED);
        if (!length || length >= 512 || L"\\\\?\\" + path != finalPath) return false;
        if (directory) return true;
        return info.nNumberOfLinks == 1 && !info.nFileSizeHigh && info.nFileSizeLow &&
               info.nFileSizeLow <= 8388608 && std::to_string(info.nFileSizeLow) == core_call("browser.bytes.v1", "");
    }

    bool verify() {
        if (core_call("browser.bytes.v1", "").empty()) return false;
        path = known(FOLDERID_ProgramFilesX64);
        if (path.size() < 3 || path.substr(1, 2) != L":\\" ||
            GetDriveTypeW(path.substr(0, 3).c_str()) != DRIVE_FIXED) return false;
        path += L"\\FetchJetTools";
        if (!lock(root, true)) return false;
        path += L"\\Browser-v1";
        if (!lock(folder, true)) return false;
        path += L"\\FetchJetBrowser.exe";
        if (!lock(file, false)) return false;
        char utf8[2048]{};
        return WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, path.c_str(), -1, utf8, 2048, nullptr, nullptr) &&
               core_call("browser.verify.v1", utf8) == "verified" && trusted(file.value, path);
    }
};

struct Process {
    Package package;
    Handle job, mapping, process;
    Channel *channel = nullptr;
    ULONGLONG birth = 0;

    ~Process() {
        if (channel) std::atomic_ref(channel->stop).store(1);
        if (process.value) WaitForSingleObject(process.value, 250);
        job.reset();
        if (channel) UnmapViewOfFile(channel);
    }

    bool spawn(HWND owner, const std::string &url) {
        if (!owner || !IsWindowVisible(owner) || IsIconic(owner) || !package.verify()) return false;
        if (!ui().global<BrowserUi>().get_open() || !ui().global<BrowserUi>().get_enabled() ||
            !IsWindowVisible(owner) || IsIconic(owner)) return false;
        job.value = CreateJobObjectW(nullptr, nullptr);
        JOBOBJECT_EXTENDED_LIMIT_INFORMATION limits{};
        limits.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
        if (!job.value || !SetInformationJobObject(job.value, JobObjectExtendedLimitInformation, &limits, sizeof(limits)))
            return false;
        mapping.value = CreateFileMappingW(INVALID_HANDLE_VALUE, nullptr, PAGE_READWRITE, 0, sizeof(Channel), nullptr);
        if (!mapping.value) return false;
        auto mem = MapViewOfFile(mapping.value, FILE_MAP_WRITE, 0, 0, sizeof(Channel));
        if (!mem) return false;
        channel = new(mem) Channel{};
        channel->pid = GetCurrentProcessId();
        channel->window = reinterpret_cast<std::uintptr_t>(owner);
        if (!channel->request.set(url) || !valid(*channel)) return false;

        auto windows = known(FOLDERID_Windows);
        auto system = known(FOLDERID_System);
        auto local = known(FOLDERID_LocalAppData);
        auto profile = known(FOLDERID_Profile);
        if (windows.empty() || system.empty() || local.empty() || profile.empty()) return false;
        std::wstring env;
        for (auto line : {L"LOCALAPPDATA=" + local, L"PATH=" + system, L"SystemRoot=" + windows,
                          L"TEMP=" + local + L"\\Temp", L"TMP=" + local + L"\\Temp",
                          L"USERPROFILE=" + profile, L"windir=" + windows}) {
            env += line;
            env.push_back(0);
        }
        env.push_back(0);
        SIZE_T bytes = 0;
        InitializeProcThreadAttributeList(nullptr, 1, 0, &bytes);
        if (!bytes) return false;
        std::vector<unsigned char> storage(bytes);
        STARTUPINFOEXW startup{};
        startup.StartupInfo.cb = sizeof(startup);
        startup.lpAttributeList = reinterpret_cast<LPPROC_THREAD_ATTRIBUTE_LIST>(storage.data());
        if (!InitializeProcThreadAttributeList(startup.lpAttributeList, 1, 0, &bytes)) return false;
        PROCESS_INFORMATION pi{};
        std::wstring cmd = L"\"" + package.path + L"\" --fetchjet-browser-v1 " +
            std::to_wstring(reinterpret_cast<std::uintptr_t>(mapping.value));
        bool ok = SetHandleInformation(mapping.value, HANDLE_FLAG_INHERIT, HANDLE_FLAG_INHERIT) &&
            UpdateProcThreadAttribute(startup.lpAttributeList, 0, PROC_THREAD_ATTRIBUTE_HANDLE_LIST,
                                      &mapping.value, sizeof(HANDLE), nullptr, nullptr) &&
            CreateProcessW(package.path.c_str(), cmd.data(), nullptr, nullptr, TRUE,
                CREATE_SUSPENDED | EXTENDED_STARTUPINFO_PRESENT | CREATE_UNICODE_ENVIRONMENT,
                env.data(), system.c_str(), &startup.StartupInfo, &pi);
        mapping.reset();
        DeleteProcThreadAttributeList(startup.lpAttributeList);
        if (!ok) return false;
        process.value = pi.hProcess;
        birth = GetTickCount64();
        ok = AssignProcessToJobObject(job.value, process.value) && ResumeThread(pi.hThread) == 1;
        CloseHandle(pi.hThread);
        if (!ok) TerminateProcess(process.value, 1);
        return ok;
    }
};

auto &panel() { return ui().global<BrowserUi>(); }
auto &tr() { return ui().global<Tr>(); }

std::unique_ptr<Process> running;
Review review;
slint::Timer monitor;

void reset() {
    monitor.stop();
    running.reset();
    review.clear();
    panel().set_busy(false);
    panel().set_offered(false);
    panel().set_address(slint::SharedString());
    panel().set_revision(panel().get_revision() + 1);
}

void poll() {
    if (!running) return;
    auto owner = ui().window().win32_hwnd();
    if (!owner || IsIconic(owner) || !IsWindowVisible(owner) ||
        reinterpret_cast<std::uintptr_t>(owner) != running->channel->window) return close();
    auto &ch = *running->channel;
    std::atomic_ref(ch.heartbeat).fetch_add(1);
    auto elapsed = GetTickCount64() - running->birth;
    bool ready = std::atomic_ref(ch.ready).load() == 1;
    auto wait = WaitForSingleObject(running->process.value, 0);
    if (wait == WAIT_TIMEOUT && !expired(elapsed, ready)) {
        if (ready && plain(panel().get_message()) != review.locked_site())
            panel().set_message(slint::SharedString(review.locked_site()));
        return;
    }
    DWORD status = 0;
    if (wait != WAIT_OBJECT_0 || expired(elapsed, ready) ||
        !GetExitCodeProcess(running->process.value, &status)) status = 0;
    auto url = review.finish(ch, static_cast<Exit>(status));
    monitor.stop();
    running.reset();
    panel().set_busy(false);
    panel().set_offered(!url.empty());
    panel().set_address(slint::SharedString(url));
    panel().set_revision(panel().get_revision() + 1);
    if (!url.empty()) panel().set_message(tr().get_sysDeviceModeLink());
    else if (status == static_cast<DWORD>(Exit::no_runtime))
        panel().set_message(slint::SharedString("WebView2 Evergreen 131.0.2903.40+ · " + plain(tr().get_playlistNotAvailable())));
    else panel().set_message(tr().get_playlistNotAvailable());
}
}

void close() {
    if (!has_ui() || !panel().get_open()) return;
    reset();
    panel().set_message(slint::SharedString());
    panel().set_open(false);
}

void wire() {
    if (core_call("browser.bytes.v1", "").empty()) return;
    panel().set_available(true);
    panel().on_show([] {
        if (panel().get_open() || ui().global<Core>().get_add().visible) return;
        // Recheck the exact approved installed package at every direct entry.
        // No installer/download capability exists until an approved release is provisioned.
        Package package;
        if (!package.verify()) {
            panel().set_enabled(false);
            ui().global<Act>().invoke_settingClick(slint::SharedString("browserToolUnavailable"));
            return;
        }
        panel().set_enabled(true);
        reset();
        panel().set_message(tr().get_linkBrowserInApp());
        panel().set_open(true);
        const auto home = core_call("browser.home.v1", "");
        if (!home.empty()) panel().invoke_visit(slint::SharedString(home));
    });
    panel().on_close([] { close(); });
    panel().on_visit([](slint::SharedString input) {
        if (!panel().get_enabled() || !panel().get_open() || running || panel().get_offered()) return;
        auto url = plain(input);
        if (!review.begin(url)) {
            panel().set_message(tr().get_extBlockedLabel());
            return;
        }
        auto process = std::make_unique<Process>();
        if (!process->spawn(ui().window().win32_hwnd(), url)) {
            review.clear();
            panel().set_message(tr().get_playlistNotAvailable());
            return;
        }
        if (!panel().get_open() || !panel().get_enabled()) return;
        running = std::move(process);
        panel().set_busy(true);
        panel().set_address(slint::SharedString(url));
        panel().set_revision(panel().get_revision() + 1);
        panel().set_message(tr().get_torrentDetailsLoading());
        monitor.start(slint::TimerMode::Repeated, std::chrono::milliseconds(100), poll);
    });
    panel().on_review([](slint::SharedString displayed) {
        if (!panel().get_open() || running || !panel().get_offered()) return;
        auto url = review.take(plain(displayed));
        close();
        if (url.empty() || ui().global<Core>().get_add().visible) return;
        auto &actions = ui().global<Act>();
        actions.invoke_showAddDialog(true);
        actions.invoke_setUrl(slint::SharedString(url));
    });
}
}
