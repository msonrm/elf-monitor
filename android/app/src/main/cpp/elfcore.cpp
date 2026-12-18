// elfcore.cpp
// libretro のフロントエンド(RetroArch の役)を最小限だけ受け持つ。
#include "elfcore.h"

#include <stdarg.h>
#include <stdio.h>
#include <string.h>
#include <string>

#include "libretro.h"
#include "vm.h"

#ifdef __ANDROID__
#include <android/log.h>
#endif

extern Vm* _vm;  // fake-08 の libretro.cpp にある

namespace elfcore {
namespace {

std::string g_dataDir;
std::string g_cartPath;
bool g_loaded = false;
uint32_t g_buttons = 0;
uint32_t g_frame[kWidth * kHeight];
int16_t g_audio[kMaxAudioFrames * 2];
int g_audioFrames = 0;

void logPrintf(enum retro_log_level level, const char* fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
#ifdef __ANDROID__
    int prio = level >= RETRO_LOG_ERROR ? ANDROID_LOG_ERROR
             : level >= RETRO_LOG_WARN ? ANDROID_LOG_WARN : ANDROID_LOG_INFO;
    __android_log_vprint(prio, "elfcore", fmt, ap);
#else
    if (level >= RETRO_LOG_WARN) vfprintf(stderr, fmt, ap);
#endif
    va_end(ap);
}

bool environment(unsigned cmd, void* data) {
    switch (cmd) {
    case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:
    case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:
        *static_cast<const char**>(data) = g_dataDir.c_str();
        return true;
    case RETRO_ENVIRONMENT_GET_LOG_INTERFACE:
        static_cast<retro_log_callback*>(data)->log = logPrintf;
        return true;
    case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT:
        return *static_cast<retro_pixel_format*>(data) == RETRO_PIXEL_FORMAT_RGB565;
    case RETRO_ENVIRONMENT_GET_INPUT_DEVICE_CAPABILITIES:
        *static_cast<uint64_t*>(data) = 1u << RETRO_DEVICE_JOYPAD;
        return true;
    case RETRO_ENVIRONMENT_SET_SUPPORT_NO_GAME:
    case RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS:
    case RETRO_ENVIRONMENT_SET_FRAME_TIME_CALLBACK:
        return true;
    default:
        // 設定(GET_VARIABLE など)は持たない。fake-08 は既定の値(等倍、切り取りなし)で動く
        return false;
    }
}

void video(const void* data, unsigned width, unsigned height, size_t pitch) {
    if (!data || width != kWidth || height != kHeight) return;
    for (unsigned y = 0; y < height; y++) {
        const uint16_t* src = reinterpret_cast<const uint16_t*>(static_cast<const uint8_t*>(data) + y * pitch);
        uint32_t* dst = g_frame + y * kWidth;
        for (unsigned x = 0; x < width; x++) {
            uint32_t c = src[x];
            uint32_t r = (c >> 11) & 0x1f, g = (c >> 5) & 0x3f, b = c & 0x1f;
            dst[x] = 0xff000000u | ((r << 3 | r >> 2) << 16) | ((g << 2 | g >> 4) << 8) | (b << 3 | b >> 2);
        }
    }
}

size_t audioBatch(const int16_t* data, size_t frames) {
    size_t room = kMaxAudioFrames - g_audioFrames;
    size_t n = frames < room ? frames : room;
    memcpy(g_audio + g_audioFrames * 2, data, n * 2 * sizeof(int16_t));
    g_audioFrames += static_cast<int>(n);
    return frames;
}

void audioSample(int16_t, int16_t) {}
void inputPoll() {}

int16_t inputState(unsigned port, unsigned device, unsigned, unsigned id) {
    if (port != 0 || device != RETRO_DEVICE_JOYPAD) return 0;
    switch (id) {
    case RETRO_DEVICE_ID_JOYPAD_LEFT:  return (g_buttons & kLeft) != 0;
    case RETRO_DEVICE_ID_JOYPAD_RIGHT: return (g_buttons & kRight) != 0;
    case RETRO_DEVICE_ID_JOYPAD_UP:    return (g_buttons & kUp) != 0;
    case RETRO_DEVICE_ID_JOYPAD_DOWN:  return (g_buttons & kDown) != 0;
    case RETRO_DEVICE_ID_JOYPAD_B:     return (g_buttons & kO) != 0;  // fake-08 では B が O
    case RETRO_DEVICE_ID_JOYPAD_A:     return (g_buttons & kX) != 0;  // A が X
    case RETRO_DEVICE_ID_JOYPAD_START: return (g_buttons & kPause) != 0;
    default: return 0;
    }
}

}  // namespace

void init(const char* dataDir) {
    g_dataDir = dataDir;
    if (!g_dataDir.empty() && g_dataDir.back() != '/') g_dataDir += '/';
    retro_set_environment(environment);
    retro_set_video_refresh(video);
    retro_set_audio_sample(audioSample);
    retro_set_audio_sample_batch(audioBatch);
    retro_set_input_poll(inputPoll);
    retro_set_input_state(inputState);
    retro_init();
    for (auto& p : g_frame) p = 0xff000000u;
}

void load(const char* path) {
    g_cartPath = path;  // retro_load_game は path を覚えずに使うので、ここで持っておく
    retro_game_info info{};
    info.path = g_cartPath.c_str();
    g_loaded = retro_load_game(&info);
}

bool loaded() { return g_loaded; }

void run(uint32_t buttons) {
    g_buttons = buttons;
    g_audioFrames = 0;
    retro_run();
}

const uint32_t* frame() { return g_frame; }

int audio(int16_t* out) {
    memcpy(out, g_audio, g_audioFrames * 2 * sizeof(int16_t));
    return g_audioFrames;
}

int targetFps() { return _vm ? _vm->getTargetFps() : 30; }

}  // namespace elfcore
