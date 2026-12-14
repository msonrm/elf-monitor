// Settings.kt
// 覚えておく設定: いまの表示、モニタをつないだら自動で始めるか。
package elf.monitor

import android.content.Context

object Settings {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun faceIndex(ctx: Context): Int = prefs(ctx).getInt("face", 0)
    fun setFaceIndex(ctx: Context, i: Int) = prefs(ctx).edit().putInt("face", i).apply()

    /** 左右反転(モニタのスイッチが Mirror のとき、絵が裏返しに映るのを打ち消す) */
    fun mirror(ctx: Context): Boolean = prefs(ctx).getBoolean("mirror", false)
    fun setMirror(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("mirror", on).apply()

    /** 自撮りのセルフタイマー(シャッターを押してから 3 秒後に撮る) */
    fun selfTimer(ctx: Context): Boolean = prefs(ctx).getBoolean("selfTimer", false)
    fun setSelfTimer(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("selfTimer", on).apply()

    fun autoStart(ctx: Context): Boolean = prefs(ctx).getBoolean("autoStart", true)
    fun setAutoStart(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("autoStart", on).apply()
}
