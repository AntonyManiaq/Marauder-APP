/* Stand-in for Android's libaaudio.so on Linux, for the automated checks of src/aaudio.rs.
 * Built against the real <aaudio/AAudio.h> of the NDK when it is there (so the signatures are the real ones).
 *
 *   FAKEAA_DIR      folder for the results: log.txt (one line per call that matters), out-N.wav (what output stream N got)
 *   FAKEAA_BURST    frames per burst (default 96)
 *   FAKEAA_SHARED   1 = exclusive access is not granted
 *   file $FAKEAA_DIR/disconnect with a number: when the number grows, every running stream reports "disconnected"
 *   file $FAKEAA_DIR/gone-ID: device ID cannot be opened any more (unplugged)
 * Input streams deliver a 440 Hz sine at 0.25. */
#define _GNU_SOURCE
#include <stdarg.h>
#include <math.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#if defined(__has_include) && __has_include(<aaudio/AAudio.h>)
#define __INTRODUCED_IN(x)
#define __DEPRECATED_IN(x)
#ifndef __clang__
#define _Nonnull
#define _Nullable
#endif
#define FAKE_REAL_HEADER 1
#include <aaudio/AAudio.h>
#else
#define FAKE_REAL_HEADER 0
typedef struct AAudioStreamStruct AAudioStream;
typedef struct AAudioStreamBuilderStruct AAudioStreamBuilder;
typedef int32_t aaudio_result_t;
typedef int32_t aaudio_data_callback_result_t;
typedef aaudio_data_callback_result_t (*AAudioStream_dataCallback)(AAudioStream *, void *, void *, int32_t);
typedef void (*AAudioStream_errorCallback)(AAudioStream *, void *, aaudio_result_t);
#endif

struct AAudioStreamBuilderStruct {
    int32_t device, rate, channels, format, sharing, direction, perf, cbFrames, usage, content, preset;
    AAudioStream_dataCallback cb; AAudioStream_errorCallback ecb; void *user, *euser;
};
struct AAudioStreamStruct {
    struct AAudioStreamBuilderStruct b;
    pthread_t th; volatile int run; int started, index, burst, buffer, gen; FILE *wav; long frames; double phase;
};
static int counter;
static pthread_mutex_t mu = PTHREAD_MUTEX_INITIALIZER;
static const char *dir(void) { const char *d = getenv("FAKEAA_DIR"); return d ? d : "/tmp"; }
static void logf_(const char *fmt, ...) {
    char p[512]; snprintf(p, sizeof p, "%s/log.txt", dir());
    pthread_mutex_lock(&mu);
    FILE *f = fopen(p, "a");
    if (f) { va_list a; va_start(a, fmt); vfprintf(f, fmt, a); va_end(a); fputc('\n', f); fclose(f); }
    pthread_mutex_unlock(&mu);
}
static int gen(void) { char p[512]; int v = 0; snprintf(p, sizeof p, "%s/disconnect", dir()); FILE *f = fopen(p, "r"); if (f) { if (fscanf(f, "%d", &v) != 1) v = 0; fclose(f); } return v; }

