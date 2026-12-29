#include "../../desktopNative/host/win/browser/contract.h"
#include <cassert>
#include <iostream>

using namespace fjbrowser;
int main() {
    const std::string start = "https://public.example/page";
    const std::string file = "https://public.example/two.bin";
    Channel request;
    assert(!valid(request));
    request.window = 1;
    request.pid = 2;
    assert(request.request.set(start) && valid(request));
    assert(!request.request.set(std::string(capacity + 1, 'a')));
    for (int i = 0; i < 7; ++i) {
        auto bad = request;
        switch (i) {
            case 0: bad.version++; break;
            case 1: bad.signature++; break;
            case 2: bad.ready = 1; break;
            case 3: bad.stop = 1; break;
            case 4: bad.reply.length = 1; break;
            case 5: bad.request.length = UINT32_MAX; break;
            case 6: bad.request.bytes[15] = 0; break;
        }
        assert(!valid(bad));
    }
    assert(!expired(19999, false) && expired(20000, false));
    assert(!expired(20000, true) && expired(600000, true));
    Review flow;
    assert(!flow.begin("file:///tmp/x"));
    auto result = request;
    result.ready = 1;
    assert(result.reply.set(file));
    assert(flow.finish(result, Exit::offer).empty());
    for (auto code : {Exit::failure, Exit::no_runtime, static_cast<Exit>(99)}) {
        assert(flow.begin(start) && flow.finish(result, code).empty());
        assert(flow.take(file).empty());
    }
    for (int i = 0; i < 8; ++i) {
        auto bad = result;
        switch (i) {
            case 0: bad.ready = 0; break;
            case 1: bad.stop = 1; break;
            case 2: bad.version++; break;
            case 3: bad.reply.length = UINT32_MAX; break;
            case 4: bad.reply.set("https://public.example.evil/two.bin"); break;
            case 5: bad.reply.set(file + "?token=secret"); break;
            case 6: bad.reply.set(file + "#fragment"); break;
            case 7: bad.reply.bytes[10] = 0; break;
        }
        assert(flow.begin(start) && flow.finish(bad, Exit::offer).empty());
        assert(flow.take(file).empty());
    }
    assert(flow.begin(start));
    flow.clear();
    assert(flow.finish(result, Exit::offer).empty());
    assert(flow.begin(start) && flow.finish(result, Exit::offer) == file);
    assert(flow.take(start).empty() && flow.take(file).empty());
    assert(flow.begin(start) && flow.finish(result, Exit::offer) == file);
    flow.clear();
    assert(flow.take(file).empty());
    assert(flow.begin(start) && flow.finish(result, Exit::offer) == file);
    assert(flow.take(file) == file && flow.take(file).empty());
    std::cout << "PASS wire layout, malformed messages, timeouts, closed sessions, exact Add, retry\n";
}
