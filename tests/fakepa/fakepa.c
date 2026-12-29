/* Test double of PortAudio for the host tests of DJM800 (Linux). It is compiled against the REAL portaudio.h / pa_asio.h,
   so the structure layouts and the function signatures the Rust code assumes are checked against the real interface.
   Devices: 0 "FAKE ASIO Interface" (ASIO, 6 in / 6 out), 1 "FAKE DirectSound A" (2/2, 44.1 kHz), 2 "FAKE DirectSound B" (2/2, its clock runs
   0.3 % fast), 3 "FAKE MME Speakers" (0/2), 4 "FAKE DirectSound Mic" (2/0, clock 0.2 % slow).
   Every stream runs a thread that calls the callback in real time. What a device "plays" goes to $FAKEPA_DIR/out-<device>.wav.
   Inputs carry a gated sine (0.1 s on, 0.4 s off; 440 Hz on channels 1-2, 660 Hz on the others), so a pass-through delay can be measured.

   FAKEPA_MODE=mac: the library pretends to be PortAudio on macOS - one host API "Core Audio" (compiled against the REAL
   pa_mac_core.h). Devices: 0 "FAKE MacBook Microphone" (1 in), 1 "FAKE MacBook Speakers" (2 out, the default output),
   2 "FAKE USB Interface" (4 in / 4 out, named channels, 44.1 kHz by default), 3 "FAKE Second Card" (2/2, clock 0.3 % fast).
   Any number of streams can be open at once. Every Pa_OpenStream call is written to $FAKEPA_DIR/mac-open.log together with
   the Core Audio flags it carried; while the file $FAKEPA_DIR/refuse-pro exists, a stream that asks for the right to change
   the device (paMacCoreChangeDeviceParameters) is refused. */
#define _GNU_SOURCE
#include "portaudio.h"
#include "pa_asio.h"
#include "pa_mac_core.h"
#include <unistd.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>
#include <time.h>
#include <stdint.h>

#define NDEV 5
static const PaHostApiInfo win_apis[3] = {
    {1, paASIO, "ASIO", 1, 0, 0},
    {1, paDirectSound, "Windows DirectSound", 3, 4, 1},
    {1, paMME, "MME", 1, paNoDevice, 3},
};
static const PaDeviceInfo win_devs[NDEV] = {
    {2, "FAKE ASIO Interface", 0, 6, 6, 0.005, 0.005, 0.02, 0.02, 48000.0},
    {2, "FAKE DirectSound A", 1, 2, 2, 0.03, 0.03, 0.1, 0.1, 44100.0},
    {2, "FAKE DirectSound B", 1, 2, 2, 0.03, 0.03, 0.1, 0.1, 44100.0},
    {2, "FAKE MME Speakers", 2, 0, 2, 0.09, 0.09, 0.2, 0.2, 44100.0},
    {2, "FAKE DirectSound Mic", 1, 2, 0, 0.03, 0.03, 0.1, 0.1, 48000.0},
};
static const double win_clockf[NDEV] = {1.0, 1.0, 1.003, 1.0, 0.998};
static const PaHostApiInfo mac_apis[1] = {{1, paCoreAudio, "Core Audio", 4, 0, 1}};
static const PaDeviceInfo mac_devs[4] = {
    {2, "FAKE MacBook Microphone", 0, 1, 0, 0.004, 0.0, 0.014, 0.0, 48000.0},
    {2, "FAKE MacBook Speakers", 0, 0, 2, 0.0, 0.008, 0.0, 0.018, 48000.0},
    {2, "FAKE USB Interface", 0, 4, 4, 0.003, 0.003, 0.012, 0.012, 44100.0},
    {2, "FAKE Second Card", 0, 2, 2, 0.005, 0.005, 0.015, 0.015, 48000.0},
};
static const double mac_clockf[4] = {1.0, 1.0, 1.0, 1.003};
static const PaHostApiInfo *apis = win_apis; static const PaDeviceInfo *devs = win_devs; static const double *clockf = win_clockf;
static int napi = 3, ndev = NDEV, mac = 0;
static int inited = 0, busy[NDEV];

