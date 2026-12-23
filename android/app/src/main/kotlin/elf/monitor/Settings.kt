// Settings.kt
// 覚えておく設定: いまの表示、モニタをつないだら自動で始めるか。
package elf.monitor

import android.content.Context

object Settings {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun faceIndex(ctx: Context): Int = prefs(ctx).getInt("face", 0)
    fun setFaceIndex(ctx: Context, i: Int) = prefs(ctx).edit().putInt("face", i).apply()

    /** 左右反転(モニタの絵が裏返しに映るとき、それを打ち消す)。スイッチの位置だけでは裏返しかどうか決まらない:
     *  映しているあいだに ON から Mirror へ動かすと裏返り、最初から Mirror で電源を入れたときは裏返らない */
    fun mirror(ctx: Context): Boolean = prefs(ctx).getBoolean("mirror", false)
    fun setMirror(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("mirror", on).apply()

    /** 自撮りのセルフタイマー(シャッターを押してから 3 秒後に撮る) */
    fun selfTimer(ctx: Context): Boolean = prefs(ctx).getBoolean("selfTimer", false)
    fun setSelfTimer(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("selfTimer", on).apply()

    /** ゲーム: 拡大のしかた(Game.Scale の番号)、音、最後に遊んだカート */
    fun gameScale(ctx: Context): Int = prefs(ctx).getInt("gameScale", 0)
    fun setGameScale(ctx: Context, i: Int) = prefs(ctx).edit().putInt("gameScale", i).apply()
    fun gameSound(ctx: Context): Boolean = prefs(ctx).getBoolean("gameSound", true)
    fun setGameSound(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("gameSound", on).apply()
    fun gameCart(ctx: Context): String? = prefs(ctx).getString("gameCart", null)
    fun setGameCart(ctx: Context, name: String) = prefs(ctx).edit().putString("gameCart", name).apply()

    fun autoStart(ctx: Context): Boolean = prefs(ctx).getBoolean("autoStart", true)
    fun setAutoStart(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("autoStart", on).apply()
}
