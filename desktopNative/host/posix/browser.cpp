#include "app_host.h"
#include "browser_tool.h"
#include "process.h"
#include <memory>

namespace fjhost::browser_tool {
namespace {
auto &panel() { return ui().global<BrowserUi>(); }
auto &tr() { return ui().global<Tr>(); }
std::unique_ptr<Process> child;
slint::Timer timer;
fjbrowser::Review review;

bool verified() {
    return !core_call("browser.bytes.v1", "").empty() && protected_path() &&
           core_call("browser.verify.v1", program) == "verified";
}

void reset() {
    timer.stop();
    child.reset();
    review.clear();
    panel().set_busy(false);
    panel().set_offered(false);
    panel().set_address(slint::SharedString());
    panel().set_revision(panel().get_revision()+1);
}

void poll_child() {
    if (!child) return;
    if (!has_ui() || !panel().get_open()) {
        timer.stop();
        child.reset();
        review.clear();
        return;
    }
    std::string offer;
    if (child->running(offer)) {
        if (child->ready()) panel().set_message(slint::SharedString(review.locked_site()));
        return;
    }
    timer.stop();
    child.reset();
    fjbrowser::Channel response;
    response.ready = 1;
    response.reply.set(offer);
    auto url = review.finish(response, fjbrowser::Exit::offer);
    panel().set_busy(false);
    panel().set_offered(!url.empty());
    panel().set_address(slint::SharedString(url));
    panel().set_revision(panel().get_revision()+1);
    panel().set_message(url.empty() ? tr().get_playlistNotAvailable() : tr().get_sysDeviceModeLink());
}
}

void close() {
    if (!has_ui() || !panel().get_open()) return;
    reset();
    panel().set_open(false);
}

void wire() {
    if (core_call("browser.bytes.v1", "").empty()) return;
    panel().set_available(true);
    panel().on_show([] {
        if (panel().get_open() || ui().global<Core>().get_add().visible) return;
        if (!verified()) {
            panel().set_enabled(false);
            ui().global<Act>().invoke_settingClick(slint::SharedString("browserToolUnavailable"));
            return;
        }
        reset();
        panel().set_enabled(true);
        panel().set_message(tr().get_linkBrowserInApp());
        panel().set_open(true);
        const auto home = core_call("browser.home.v1", "");
        if (!home.empty()) panel().invoke_visit(slint::SharedString(home));
    });
    panel().on_close([] { close(); });
    panel().on_visit([](slint::SharedString input) {
        if (!panel().get_open() || !panel().get_enabled() || child || panel().get_offered()) return;
        auto url = plain(input);
        if (!review.begin(url) || !verified()) {
            panel().set_message(tr().get_extBlockedLabel());
            return;
        }
        auto next = std::make_unique<Process>();
        if (!next->launch(url)) {
            review.clear();
            panel().set_message(tr().get_playlistNotAvailable());
            return;
        }
        child = std::move(next);
        panel().set_busy(true);
        panel().set_address(input);
        panel().set_revision(panel().get_revision()+1);
        panel().set_message(tr().get_torrentDetailsLoading());
        timer.start(slint::TimerMode::Repeated, std::chrono::milliseconds(100), poll_child);
    });
    panel().on_review([](slint::SharedString displayed) {
        if (!panel().get_open() || child || !panel().get_offered()) return;
        auto url = review.take(plain(displayed));
        close();
        if (url.empty() || ui().global<Core>().get_add().visible) return;
        auto &actions = ui().global<Act>();
        actions.invoke_showAddDialog(true);
        actions.invoke_setUrl(slint::SharedString(url));
    });
}
}
