// Game.kt
// .p8 のゲーム(fake-08)を動かす。アプリ全体で 1 つ。
// 「ゲーム」の表示が描かれているあいだだけ、専用のスレッドで 1 秒に 60 回進める
// (描かれなくなって 1 秒たつと止まる。カートの中身は覚えたままなので、また描かれると続きから)。
// ゲームパッドの入力(操作画面が受け取る)と、一覧・遊んでいる途中の切り替えもここで受け持つ。
package elf.monitor

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.os.SystemClock
import java.io.File
import java.util.concurrent.locks.LockSupport

object Game {
    enum class Pad { LEFT, RIGHT, UP, DOWN, O, X, START, SELECT }

    /** 拡大のしかた。FIT = 2 倍にしてから 224 に縮める(全体が角丸の内側に入る)、DOUBLE = 2 倍(左右が 8px ずつ切れる) */
    enum class Scale(val label: String) { FIT("全体"), DOUBLE("2倍"), SINGLE("等倍") }

    private const val FRAME_NS = 1_000_000_000L / 60
    /** START をこれ以上押し続けたら、ゲームのメニュー(PICO-8 のポーズ)を開く */
    private const val LONG_PRESS_MS = 500L

    private lateinit var app: Context

    /** true: 遊んでいる途中、false: 一覧 */
    @Volatile var playing = false
        private set
    /** 読み込んだカート(一覧に戻っても覚えている) */
    @Volatile var current: File? = null
        private set
    @Volatile var carts: List<File> = emptyList()
        private set
    @Volatile var selected = 0
        private set
    @Volatile var scale = Scale.FIT
        private set
    /** 拡大のしかたを変えた時刻(しばらく名前を出す) */
    @Volatile var scaleChangedAt = 0L
        private set
    @Volatile var sound = true

    /** カートがエラーで止まったときの知らせ(一覧の上に出し、ボタンを押すと消える) */
    class Notice(val title: String, val message: String)
    @Volatile var notice: Notice? = null
        private set

    private val frameLock = Any()
    private val frame = IntArray(GameCore.W * GameCore.H)
    private var frameValid = false

    // 入力(操作画面のスレッドから書き、ゲームのスレッドが読む)
    @Volatile private var held = 0
    /** 一覧から戻ったとき、押したままのボタンをゲームに渡さない(全部はなすまで) */
    @Volatile private var suppress = false
    @Volatile private var startDownAt = 0L
    @Volatile private var startLongFired = false
    @Volatile private var pauseFrames = 0

    @Volatile private var lastDrawAt = 0L
    @Volatile private var pendingLoad: File? = null
    private var thread: Thread? = null
    private var coreReady = false
    private var coreLoaded = false

    // ---------------------------------------------------------------- 表示から
    /** 「ゲーム」の表示が描くたびに呼ぶ。止まっていればスレッドを始める */
    fun touch(ctx: Context) {
        synchronized(this) {
            if (!::app.isInitialized) {
                app = ctx.applicationContext
                scale = Scale.entries.getOrElse(Settings.gameScale(app)) { Scale.FIT }
                sound = Settings.gameSound(app)
                refreshCarts()
                // 一覧は、最後に遊んだカートを選んだところから
                Settings.gameCart(app)?.let { n -> carts.indexOfFirst { it.name == n }.takeIf { it >= 0 }?.let { selected = it } }
            }
            lastDrawAt = SystemClock.elapsedRealtime()
            if (thread == null) thread = Thread({ loop() }, "elf-game").apply { start() }
        }
    }

    /** いまの絵を dst に写す。まだ 1 枚もなければ false */
    fun copyFrame(dst: IntArray): Boolean = synchronized(frameLock) {
        if (frameValid) System.arraycopy(frame, 0, dst, 0, frame.size)
        frameValid
    }

    /** カートの一覧を読み直す(入れたあと)。選んでいるカートはそのまま */
    fun refreshCarts(select: File? = null) {
        if (!::app.isInitialized) return
        val keep = select ?: carts.getOrNull(selected) ?: current
        carts = Carts.list(app)
        selected = carts.indexOfFirst { it.path == keep?.path }.coerceAtLeast(0)
    }

    fun setSoundOn(ctx: Context, on: Boolean) {
        sound = on
        Settings.setGameSound(ctx, on)
    }

    // ---------------------------------------------------------------- 入力
    private fun bit(p: Pad) = when (p) {
        Pad.LEFT -> GameCore.LEFT; Pad.RIGHT -> GameCore.RIGHT; Pad.UP -> GameCore.UP
        Pad.DOWN -> GameCore.DOWN; Pad.O -> GameCore.O; Pad.X -> GameCore.X
        else -> 0
    }

    /** ゲームパッドのボタンが押された・はなされた(メインスレッドから) */
    fun press(p: Pad, down: Boolean): Unit = synchronized(this) {
        if (notice != null) {   // 知らせを消すだけ(押したボタンは一覧にも渡さない)
            if (down) notice = null
            return
        }
        val b = bit(p)
        if (b != 0) held = if (down) held or b else held and b.inv()
        if (playing) {
            when (p) {
                Pad.START -> if (down) {
                    startDownAt = SystemClock.elapsedRealtime(); startLongFired = false
                } else {
                    if (startDownAt != 0L && !startLongFired) openList()
                    startDownAt = 0L
                }
                Pad.SELECT -> if (down) cycleScale()
                else -> {}
            }
        } else if (down) {
            when (p) {
                Pad.LEFT -> move(-1)
                Pad.RIGHT -> move(+1)
                Pad.O -> playSelected()
                Pad.X, Pad.START -> if (current != null) resume()
                Pad.SELECT -> cycleScale()
                else -> {}
            }
        }
    }