aaudio_result_t AAudio_createStreamBuilder(AAudioStreamBuilder **b) { *b = calloc(1, sizeof **b); (*b)->format = 1; (*b)->sharing = 1; (*b)->perf = 10; (*b)->channels = 2; return 0; }
void AAudioStreamBuilder_setDeviceId(AAudioStreamBuilder *b, int32_t v) { b->device = v; }
void AAudioStreamBuilder_setSampleRate(AAudioStreamBuilder *b, int32_t v) { b->rate = v; }
void AAudioStreamBuilder_setChannelCount(AAudioStreamBuilder *b, int32_t v) { b->channels = v; }
void AAudioStreamBuilder_setFormat(AAudioStreamBuilder *b, int32_t v) { b->format = v; }
void AAudioStreamBuilder_setSharingMode(AAudioStreamBuilder *b, int32_t v) { b->sharing = v; }
void AAudioStreamBuilder_setDirection(AAudioStreamBuilder *b, int32_t v) { b->direction = v; }
void AAudioStreamBuilder_setPerformanceMode(AAudioStreamBuilder *b, int32_t v) { b->perf = v; }
void AAudioStreamBuilder_setFramesPerDataCallback(AAudioStreamBuilder *b, int32_t v) { b->cbFrames = v; }
void AAudioStreamBuilder_setUsage(AAudioStreamBuilder *b, int32_t v) { b->usage = v; }
void AAudioStreamBuilder_setContentType(AAudioStreamBuilder *b, int32_t v) { b->content = v; }
void AAudioStreamBuilder_setInputPreset(AAudioStreamBuilder *b, int32_t v) { b->preset = v; }
void AAudioStreamBuilder_setDataCallback(AAudioStreamBuilder *b, AAudioStream_dataCallback cb, void *user) { b->cb = cb; b->user = user; }
void AAudioStreamBuilder_setErrorCallback(AAudioStreamBuilder *b, AAudioStream_errorCallback cb, void *user) { b->ecb = cb; b->euser = user; }
aaudio_result_t AAudioStreamBuilder_delete(AAudioStreamBuilder *b) { free(b); return 0; }

aaudio_result_t AAudioStreamBuilder_openStream(AAudioStreamBuilder *b, AAudioStream **out) {
    char p[512]; snprintf(p, sizeof p, "%s/gone-%d", dir(), b->device);
    if (b->device != 0 && access(p, F_OK) == 0) { logf_("open dev=%d -> unavailable", b->device); return -889; }
    if (b->format != 2 || b->channels < 1 || b->channels > 32 || !b->cb) { logf_("open -> bad arguments (format %d, channels %d)", b->format, b->channels); return -898; }
    AAudioStream *s = calloc(1, sizeof *s);
    s->b = *b;
    if (s->b.rate <= 0) s->b.rate = 48000;
    if (getenv("FAKEAA_SHARED")) s->b.sharing = 1;
    s->burst = getenv("FAKEAA_BURST") ? atoi(getenv("FAKEAA_BURST")) : 96;
    s->buffer = s->burst * 8;
    s->gen = gen();
    pthread_mutex_lock(&mu); s->index = counter++; pthread_mutex_unlock(&mu);
    logf_("open stream=%d dir=%c dev=%d rate=%d ch=%d fmt=%d perf=%d sharing=%d usage=%d content=%d preset=%d cbframes=%d", s->index, s->b.direction ? 'i' : 'o', s->b.device, s->b.rate, s->b.channels,
        s->b.format, s->b.perf, s->b.sharing, s->b.usage, s->b.content, s->b.preset, s->b.cbFrames);
    *out = s;
    return 0;
}

