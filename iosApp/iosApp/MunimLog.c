#include "MunimBridge.h"
#include <stdarg.h>
#include <stdio.h>
extern void av_log_set_callback(void (*callback)(void *, int, const char *, va_list));
extern void av_log_default_callback(void *, int, const char *, va_list);
extern int av_log_get_level(void);
/* These stock ffmpeg_opt.c globals default to zero. The pinned embedded core's
 * hook resets counters, but not the timestamp options. The app runs multiple
 * commands in one process, so reinitialize them under the Swift execution lock. */
extern int copy_ts;
extern int start_at_zero;
static FJMunimLog current_log;
static void *current_context;
static void forward_log(void *avcl, int level, const char *format, va_list args) {
    (void)avcl;
    if (!current_log || level > av_log_get_level()) return;
    char line[8192];
    if (vsnprintf(line, sizeof(line), format, args) > 0) current_log(current_context, line);
}
void fj_munim_prepare_log(FJMunimLog log, void *context) {
    copy_ts = 0;
    start_at_zero = 0;
    current_log = log;
    current_context = context;
    av_log_set_callback(forward_log);
}
void fj_munim_clear_log(void) {
    av_log_set_callback(av_log_default_callback);
    current_log = NULL;
    current_context = NULL;
}
