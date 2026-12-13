// Settings.kt
// 覚えておく設定: いまの表示、モニタをつないだら自動で始めるか。
package elf.monitor

import android.content.Context

object Settings {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun faceIndex(ctx: Context): Int = prefs(ctx).getInt("face", 0)
    fun setFaceIndex(ctx: Context, i: Int) = prefs(ctx).edit().putInt("face", i).apply()

    fun autoStart(ctx: Context): Boolean = prefs(ctx).getBoolean("autoStart", true)
    fun setAutoStart(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("autoStart", on).apply()
}
