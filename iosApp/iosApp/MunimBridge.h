#include <stddef.h>
typedef void (*FJMunimLog)(void *, const char *);
typedef void (*FJMunimStats)(void *, double, double, double, double, double, double, double);
const char *munim_ffmpeg_version(void);
void munim_ffmpeg_set_callbacks(FJMunimLog log, FJMunimStats stats, void *context);
int munim_ffmpeg_execute_ctx(int argc, const char *const *argv, const char *stdout_path, void *context);
int munim_ffmpeg_probe_ctx(int argc, const char *const *argv, const char *output_path, void *context);
void fj_munim_prepare_log(FJMunimLog log, void *context);
void fj_munim_clear_log(void);
