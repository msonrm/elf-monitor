// DisplayService.kt
// モニタに表示を映し続ける前面サービス。画面を消しても、アプリを閉じても動き続ける。
//   - 1 秒ごと(壁時計の秒の切り替わり)に、いまの表示を描いてキーフレーム 1 枚にして送る
//   - 表示の切り替え: 音量ボタン(画面が消えていても)、通知の「前へ/次へ」、アプリのボタン
//     音量ボタンは MediaSession の「リモート音量」で受け取る(Chromecast の音量と同じ仕組み)。
//     音楽を再生しているあいだは、音量ボタンはふつうに音楽の音量を変える
//   - 自撮り: アプリの「撮影を始める」で背面カメラを開き、映像を 1 秒に約 15 枚送る。
//     撮影中は音量ボタンがシャッターになる。「撮影を終える」か、表示を切り替えると元に戻る。
//     スマホの画面が消えたら撮影を終える(画面を消したまま撮れないように)。
//     音量ボタンなどで「自撮り」に切り替えたときは、通知でアプリに誘導する
//     (裏からアプリの画面は開けないが、通知をタップしてもらえば開ける。開くと撮影が始まる)
//   - 動きのある表示(サイコロ・ブロック崩し)は、その表示が決めた間隔(約 30 枚/秒)で送る。
//     傾きを使う表示のあいだだけ、加速度センサーを動かす(Motion)
package elf.monitor

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import elf.proto.ElfException
import elf.proto.ElfSession
import java.util.Calendar
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class DisplayService : Service() {

    companion object {
        private const val ACTION_STOP = "elf.monitor.STOP"
        private const val ACTION_NEXT = "elf.monitor.NEXT"
        private const val ACTION_PREV = "elf.monitor.PREV"
        private const val ACTION_SELECT = "elf.monitor.SELECT"
        private const val ACTION_SELFIE_START = "elf.monitor.SELFIE_START"
        private const val ACTION_SELFIE_STOP = "elf.monitor.SELFIE_STOP"
        private const val ACTION_SHUTTER = "elf.monitor.SHUTTER"
        /** 撮影中に送る間隔(約 15 枚/秒) */
        private const val SELFIE_FRAME_MS = 66L
        private const val EXTRA_INDEX = "index"
        private const val CHANNEL = "display"
        private const val NOTIFY_ID = 1
        private const val CHANNEL_SELFIE = "selfie"
        private const val SELFIE_NOTIFY_ID = 2

        @Volatile var running = false
            private set

        /** いまモニタに送っている絵(操作画面のプレビュー用) */
        @Volatile var latestFrame: Bitmap? = null
            private set

        /** 始める。裏から呼ばれて Android に断られたら false */
        fun start(ctx: Context, reason: String): Boolean = try {
            ctx.startForegroundService(Intent(ctx, DisplayService::class.java))
            AppLog.add("表示を始めます($reason)")
            true
        } catch (e: Exception) {
            val why = if (Build.VERSION.SDK_INT >= 31 && e is ForegroundServiceStartNotAllowedException)
                "裏からは始められませんでした。電池の最適化を「制限なし」にしてください" else e.message
            AppLog.setStatus("表示を始められません($reason): $why")
            false
        }

        fun stop(ctx: Context) = send(ctx, ACTION_STOP)
        fun next(ctx: Context) = send(ctx, ACTION_NEXT)
        fun prev(ctx: Context) = send(ctx, ACTION_PREV)
        fun select(ctx: Context, index: Int) = send(ctx, ACTION_SELECT, index)
        /** 撮影を始める。カメラを使えるのはアプリが前面にあるときだけなので、操作画面のボタンから呼ぶ */
        fun selfieStart(ctx: Context) = send(ctx, ACTION_SELFIE_START)
        fun selfieStop(ctx: Context) = send(ctx, ACTION_SELFIE_STOP)
        fun shutter(ctx: Context) = send(ctx, ACTION_SHUTTER)

        private fun send(ctx: Context, action: String, index: Int = 0) {
            if (!running) {
                if (action == ACTION_SELFIE_START) {
                    AppLog.setStatus("先に「映す」でモニタに映してください")
                    return
                }
                // 動いていないときは、表示の選択だけ覚えておく
                val n = Faces.names.size
                when (action) {
                    ACTION_NEXT -> Settings.setFaceIndex(ctx, (Settings.faceIndex(ctx) + 1).mod(n))
                    ACTION_PREV -> Settings.setFaceIndex(ctx, (Settings.faceIndex(ctx) - 1).mod(n))
                    ACTION_SELECT -> Settings.setFaceIndex(ctx, index.mod(n))
                }
                AppLog.listener?.invoke()
                return
            }
            ctx.startService(Intent(ctx, DisplayService::class.java).setAction(action).putExtra(EXTRA_INDEX, index))
        }
    }

    @Volatile private var stopping = false
    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var session: MediaSession? = null
    private val main = Handler(Looper.getMainLooper())

    /** 描き直しの合図(表示を切り替えたとき、すぐ描くため) */
    private val wake = LinkedBlockingQueue<Unit>()
    @Volatile private var faceIndex = 0
    private var lastSwitch = 0L
    private var motionOn = false

    /** 撮影中のカメラ(メインスレッドでだけ触る) */
    private var camera: SelfieCamera? = null
    private var fgsTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
    /** エンコーダの大きさ(カメラの映像をこの大きさにする)。準備ができるまで 0 */
    @Volatile private var encW = 0
    @Volatile private var encH = 0

    private val detachReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                stopSelfie("スマホの画面が消えたので、撮影を終えました")
                return
            }
            val dev: UsbDevice? = if (Build.VERSION.SDK_INT >= 33)
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            if (dev?.vendorId == UsbLink.VID && dev.productId == UsbLink.PID) {
                AppLog.add("モニタが外れました")
                stopping = true
                wake.offer(Unit)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopping = true
                wake.offer(Unit)
                if (worker == null) stopSelf()
                return START_NOT_STICKY
            }
            ACTION_NEXT -> { switchFace(+1, "通知/アプリ"); return START_NOT_STICKY }
            ACTION_PREV -> { switchFace(-1, "通知/アプリ"); return START_NOT_STICKY }
            ACTION_SELECT -> {
                val i = intent.getIntExtra(EXTRA_INDEX, 0)
                switchFace(i - faceIndex, "指定", force = true)
                return START_NOT_STICKY
            }
            ACTION_SELFIE_START -> { if (worker != null) startSelfie(); return START_NOT_STICKY }
            ACTION_SELFIE_STOP -> { stopSelfie("撮影を終えました"); return START_NOT_STICKY }
            ACTION_SHUTTER -> { takePhoto(); return START_NOT_STICKY }
        }
        faceIndex = Settings.faceIndex(this).mod(Faces.names.size)
        if (worker == null && faceIndex == Faces.SELFIE) postSelfiePrompt()
        if (session == null) session = createSession()
        startForeground(NOTIFY_ID, notification(), fgsTypes)
        if (worker == null) {
            stopping = false
            running = true
            val filter = IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED).apply { addAction(Intent.ACTION_SCREEN_OFF) }
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(detachReceiver, filter, RECEIVER_NOT_EXPORTED)
            else registerReceiver(detachReceiver, filter)
            wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ElfMonitor:display").apply { acquire() }
            worker = Thread({ runLoop() }, "elf-display").apply { start() }
        }
        updateMotion()
        return START_NOT_STICKY
    }

    // ---------------------------------------------------------------- 表示の切り替え
    private fun switchFace(step: Int, by: String, force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastSwitch < 250) return   // 長押しの連打を間引く
        lastSwitch = now
        faceIndex = (faceIndex + step).mod(Faces.names.size)
        if (camera != null && faceIndex != Faces.SELFIE) stopSelfie("表示を切り替えたので、撮影を終えました")
        if (faceIndex == Faces.SELFIE && camera == null) postSelfiePrompt() else cancelSelfiePrompt()
        Settings.setFaceIndex(this, faceIndex)
        AppLog.add("表示を切り替え: ${Faces.names[faceIndex]}($by)")
        wake.offer(Unit)
        updateMotion()
        updateSession()
        getSystemService(NotificationManager::class.java).notify(NOTIFY_ID, notification())
    }

    /** 傾きを使う表示のあいだだけ、加速度センサーを動かす(メインスレッドで呼ぶ) */
    private fun updateMotion() {
        val want = running && !stopping && Faces.usesMotion(faceIndex)
        if (want == motionOn) return
        motionOn = want
        if (want) Motion.start(this, fromScreen = false) else Motion.stop()
    }

    private fun createSession() = MediaSession(this, "ElfMonitor").apply {
        // 音量ボタン → 表示の切り替え(画面が消えていても届く)
        setPlaybackToRemote(object : VolumeProvider(VOLUME_CONTROL_RELATIVE, 100, 50) {
            override fun onAdjustVolume(direction: Int) {
                main.post {
                    when {
                        // 撮影中はシャッター(＋でも−でも)
                        camera != null -> if (direction != 0) takePhoto()
                        direction > 0 -> switchFace(+1, "音量+")
                        direction < 0 -> switchFace(-1, "音量-")
                    }
                }
            }
        })
        setCallback(object : MediaSession.Callback() {
            override fun onSkipToNext() = switchFace(+1, "メディア操作")
            override fun onSkipToPrevious() = switchFace(-1, "メディア操作")
            override fun onStop() { stopping = true; wake.offer(Unit) }
        }, main)
        isActive = true
    }.also { session = it; updateSession() }

    private fun updateSession() {
        val s = session ?: return
        s.setPlaybackState(PlaybackState.Builder()
            .setState(PlaybackState.STATE_PLAYING, 0, 1f)
            .setActions(PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_STOP)
            .build())
        s.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, Faces.names[faceIndex])
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Elf Monitor")
            .build())
    }

    // ---------------------------------------------------------------- 自撮り
    private fun startSelfie() {
        if (camera != null) return
        if (encW == 0) { AppLog.setStatus("まだ準備中です。少し待ってからもう一度押してください"); return }
        if (checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            AppLog.setStatus("カメラの許可がありません")
            return
        }
        // カメラを使う前面サービスにする(アプリが前面にあるときだけ許される)
        try {
            fgsTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            startForeground(NOTIFY_ID, notification(), fgsTypes)
        } catch (e: Exception) {
            fgsTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            AppLog.setStatus("カメラを使えません（スマホの画面を点けて、アプリから始めてください）: ${e.message}")
            return
        }
        if (faceIndex != Faces.SELFIE) switchFace(Faces.SELFIE - faceIndex, "撮影", force = true)
        cancelSelfiePrompt()
        val cam = SelfieCamera(this, encW, encH) { why -> main.post { stopSelfie(why) } }
        try {
            camera = cam
            SelfieState.active = true
            cam.open()
            AppLog.setStatus("撮影中（音量ボタンでシャッター）")
        } catch (e: Exception) {
            stopSelfie("カメラを開けません: ${e.message}")
            return
        }
        updateNotification()
        wake.offer(Unit)
    }

    private val timerShot = Runnable {
        SelfieState.timerEndAt = 0
        camera?.shutter()
    }

    /** シャッター。セルフタイマーがオンなら 3 秒数えてから撮る(数えている途中に押しても何もしない) */
    private fun takePhoto() {
        val cam = camera ?: return
        if (!Settings.selfTimer(this)) { cam.shutter(); return }
        if (SelfieState.timerEndAt != 0L) return
        SelfieState.timerEndAt = SystemClock.elapsedRealtime() + 3000
        main.postDelayed(timerShot, 3000)
        AppLog.add("セルフタイマー: 3 秒後に撮ります")
    }

    private fun stopSelfie(why: String) {
        val cam = camera ?: return
        camera = null
        main.removeCallbacks(timerShot)
        SelfieState.timerEndAt = 0
        cam.close()
        SelfieState.active = false
        AppLog.setStatus(why)
        if (fgsTypes != ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) {
            fgsTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            if (running && !stopping) try { startForeground(NOTIFY_ID, notification(), fgsTypes) } catch (_: Exception) {}
        }
        updateNotification()
        wake.offer(Unit)
    }

    /** 「自撮り」に切り替えたときの案内。タップするとアプリが開き、撮影が始まる(1 分で消える) */
    private fun postSelfiePrompt() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_SELFIE, "自撮りの案内", NotificationManager.IMPORTANCE_HIGH)
            .apply { description = "表示を「自撮り」に切り替えたときに、撮影を始めるための通知を出します" })
        val open = PendingIntent.getActivity(this, 10,
            Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_SELFIE_START, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(this, CHANNEL_SELFIE)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("自撮り")
            .setContentText("タップすると、アプリを開いて撮影を始めます")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_menu_camera),
                                                   "撮影を始める", open).build())
            .setAutoCancel(true)
            .setTimeoutAfter(60_000)
            .build()
        nm.notify(SELFIE_NOTIFY_ID, n)
    }

    private fun cancelSelfiePrompt() = getSystemService(NotificationManager::class.java).cancel(SELFIE_NOTIFY_ID)

    private fun updateNotification() {
        if (running && !stopping) getSystemService(NotificationManager::class.java).notify(NOTIFY_ID, notification())
    }

    // ---------------------------------------------------------------- 送信
    private fun runLoop() {
        var elf: ElfSession? = null
        var encoder: FrameEncoder? = null
        try {
            AppLog.setStatus("表示を準備しています")
            val um = getSystemService(USB_SERVICE) as UsbManager
            val dev = UsbLink.find(um) ?: throw ElfException("モニタが見つかりません")

            // 撮影中は 1 秒に約 15 枚送るので、その速さでも画質が落ちない設定にしておく(時計は 1 秒に 1 枚)
            encoder = FrameEncoder.create(fps = 15, bitrate = 1_500_000)
            val w = encoder.width
            val h = encoder.height
            val faces = Faces.all(this, w, h, FaceClock(), ::buzz)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val flipped = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)

            // 最初の 1 枚をエンコードして avcC(SPS/PPS)を得る
            val t0 = SystemClock.elapsedRealtimeNanos()
            var shown = faceIndex
            faces[shown].onShow()
            faces[shown].draw(bmp, Calendar.getInstance())
            val first = encoder.encode(forMonitor(bmp, flipped), 0)
            latestFrame = bmp.copy(Bitmap.Config.ARGB_8888, false)
            val avcc = encoder.avcc ?: throw ElfException("エンコーダから avcC が得られません")

            AppLog.setStatus("モニタと握手しています")
            elf = ElfSession(UsbLink.open(um, dev), AppLog::add)
            elf.start()
            elf.handshake(w, h, avcc, fps = 1)
            elf.sendFrame(first.sample, 0, first.keyframe)
            AppLog.setStatus("映しています: ${Faces.names[faceIndex]}")

            encW = w; encH = h
            var frames = 1L
            var bytes = first.bytes.toLong()
            var lastAt = SystemClock.elapsedRealtime()
            // 撮影中・動きのある表示の速さを測る
            var fastFrames = 0; var fastBytes = 0L; var fastMs = 0L; var fastSince = 0L
            wake.clear()
            while (!stopping) {
                // ふだんは次の秒の切り替わりまで待つ(表示を切り替えたら、すぐ描く)。
                // 撮影中は約 15 枚/秒、動きのある表示はその表示が決めた間隔
                val frameMs = if (SelfieState.active) SELFIE_FRAME_MS else faces[faceIndex].frameMs
                val fast = frameMs > 0
                val waitMs = if (fast) maxOf(1L, lastAt + frameMs - SystemClock.elapsedRealtime())
                             else 1000 - System.currentTimeMillis() % 1000 + 5
                wake.poll(waitMs, TimeUnit.MILLISECONDS)
                if (stopping) break
                if (!elf.isOpen) throw ElfException(elf.closedReason ?: "モニタとの通信が切れました")
                val fi = faceIndex
                if (fi != shown) {
                    shown = fi
                    faces[fi].onShow()
                    AppLog.setStatus("映しています: ${Faces.names[fi]}")
                }
                lastAt = SystemClock.elapsedRealtime()
                faces[fi].draw(bmp, Calendar.getInstance())
                // 操作画面のプレビューは 1 秒に数回で足りる
                if (!fast || frames % 3 == 0L) latestFrame = bmp.copy(Bitmap.Config.ARGB_8888, false)
                val pts = SystemClock.elapsedRealtimeNanos() - t0
                val f = encoder.encode(forMonitor(bmp, flipped), pts / 1000)
                elf.sendFrame(f.sample, pts, f.keyframe)
                frames++
                bytes += f.bytes
                if (fast) {
                    if (fastFrames == 0) fastSince = lastAt
                    fastFrames++; fastBytes += f.bytes; fastMs += SystemClock.elapsedRealtime() - lastAt
                    if (fastFrames == 150) {
                        val sec = (SystemClock.elapsedRealtime() - fastSince) / 1000.0
                        AppLog.add("%s: %.1f 枚/秒、1 枚 平均 %d バイト、描画〜送信 平均 %d ms".format(
                            if (SelfieState.active) "撮影中" else Faces.names[fi],
                            fastFrames / sec, fastBytes / fastFrames, fastMs / fastFrames))
                        fastFrames = 0; fastBytes = 0; fastMs = 0
                    }
                } else fastFrames = 0
                if (frames % 600 == 0L) AppLog.add("送信 $frames 枚 / 平均 ${bytes / frames} バイト / need ${elf.needCount} 件")
            }
            AppLog.setStatus("止めました（モニタには最後の絵が残ります）")
        } catch (e: InterruptedException) {
            AppLog.setStatus("止めました")
        } catch (e: Exception) {
            AppLog.setStatus("エラー: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            encW = 0; encH = 0
            main.post { stopSelfie("撮影を終えました") }
            try { elf?.close() } catch (_: Exception) {}
            try { encoder?.close() } catch (_: Exception) {}
            running = false
            latestFrame = null
            worker = null
            main.post { stopSelf() }
        }
    }

    /** モニタに送る絵。左右反転の設定なら、裏返した絵を dst に描いて返す(プレビューは反転しない) */
    private fun forMonitor(src: Bitmap, dst: Bitmap): Bitmap {
        if (!Settings.mirror(this)) return src
        val c = Canvas(dst)
        c.scale(-1f, 1f, src.width / 2f, 0f)
        c.drawBitmap(src, 0f, 0f, null)
        return dst
    }

    /** スマホを振動させる(タイマーの終わりなど)。画面が消えていても届くよう、アラームとして鳴らす */
    private fun buzz(pattern: LongArray) {
        val v: Vibrator = if (Build.VERSION.SDK_INT >= 31)
            getSystemService(VibratorManager::class.java).defaultVibrator
        else @Suppress("DEPRECATION") getSystemService(Vibrator::class.java)
        val effect = VibrationEffect.createWaveform(pattern, -1)
        if (Build.VERSION.SDK_INT >= 33) v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        else @Suppress("DEPRECATION") v.vibrate(effect, android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_ALARM).build())
    }

    override fun onDestroy() {
        stopping = true
        wake.offer(Unit)
        camera?.close()
        camera = null
        SelfieState.active = false
        cancelSelfiePrompt()
        if (motionOn) { motionOn = false; Motion.stop() }
        try { unregisterReceiver(detachReceiver) } catch (_: Exception) {}
        session?.release()
        session = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        running = false
        AppLog.listener?.let { main.post(it) }
        super.onDestroy()
    }

    private fun action(icon: Int, title: String, act: String, req: Int) =
        Notification.Action.Builder(Icon.createWithResource(this, icon), title,
            PendingIntent.getService(this, req, Intent(this, DisplayService::class.java).setAction(act),
                                     PendingIntent.FLAG_IMMUTABLE)).build()

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "モニタの表示", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
                                             PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_recent_history)
            .setContentTitle("モニタに表示中: ${Faces.names[faceIndex]}")
            .setContentText(if (camera != null) "撮影中: 音量ボタンでシャッター" else "音量ボタンで表示を切り替えられます")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(action(android.R.drawable.ic_media_previous, "前へ", ACTION_PREV, 1))
            .addAction(action(android.R.drawable.ic_media_next, "次へ", ACTION_NEXT, 2))
            .addAction(action(android.R.drawable.ic_menu_close_clear_cancel, "止める", ACTION_STOP, 3))
        session?.let { b.setStyle(Notification.MediaStyle().setMediaSession(it.sessionToken).setShowActionsInCompactView(0, 1, 2)) }
        return b.build()
    }
}
