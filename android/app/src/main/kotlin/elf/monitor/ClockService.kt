// ClockService.kt
// 時計をモニタに映し続ける前面サービス。画面を消しても、アプリを閉じても動き続ける。
//   1 秒ごと(壁時計の秒の切り替わり)に絵を描き、キーフレーム 1 枚にして送る。
package elf.monitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import elf.proto.ElfException
import elf.proto.ElfSession
import java.util.Calendar

class ClockService : Service() {

    companion object {
        private const val ACTION_STOP = "elf.monitor.STOP"
        private const val CHANNEL = "clock"
        private const val NOTIFY_ID = 1

        @Volatile var running = false
            private set

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, ClockService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, ClockService::class.java).setAction(ACTION_STOP))
        }
    }

    @Volatile private var stopping = false
    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val detachReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val dev: UsbDevice? = if (Build.VERSION.SDK_INT >= 33)
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            if (dev?.vendorId == UsbLink.VID && dev.productId == UsbLink.PID) {
                AppLog.add("モニタが外れました")
                stopping = true
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopping = true
            if (worker == null) stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFY_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        if (worker == null) {
            stopping = false
            running = true
            val filter = IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(detachReceiver, filter, RECEIVER_NOT_EXPORTED)
            else registerReceiver(detachReceiver, filter)
            wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ElfMonitor:clock").apply { acquire() }
            worker = Thread({ runClock() }, "elf-clock").apply { start() }
        }
        return START_NOT_STICKY
    }

    private fun runClock() {
        var session: ElfSession? = null
        var encoder: FrameEncoder? = null
        try {
            AppLog.setStatus("時計を準備しています")
            val um = getSystemService(USB_SERVICE) as UsbManager
            val dev = UsbLink.find(um) ?: throw ElfException("モニタが見つかりません")

            encoder = FrameEncoder.create(fps = 1)
            val w = encoder.width
            val h = encoder.height
            val face = ClockFace(w, h)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)

            // 最初の 1 枚をエンコードして avcC(SPS/PPS)を得る
            val t0 = SystemClock.elapsedRealtimeNanos()
            face.draw(bmp, Calendar.getInstance())
            val first = encoder.encode(bmp, 0)
            val avcc = encoder.avcc ?: throw ElfException("エンコーダから avcC が得られません")
            AppLog.add("1 枚目: ${first.bytes} バイト, キーフレーム=${first.keyframe}")

            AppLog.setStatus("モニタと握手しています")
            session = ElfSession(UsbLink.open(um, dev), AppLog::add)
            session.start()
            session.handshake(w, h, avcc, fps = 1)
            session.displaySize?.let { AppLog.add("モニタが名乗った表示サイズ: ${it.width.toInt()}x${it.height.toInt()}") }
            session.sendFrame(first.sample, 0, first.keyframe)
            AppLog.setStatus("時計を映しています")

            var frames = 1L
            var bytes = first.bytes.toLong()
            var encodeMsMax = 0L
            while (!stopping) {
                // 次の秒の切り替わりまで待つ
                val wait = 1000 - System.currentTimeMillis() % 1000
                Thread.sleep(wait + 5)
                if (stopping) break
                if (!session.isOpen) throw ElfException(session.closedReason ?: "モニタとの通信が切れました")
                face.draw(bmp, Calendar.getInstance())
                val pts = SystemClock.elapsedRealtimeNanos() - t0
                val e0 = SystemClock.elapsedRealtime()
                val f = encoder.encode(bmp, pts / 1000)
                encodeMsMax = maxOf(encodeMsMax, SystemClock.elapsedRealtime() - e0)
                session.sendFrame(f.sample, pts, f.keyframe)
                frames++
                bytes += f.bytes
                if (frames % 60 == 0L) {
                    AppLog.add("送信 $frames 枚 / 平均 ${bytes / frames} バイト / エンコード最大 ${encodeMsMax}ms / need ${session.needCount} 件")
                    encodeMsMax = 0
                }
            }
            AppLog.setStatus("止めました（モニタには最後の絵が残ります）")
        } catch (e: InterruptedException) {
            AppLog.setStatus("止めました")
        } catch (e: Exception) {
            AppLog.setStatus("エラー: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            try { session?.close() } catch (_: Exception) {}
            try { encoder?.close() } catch (_: Exception) {}
            running = false
            worker = null
            getMainExecutor().execute { stopSelf() }
        }
    }

    override fun onDestroy() {
        stopping = true
        try { unregisterReceiver(detachReceiver) } catch (_: Exception) {}
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        running = false
        super.onDestroy()
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "時計の表示", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
                                             PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, ClockService::class.java).setAction(ACTION_STOP),
                                            PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_recent_history)
            .setContentTitle("モニタに時計を映しています")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "止める", stop).build())
            .build()
    }
}