typedef struct {
    int dev, in_ch, out_ch; double sr; unsigned long block; PaStreamCallback *cb; void *user;
    pthread_t th; volatile int run; int started; FILE *f; uint32_t frames; PaStreamInfo info;
} St;

static const char *dir(void) { const char *d = getenv("FAKEPA_DIR"); return d ? d : "/tmp"; }
static void wav_header(FILE *f, int ch, int sr, uint32_t frames) {
    uint32_t data = frames * ch * 2, v; uint16_t s;
    fseek(f, 0, SEEK_SET); fwrite("RIFF", 1, 4, f); v = 36 + data; fwrite(&v, 4, 1, f); fwrite("WAVEfmt ", 1, 8, f); v = 16; fwrite(&v, 4, 1, f);
    s = 1; fwrite(&s, 2, 1, f); s = ch; fwrite(&s, 2, 1, f); v = sr; fwrite(&v, 4, 1, f); v = sr * ch * 2; fwrite(&v, 4, 1, f); s = ch * 2; fwrite(&s, 2, 1, f); s = 16; fwrite(&s, 2, 1, f);
    fwrite("data", 1, 4, f); fwrite(&data, 4, 1, f);
}
static double now(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + t.tv_nsec * 1e-9; }

static void *run(void *p) {
    St *s = (St *)p; unsigned long n = s->block; double per = n / (s->sr * clockf[s->dev]), t0 = now(); uint64_t k = 0, fr = 0;
    float *in = calloc(n * (s->in_ch ? s->in_ch : 1), sizeof(float)), *out = calloc(n * (s->out_ch ? s->out_ch : 1), sizeof(float));
    int16_t *pcm = malloc(n * (s->out_ch ? s->out_ch : 1) * 2); PaStreamCallbackTimeInfo ti;
    while (s->run) {
        double due = t0 + k * per, t = now();
        if (t < due) { struct timespec ts = {0, (long)((due - t < 0.02 ? due - t : 0.02) * 1e9)}; nanosleep(&ts, NULL); continue; }
        if (t - due > 0.5) { k = (uint64_t)((t - t0) / per); }
        for (unsigned long i = 0; i < n; i++) {
            double tt = (double)(fr + i) / s->sr, ph = fmod(tt, 0.5); int on = ph < 0.1;
            for (int c = 0; c < s->in_ch; c++) in[i * s->in_ch + c] = on ? (float)(0.25 * sin(2 * M_PI * (c < 2 ? 440.0 : 660.0) * ph)) : 0.0f;
        }
        memset(out, 0, n * (s->out_ch ? s->out_ch : 1) * sizeof(float));
        ti.inputBufferAdcTime = t - s->info.inputLatency; ti.currentTime = t; ti.outputBufferDacTime = t + s->info.outputLatency;
        int r = s->cb(s->in_ch ? in : NULL, s->out_ch ? out : NULL, n, &ti, 0, s->user);
        if (s->f && s->out_ch) {
            for (unsigned long i = 0; i < n * s->out_ch; i++) { float v = out[i]; if (v > 1) v = 1; if (v < -1) v = -1; pcm[i] = (int16_t)lrintf(v * 32767.0f); }
            fwrite(pcm, 2, n * s->out_ch, s->f); s->frames += n;
        }
        fr += n; k++;
        if (r != paContinue) break;
    }
    free(in); free(out); free(pcm); return NULL;
}

