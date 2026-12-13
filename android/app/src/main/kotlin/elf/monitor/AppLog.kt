// AppLog.kt
// 画面と logcat の両方に出すログ。サービスと画面で共有する。
package elf.monitor

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AppLog {
    private const val TAG = "ElfMonitor"
    private const val MAX_LINES = 400
    private val lines = ArrayDeque<String>()
    private val main = Handler(Looper.getMainLooper())
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    /** 画面に出す一行の状態 */
    @Volatile var status: String = "待機中"
        private set

    /** 画面の更新(メインスレッドで呼ばれる) */
    var listener: (() -> Unit)? = null

    fun add(s: String) {
        Log.i(TAG, s)
        synchronized(lines) {
            lines.addLast("[${fmt.format(Date())}] $s")
            while (lines.size > MAX_LINES) lines.removeFirst()
        }
        notifyChanged()
    }

    fun setStatus(s: String) {
        status = s
        add("== $s")
    }

    fun text(): String = synchronized(lines) { lines.joinToString("\n") }

    private fun notifyChanged() = main.post { listener?.invoke() }
}
