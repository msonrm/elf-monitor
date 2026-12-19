// elfcore.cpp
// libretro のフロントエンド(RetroArch の役)を最小限だけ受け持つ。
#include "elfcore.h"

#include <stdarg.h>
#include <stdio.h>
#include <string.h>
#include <string>

#include "cart.h"
#include "libretro.h"
#include "vm.h"

#ifdef __ANDROID__
#include <android/log.h>
#endif

extern Vm* _vm;  // fake-08 の libretro.cpp にある

// Vm の Lua の状態(非公開のメンバー)を読むための決まった書き方。明示的な実体化ではアクセス指定が問われない
namespace {
template <typename Tag, typename Tag::type M>
struct Rob { friend typename Tag::type get(Tag) { return M; } };
struct VmLuaState { typedef lua_State* Vm::*type; friend type get(VmLuaState); };
template struct Rob<VmLuaState, &Vm::_luaState>;
}  // namespace

namespace elfcore {
namespace {

std::string g_dataDir;
std::string g_cartPath;
bool g_loaded = false;
uint32_t g_buttons = 0;
uint32_t g_frame[kWidth * kHeight];
int16_t g_audio[kMaxAudioFrames * 2];
int g_audioFrames = 0;
bool g_exited = false;        // カートが終わって、fake-08 のメニュー(BIOS)に移った
std::string g_exitMessage;
std::string g_lastPrint;      // printh で最後に出た文(実行中のエラーは、ここにだけ出る)

/** fake-08 自身のカート(メニューなど)か */
bool isBuiltinCart(const std::string& name) { return name.rfind("__FAKE08-", 0) == 0; }

/** printh の代わり。最後の文を覚える(fake-08 は実行中のエラーを printh で出してから、メニューに移る) */
int hookPrinth(lua_State* L) {
    if (lua_isstring(L, 1)) {
        g_lastPrint = lua_tostring(L, 1);
#ifdef __ANDROID__
        __android_log_print(ANDROID_LOG_INFO, "elfcore", "printh: %s", g_lastPrint.c_str());
#endif
    }
    return 0;
}

/** カートを読み込むたびに Lua の状態が作り直されるので、そのつど printh を差し替える */
void hookLua() {
    if (!_vm) return;
    lua_State* L = _vm->*get(VmLuaState());
    if (!L) return;
    lua_getglobal(L, "printh");
    bool hooked = lua_tocfunction(L, -1) == hookPrinth;
    lua_pop(L, 1);
    if (!hooked) lua_register(L, "printh", hookPrinth);
}

void checkExit() {
    if (!g_loaded || g_exited || !_vm) return;
    if (!isBuiltinCart(_vm->CurrentCartFilename())) return;
    std::string err = _vm->GetBiosError();
    if (err.empty() || err == "Error in cart execution") err = g_lastPrint.empty() ? err : g_lastPrint;
    const std::string loopPrefix = "Error in main loop: ";
    if (err.rfind(loopPrefix, 0) == 0) err = err.substr(loopPrefix.size());
    g_exitMessage = err;
    g_exited = true;
}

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
    g_exited = false;
    g_exitMessage.clear();
    g_lastPrint.clear();
    g_loaded = retro_load_game(&info);
}

bool loaded() { return g_loaded; }

void run(uint32_t buttons) {
    g_buttons = buttons;
    g_audioFrames = 0;
    if (g_exited) return;
    hookLua();
    retro_run();
    checkExit();
}

const uint32_t* frame() { return g_frame; }

int audio(int16_t* out) {
    memcpy(out, g_audio, g_audioFrames * 2 * sizeof(int16_t));
    return g_audioFrames;
}

int targetFps() { return _vm ? _vm->getTargetFps() : 30; }

bool takeExit(std::string* message) {
    if (!g_exited || !g_loaded) return false;
    *message = g_exitMessage;
    g_loaded = false;   // 次に load するまで、この知らせは 1 回だけ
    return true;
}

std::string cartHeader(const char* path) {
    std::string name(path);
    size_t slash = name.find_last_of('/');
    std::string dir = slash == std::string::npos ? "" : name.substr(0, slash);
    Cart cart(slash == std::string::npos ? name : name.substr(slash + 1), dir);
    if (!cart.LoadError.empty()) return "";
    // はじめの空でない行から、続くコメントの行を 2 行まで(中身のないものや #include は飛ばす)
    std::string out;
    int lines = 0;
    bool started = false;
    size_t pos = 0;
    const std::string& lua = cart.LuaString;
    while (pos < lua.size() && lines < 2) {
        size_t end = lua.find('\n', pos);
        if (end == std::string::npos) end = lua.size();
        std::string line = lua.substr(pos, end - pos);
        pos = end + 1;
        size_t a = line.find_first_not_of(" \t\r");
        if (a == std::string::npos) { if (started) break; continue; }
        if (line.compare(a, 2, "--") != 0) break;
        started = true;
        std::string text;
        for (char ch : line.substr(a + 2)) {
            unsigned char u = static_cast<unsigned char>(ch);
            if (u >= 0x20 && u < 0x7f) text += ch;   // PICO-8 独自の記号(0x80 から)は落とす
        }
        size_t b = text.find_first_not_of(" -=~*#[]");
        size_t e = text.find_last_not_of(" -=~*#[]");
        if (b == std::string::npos) continue;
        text = text.substr(b, e - b + 1);
        if (text.rfind("include", 0) == 0) continue;
        if (!out.empty()) out += '\n';
        out += text;
        lines++;
    }
    return out;
}

}  // namespace elfcore