    private fun move(step: Int) {
        if (carts.isEmpty()) return
        selected = (selected + step).coerceIn(0, carts.size - 1)
    }

    private fun openList() {
        refreshCarts(current)
        playing = false
    }

    private fun resume() {
        suppress = true
        playing = true
    }

    private fun playSelected() {
        val f = carts.getOrNull(selected) ?: return
        if (f.path != current?.path || !f.exists()) {
            current = f
            pendingLoad = f
            Settings.setGameCart(app, f.name)
        }
        resume()
    }

    /** カートを消す。遊んでいる途中のカートなら、それも終える */
    fun delete(f: File): Boolean = synchronized(this) {
        if (!Carts.delete(f)) return false
        if (f.path == current?.path) {
            current = null
            playing = false
        }
        val at = selected
        refreshCarts()
        selected = at.coerceIn(0, (carts.size - 1).coerceAtLeast(0))
        true
    }

    /** 一覧で選んでいるカート */
    fun selectedCart(): File? = carts.getOrNull(selected)

    /** カートが終わった(エラーか、ゲームのメニューから抜けた)。一覧に戻る(ゲームのスレッドから) */
    private fun onExit(message: String) = synchronized(this) {
        val f = current
        current = null
        playing = false
        coreLoaded = false
        synchronized(frameLock) { frameValid = false }
        if (message.isNotEmpty()) {
            val text = message.replace(Regex("""\[string "[^"]*"\]:(\d+):\s*"""), "$1 行目: ")
            notice = Notice(f?.let { Carts.info(it).title } ?: "ゲーム", text)
            AppLog.add("ゲームがエラーで止まりました（${f?.name}）: $message")
        } else {
            AppLog.add("ゲームを終えました: ${f?.name}")
        }
        refreshCarts(f)
    }

    private fun cycleScale() {
        scale = Scale.entries[(scale.ordinal + 1) % Scale.entries.size]
        scaleChangedAt = SystemClock.elapsedRealtime()
        Settings.setGameScale(app, scale.ordinal)
    }

    // ---------------------------------------------------------------- ゲームのスレッド
    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
        var track: AudioTrack? = null
        try {
            if (!coreReady) {
                GameCore.nativeInit(File(app.filesDir, "cartdata").apply { mkdirs() }.path)
                coreReady = true
            }
            val buf = IntArray(GameCore.W * GameCore.H)
            val audio = ShortArray(GameCore.MAX_AUDIO_FRAMES * 2)
            var next = System.nanoTime()
            while (SystemClock.elapsedRealtime() - lastDrawAt < 1000) {
                pendingLoad?.let { f ->
                    pendingLoad = null
                    AppLog.add("ゲームを読み込みます: ${f.name}")
                    GameCore.nativeLoad(f.path)
                    coreLoaded = true
                }
                if (playing && coreLoaded) {
                    if (startDownAt != 0L && !startLongFired &&
                        SystemClock.elapsedRealtime() - startDownAt >= LONG_PRESS_MS) {
                        startLongFired = true
                        pauseFrames = 2
                    }
                    var mask = held
                    if (suppress) { if (mask == 0) suppress = false; mask = 0 }
                    if (pauseFrames > 0) { pauseFrames--; mask = mask or GameCore.PAUSE }
                    val n = GameCore.nativeRun(mask, buf, audio)
                    val exit = GameCore.nativeTakeExit()
                    if (exit != null) onExit(exit)
                    else synchronized(frameLock) {
                        System.arraycopy(buf, 0, frame, 0, buf.size)
                        frameValid = true
                    }
                    if (n > 0 && sound) {
                        val t = track ?: newTrack().also { track = it }
                        if (t.playState != AudioTrack.PLAYSTATE_PLAYING) t.play()
                        t.write(audio, 0, n * 2, AudioTrack.WRITE_NON_BLOCKING)
                    } else if (!sound && track?.playState == AudioTrack.PLAYSTATE_PLAYING) {
                        track?.pause(); track?.flush()
                    }
                    next += FRAME_NS
                } else {
                    if (track?.playState == AudioTrack.PLAYSTATE_PLAYING) { track?.pause(); track?.flush() }
                    next = System.nanoTime() + 20_000_000L
                }
                val wait = next - System.nanoTime()
                if (wait > 0) LockSupport.parkNanos(wait)
                else if (wait < -100_000_000L) next = System.nanoTime()   // 大きく遅れたら追いかけない
            }
        } catch (e: Throwable) {
            AppLog.add("ゲームのエラー: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            track?.release()
            synchronized(this) { thread = null }
        }
    }

    private fun newTrack(): AudioTrack {
        val fmt = AudioFormat.Builder()
            .setSampleRate(GameCore.SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()
        val min = AudioTrack.getMinBufferSize(GameCore.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO,
                                              AudioFormat.ENCODING_PCM_16BIT)
        return AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build())
            .setAudioFormat(fmt)
            .setBufferSizeInBytes(maxOf(min, 735 * 4 * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }
}
