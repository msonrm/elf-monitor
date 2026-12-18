// elfcore_jni.cpp
// Kotlin の GameCore から elfcore を呼ぶためのつなぎ。
#include <jni.h>
#include "elfcore.h"

static int16_t s_audio[elfcore::kMaxAudioFrames * 2];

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

JNIEXPORT jint JNICALL Java_elf_monitor_GameCore_nativeTargetFps(JNIEnv*, jobject) {
    return elfcore::targetFps();
}

}  // extern "C"
