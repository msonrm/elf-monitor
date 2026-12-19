// GameCore.kt
// fake-08(.p8 のゲームを動かすエンジン、C++)の呼び口。nativeCartHeader のほかは、Game のスレッドからだけ呼ぶ。
package elf.monitor

object GameCore {
    const val W = 128
    const val H = 128
    const val SAMPLE_RATE = 22050
    const val MAX_AUDIO_FRAMES = 2048

    // ボタン(PICO-8 の btn() の番号と同じ並び)
    const val LEFT = 1 shl 0
    const val RIGHT = 1 shl 1
    const val UP = 1 shl 2
    const val DOWN = 1 shl 3
    const val O = 1 shl 4
    const val X = 1 shl 5
    const val PAUSE = 1 shl 6

    init { System.loadLibrary("elfcore") }

    external fun nativeInit(dataDir: String)
    external fun nativeLoad(path: String)
    external fun nativeRun(buttons: Int, frame: IntArray, audio: ShortArray): Int
    external fun nativeTargetFps(): Int
    /** カートが終わったら、エラーの文(なければ空)を 1 回だけ返す。終わっていなければ null */
    external fun nativeTakeExit(): String?
    /** カートの名前の行(先頭のコメント 2 行まで、改行区切り)。どのスレッドから呼んでもよい */
    external fun nativeCartHeader(path: String): String
}