PaError Pa_Initialize(void) {
    const char *m = getenv("FAKEPA_MODE");
    if (m && !strcmp(m, "mac")) { mac = 1; apis = mac_apis; devs = mac_devs; clockf = mac_clockf; napi = 1; ndev = 4; }
    inited++; return paNoError;
}
PaError Pa_Terminate(void) { if (inited > 0) inited--; return paNoError; }
const char *Pa_GetVersionText(void) { return "PortAudio V19.7.0-devel (FAKE test double)"; }
const char *Pa_GetErrorText(PaError e) {
    switch (e) { case paNoError: return "Success"; case paInvalidSampleRate: return "Invalid sample rate"; case paInvalidChannelCount: return "Invalid number of channels";
        case paDeviceUnavailable: return "Device unavailable"; case paInvalidDevice: return "Invalid device"; default: return "Fake PortAudio error"; }
}
PaHostApiIndex Pa_GetHostApiCount(void) { return napi; }
const PaHostApiInfo *Pa_GetHostApiInfo(PaHostApiIndex i) { return (i >= 0 && i < napi) ? &apis[i] : NULL; }
PaDeviceIndex Pa_GetDeviceCount(void) { return ndev; }
const PaDeviceInfo *Pa_GetDeviceInfo(PaDeviceIndex i) { return (i >= 0 && i < ndev) ? &devs[i] : NULL; }
static int rate_ok(int dev, double sr) { if (dev == 0 || mac) return sr == 44100 || sr == 48000 || sr == 96000; return sr == 44100 || sr == 48000; }
static PaError chk(const PaStreamParameters *ip, const PaStreamParameters *op, double sr) {
    if (ip) { if (ip->device < 0 || ip->device >= ndev) return paInvalidDevice; if (ip->channelCount < 1 || ip->channelCount > devs[ip->device].maxInputChannels) return paInvalidChannelCount; if (!rate_ok(ip->device, sr)) return paInvalidSampleRate; if (ip->sampleFormat != paFloat32) return paSampleFormatNotSupported; }
    if (op) { if (op->device < 0 || op->device >= ndev) return paInvalidDevice; if (op->channelCount < 1 || op->channelCount > devs[op->device].maxOutputChannels) return paInvalidChannelCount; if (!rate_ok(op->device, sr)) return paInvalidSampleRate; if (op->sampleFormat != paFloat32) return paSampleFormatNotSupported; }
    if (ip && op && ip->device != op->device) return paBadIODeviceCombination;
    if (!ip && !op) return paInvalidDevice;
    return paNoError;
}
PaError Pa_IsFormatSupported(const PaStreamParameters *ip, const PaStreamParameters *op, double sr) { return chk(ip, op, sr); }
PaError Pa_OpenStream(PaStream **stream, const PaStreamParameters *ip, const PaStreamParameters *op, double sr, unsigned long frames, PaStreamFlags flags, PaStreamCallback *cb, void *user) {
    PaError e = chk(ip, op, sr); if (e) return e; if (!cb) return paNullCallback;
    int dev = ip ? ip->device : op->device; (void)flags;
    if (mac) {
        /* the host-specific part must be a well-formed PaMacCoreStreamInfo (what the real library checks), or absent */
        unsigned long fl = 0; int has = 0; char p[512]; FILE *lg;
        const PaStreamParameters *pp[2] = {ip, op};
        for (int k = 0; k < 2; k++) if (pp[k] && pp[k]->hostApiSpecificStreamInfo) {
            const PaMacCoreStreamInfo *h = (const PaMacCoreStreamInfo *)pp[k]->hostApiSpecificStreamInfo;
            if (h->size != sizeof(PaMacCoreStreamInfo) || h->hostApiType != paCoreAudio || h->version != 0x01 || h->channelMap != NULL || h->channelMapSize != 0) return paIncompatibleHostApiSpecificStreamInfo;
            fl |= h->flags; has = 1;
        }
        snprintf(p, sizeof p, "%s/refuse-pro", dir());
        int refuse = (fl & paMacCoreChangeDeviceParameters) && access(p, F_OK) == 0;
        snprintf(p, sizeof p, "%s/mac-open.log", dir());
        if ((lg = fopen(p, "a"))) { fprintf(lg, "dev=%d in=%d out=%d sr=%.0f frames=%lu info=%d flags=%lu %s\n", dev, ip ? ip->channelCount : 0, op ? op->channelCount : 0, sr, frames, has, fl, refuse ? "REFUSED" : "ok"); fclose(lg); }
        if (refuse) return paUnanticipatedHostError;
    }
    if (!mac && dev == 0 && busy[0]) return paDeviceUnavailable;   /* an ASIO driver can be opened once */
    St *s = calloc(1, sizeof(St)); s->dev = dev; s->in_ch = ip ? ip->channelCount : 0; s->out_ch = op ? op->channelCount : 0; s->sr = sr; s->cb = cb; s->user = user;
    double lat = op ? op->suggestedLatency : ip->suggestedLatency;
    s->block = frames ? frames : (dev == 0 && !mac ? 256 : mac ? 512 : (unsigned long)(sr * (lat > 0.004 ? lat : 0.01) / 2));
    if (s->block < 16) s->block = 16;
    s->info.structVersion = 1; s->info.sampleRate = sr; s->info.inputLatency = ip ? (double)s->block / sr + 0.001 : 0; s->info.outputLatency = op ? (double)s->block / sr + 0.002 : 0;
    busy[dev]++; *stream = s; return paNoError;
}
PaError Pa_StartStream(PaStream *st) {
    St *s = (St *)st; if (s->started) return paStreamIsNotStopped;
    if (s->out_ch) { char p[512]; snprintf(p, sizeof p, "%s/out-%d.wav", dir(), s->dev); s->f = fopen(p, "wb"); if (s->f) { s->frames = 0; wav_header(s->f, s->out_ch, (int)s->sr, 0); } }
    s->run = 1; s->started = 1; pthread_create(&s->th, NULL, run, s); return paNoError;
}
PaError Pa_StopStream(PaStream *st) {
    St *s = (St *)st; if (!s->started) return paNoError; s->run = 0; pthread_join(s->th, NULL); s->started = 0;
    if (s->f) { wav_header(s->f, s->out_ch, (int)s->sr, s->frames); fclose(s->f); s->f = NULL; } return paNoError;
}
PaError Pa_CloseStream(PaStream *st) { St *s = (St *)st; Pa_StopStream(st); busy[s->dev]--; free(s); return paNoError; }
const PaStreamInfo *Pa_GetStreamInfo(PaStream *st) { return &((St *)st)->info; }
PaError PaAsio_GetAvailableBufferSizes(PaDeviceIndex d, long *mn, long *mx, long *pref, long *gran) { if (d != 0) return paInvalidDevice; *mn = 64; *mx = 2048; *pref = 256; *gran = -1; return paNoError; }
PaError PaAsio_ShowControlPanel(PaDeviceIndex d, void *sys) { (void)sys; if (d != 0) return paInvalidDevice; char p[512]; snprintf(p, sizeof p, "%s/panel-opened", dir()); FILE *f = fopen(p, "w"); if (f) { fputs("1\n", f); fclose(f); } return paNoError; }
static char nm[64];
PaError PaAsio_GetInputChannelName(PaDeviceIndex d, int c, const char **name) { if (d != 0) return paInvalidDevice; snprintf(nm, sizeof nm, "Line In %d", c + 1); *name = nm; return paNoError; }
PaError PaAsio_GetOutputChannelName(PaDeviceIndex d, int c, const char **name) { if (d != 0) return paInvalidDevice; snprintf(nm, sizeof nm, "Line Out %d", c + 1); *name = nm; return paNoError; }

/* ---- Core Audio part (pa_mac_core.h) */
void PaMacCore_SetupStreamInfo(PaMacCoreStreamInfo *data, unsigned long flags) {
    memset(data, 0, sizeof *data); data->size = sizeof(PaMacCoreStreamInfo); data->hostApiType = paCoreAudio; data->version = 0x01; data->flags = flags;
}
const char *PaMacCore_GetChannelName(int device, int channelIndex, bool input) {
    static char cn[96];
    if (!mac || device < 0 || device >= ndev) return NULL;
    if (device == 2) snprintf(cn, sizeof cn, input ? "Line In %d" : (channelIndex < 2 ? "Main %d" : "Phones %d"), input || channelIndex < 2 ? channelIndex + 1 : channelIndex - 1);
    else snprintf(cn, sizeof cn, "%s: %d", devs[device].name, channelIndex + 1);     /* what the real library makes up when the driver gives no name */
    return cn;
}
PaError PaMacCore_GetBufferSizeRange(PaDeviceIndex device, long *mn, long *mx) {
    if (!mac || device < 0 || device >= ndev) return paInvalidDevice;
    *mn = 32; *mx = 2048; return paNoError;
}