static void wav_head(FILE *f, int ch, int sr, long frames) {
    uint32_t n = (uint32_t)(frames * ch * 2), v; uint16_t w;
    fseek(f, 0, SEEK_SET); fwrite("RIFF", 1, 4, f); v = 36 + n; fwrite(&v, 4, 1, f); fwrite("WAVEfmt ", 1, 8, f); v = 16; fwrite(&v, 4, 1, f);
    w = 1; fwrite(&w, 2, 1, f); w = (uint16_t)ch; fwrite(&w, 2, 1, f); v = (uint32_t)sr; fwrite(&v, 4, 1, f); v = (uint32_t)(sr * ch * 2); fwrite(&v, 4, 1, f);
    w = (uint16_t)(ch * 2); fwrite(&w, 2, 1, f); w = 16; fwrite(&w, 2, 1, f); fwrite("data", 1, 4, f); fwrite(&n, 4, 1, f);
}
static void *run(void *arg) {
    AAudioStream *s = arg;
    int ch = s->b.channels, n = s->b.cbFrames > 0 ? s->b.cbFrames : s->burst, tick = 0;
    float *buf = calloc((size_t)n * ch, sizeof(float)); int16_t *pcm = calloc((size_t)n * ch, 2);
    struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t);
    while (s->run) {
        if (s->b.direction) {
            for (int i = 0; i < n; i++) { float v = 0.25f * (float)sin(s->phase); s->phase += 2 * M_PI * 440.0 / s->b.rate; for (int c = 0; c < ch; c++) buf[i * ch + c] = v; }
        } else memset(buf, 0, (size_t)n * ch * sizeof(float));
        s->b.cb(s, s->b.user, buf, n);
        if (!s->b.direction && s->wav) {
            for (int i = 0; i < n * ch; i++) { float v = buf[i] > 1 ? 1 : buf[i] < -1 ? -1 : buf[i]; pcm[i] = (int16_t)lrintf(v * 32767); }
            fwrite(pcm, 2, (size_t)n * ch, s->wav); s->frames += n;
        }
        long ns = (long)(1e9 * n / s->b.rate);
        t.tv_nsec += ns; while (t.tv_nsec >= 1000000000L) { t.tv_nsec -= 1000000000L; t.tv_sec++; }
        clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &t, NULL);
        if (++tick % 16 == 0 && gen() > s->gen) {          /* the device went away: one error report, no more data */
            logf_("disconnect stream=%d", s->index);
            if (s->b.ecb) s->b.ecb(s, s->b.euser, -899);
            break;
        }
    }
    free(buf); free(pcm);
    return NULL;
}
aaudio_result_t AAudioStream_requestStart(AAudioStream *s) {
    if (s->started) return 0;
    if (!s->b.direction && !s->wav) { char p[512]; snprintf(p, sizeof p, "%s/out-%d.wav", dir(), s->index); s->wav = fopen(p, "wb"); if (s->wav) wav_head(s->wav, s->b.channels, s->b.rate, 0); }
    s->run = 1; s->started = 1;
    pthread_create(&s->th, NULL, run, s);
    logf_("start stream=%d", s->index);
    return 0;
}
aaudio_result_t AAudioStream_requestStop(AAudioStream *s) {
    if (!s->started) return 0;
    s->run = 0; pthread_join(s->th, NULL); s->started = 0;
    logf_("stop stream=%d", s->index);
    return 0;
}
aaudio_result_t AAudioStream_close(AAudioStream *s) {
    AAudioStream_requestStop(s);
    if (s->wav) { wav_head(s->wav, s->b.channels, s->b.rate, s->frames); fclose(s->wav); s->wav = NULL; }
    logf_("close stream=%d frames=%ld", s->index, s->frames);
    return 0;                                       /* the memory is left alone: a late call must not crash the check */
}
int32_t AAudioStream_getSampleRate(AAudioStream *s) { return s->b.rate; }
int32_t AAudioStream_getFramesPerBurst(AAudioStream *s) { return s->burst; }
int32_t AAudioStream_getBufferSizeInFrames(AAudioStream *s) { return s->buffer; }
aaudio_result_t AAudioStream_setBufferSizeInFrames(AAudioStream *s, int32_t n) { if (n < s->burst) n = s->burst; s->buffer = n; logf_("buffer stream=%d frames=%d", s->index, n); return n; }
int32_t AAudioStream_getXRunCount(AAudioStream *s) { (void)s; return 0; }
int32_t AAudioStream_getSharingMode(AAudioStream *s) { return s->b.sharing; }
int32_t AAudioStream_getPerformanceMode(AAudioStream *s) { return s->b.perf; }
const char *AAudio_convertResultToText(aaudio_result_t r) { return r == -889 ? "AAUDIO_ERROR_UNAVAILABLE" : r == -899 ? "AAUDIO_ERROR_DISCONNECTED" : r == -898 ? "AAUDIO_ERROR_ILLEGAL_ARGUMENT" : "AAUDIO_ERROR"; }
int fake_real_header(void) { return FAKE_REAL_HEADER; }
