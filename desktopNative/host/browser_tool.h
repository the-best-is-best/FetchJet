#pragma once

namespace fjhost::browser_tool {
#ifdef FJ_BROWSER_TOOL
void wire();
void close();
#else
inline void wire() {}
inline void close() {}
#endif
}
