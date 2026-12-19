// elfcore_jni.cpp
// Kotlin の GameCore から elfcore を呼ぶためのつなぎ。
#include <jni.h>
#include "elfcore.h"

static int16_t s_audio[elfcore::kMaxAudioFrames * 2];

/** ASCII 以外を落としてから Java の文字列にする(NewStringUTF は正しくない UTF-8 で落ちることがある) */
static jstring utf(JNIEnv* env, const std::string& s) {
    std::string a;
    for (char c : s) {
        unsigned char u = static_cast<unsigned char>(c);
        if (u == '\n' || (u >= 0x20 && u < 0x7f)) a += c;
    }
    return env->NewStringUTF(a.c_str());
}

extern "C" {

JNIEXPORT void JNICALL Java_elf_monitor_GameCore_nativeInit(JNIEnv* env, jobject, jstring dataDir) {
    const char* dir = env->GetStringUTFChars(dataDir, nullptr);
    elfcore::init(dir);
    env->ReleaseStringUTFChars(dataDir, dir);
}

JNIEXPORT void JNICALL Java_elf_monitor_GameCore_nativeLoad(JNIEnv* env, jobject, jstring path) {
    const char* p = env->GetStringUTFChars(path, nullptr);
    elfcore::load(p);
    env->ReleaseStringUTFChars(path, p);
}

/** 1/60 秒ぶん進め、絵を frame(128*128)に、音を audio(ステレオ)に写す。戻り値は音のフレーム数 */
JNIEXPORT jint JNICALL Java_elf_monitor_GameCore_nativeRun(JNIEnv* env, jobject, jint buttons,
                                                          jintArray frame, jshortArray audio) {
    elfcore::run(static_cast<uint32_t>(buttons));
    env->SetIntArrayRegion(frame, 0, elfcore::kWidth * elfcore::kHeight,
                           reinterpret_cast<const jint*>(elfcore::frame()));
    int n = elfcore::audio(s_audio);
    jsize room = env->GetArrayLength(audio) / 2;
    if (n > room) n = room;
    if (n > 0) env->SetShortArrayRegion(audio, 0, n * 2, s_audio);
    return n;
}

/** カートが終わったら、エラーの文(なければ空)を 1 回だけ返す。終わっていなければ null */
JNIEXPORT jstring JNICALL Java_elf_monitor_GameCore_nativeTakeExit(JNIEnv* env, jobject) {
    std::string msg;
    if (!elfcore::takeExit(&msg)) return nullptr;
    return utf(env, msg);
}

/** カートの名前の行(先頭のコメント 2 行まで、改行区切り) */
JNIEXPORT jstring JNICALL Java_elf_monitor_GameCore_nativeCartHeader(JNIEnv* env, jobject, jstring path) {
    const char* p = env->GetStringUTFChars(path, nullptr);
    std::string h = elfcore::cartHeader(p);
    env->ReleaseStringUTFChars(path, p);
    return utf(env, h);
}

JNIEXPORT jint JNICALL Java_elf_monitor_GameCore_nativeTargetFps(JNIEnv*, jobject) {
    return elfcore::targetFps();
}

}  // extern "C"
