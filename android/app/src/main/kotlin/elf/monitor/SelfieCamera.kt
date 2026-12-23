// SelfieCamera.kt
// 自撮りの補助: 背面カメラの映像をモニタに映し、音量ボタンでシャッターを切る。
//   - モニタはスマホの背面(カメラの横)に付けるので、背面カメラで自撮りしながら写り具合を見られる
//   - カメラは、アプリが前面にあるときに「撮影を始める」で使い始める(Android の決まり)。
//     スマホの画面が消えているときは使い始められない
//   - スマホの画面が消えたら、撮影を終える(Android 上は続けられるが、画面を消したまま
//     こっそり撮れてしまうので、わざと止める)
//   - セルフタイマー(設定でオン): シャッターを押すと、映像に 3・2・1 を重ねて 3 秒後に撮る
//   - プレビューは 320x240 くらいの小さい YUV を受け取り、回転・切り抜き・左右反転しながら直接 ARGB にする。
//     写る本人が見るので、鏡のように左右を反転する(重ねる文字と、保存する写真は反転しない)
//   - 写真は最大の大きさの JPEG で撮り、「Pictures/Elf Monitor」に保存する
package elf.monitor

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.media.MediaActionSound
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Size
import android.view.OrientationEventListener
import elf.proto.ElfException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor

/** 自撮りの状態。サービス(カメラ)・表示・操作画面で共有する */
object SelfieState {
    @Volatile var active = false
        internal set
    /** シャッターを切った時刻・保存できた時刻(elapsedRealtime)。モニタに知らせを出す */
    @Volatile var shutterAt = 0L
    @Volatile var savedAt = 0L
    /** セルフタイマーで撮る時刻(elapsedRealtime)。数えていなければ 0 */
    @Volatile var timerEndAt = 0L

    private val lock = Any()
    private var frame: IntArray? = null
    private var frameW = 0
    private var frameH = 0

    fun publish(src: IntArray, w: Int, h: Int) = synchronized(lock) {
        val f = frame?.takeIf { it.size == src.size } ?: IntArray(src.size).also { frame = it }
        System.arraycopy(src, 0, f, 0, src.size)
        frameW = w; frameH = h
    }

    /** いちばん新しいプレビューを bmp に描く。まだ来ていなければ false */
    fun copyTo(bmp: Bitmap): Boolean = synchronized(lock) {
        val f = frame ?: return false
        if (frameW != bmp.width || frameH != bmp.height) return false
        bmp.setPixels(f, 0, frameW, 0, 0, frameW, frameH)
        true
    }

    fun clear() = synchronized(lock) { frame = null }
}

/**
 * 背面カメラ。open で開き、映像を SelfieState に流し続ける。close で閉じる(何度呼んでもよい)。
 * onClosed: カメラが勝手に閉じられたとき(ほかのアプリに取られた、エラーなど)に、理由とともに呼ばれる
 */
class SelfieCamera(
    private val ctx: Context,
    private val outW: Int,
    private val outH: Int,
    private val onClosed: (String) -> Unit,
) {
    private val cm = ctx.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("elf-camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }
    private val sound = MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) }

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var yuvReader: ImageReader? = null
    private var jpegReader: ImageReader? = null
    private var sensorOrientation = 90
    @Volatile private var deviceOrientation = 0
    @Volatile private var closed = false
    private var lastShutter = 0L

    // 出力の 1 画素ごとに、カメラの YUV のどこを読むか(回転・切り抜き・縮小・左右反転をまとめて表を引くだけにする)
    private var yIdx = IntArray(0)
    private var uIdx = IntArray(0)
    private var vIdx = IntArray(0)
    private val out = IntArray(outW * outH)

    private val orientation = object : OrientationEventListener(ctx) {
        override fun onOrientationChanged(o: Int) {
            if (o != ORIENTATION_UNKNOWN) deviceOrientation = (o + 45) / 90 * 90 % 360
        }
    }

    @SuppressLint("MissingPermission")   // 呼ぶ前にサービスで確かめている
    fun open() {
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: throw ElfException("背面カメラが見つかりません")
        val ch = cm.getCameraCharacteristics(id)
        sensorOrientation = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: throw ElfException("カメラの出力の大きさが分かりません")

        // プレビュー: 回転したあとにモニタの大きさを覆う、いちばん小さい 4:3(センサー全体が写る)
        val sideways = sensorOrientation % 180 != 0
        fun covers(s: Size): Boolean {
            val rw = if (sideways) s.height else s.width
            val rh = if (sideways) s.width else s.height
            return rw >= outW && rh >= outH
        }
        fun area(s: Size) = s.width.toLong() * s.height
        val yuvSizes = map.getOutputSizes(ImageFormat.YUV_420_888).filter(::covers)
        val yuv = yuvSizes.filter { it.width * 3 == it.height * 4 }.minByOrNull(::area)
            ?: yuvSizes.minByOrNull(::area) ?: throw ElfException("カメラのプレビューの大きさが合いません")
        // 写真: プレビューと同じ縦横比で、いちばん大きいもの
        val jpegSizes = map.getOutputSizes(ImageFormat.JPEG)
        val jpeg = jpegSizes.filter { it.width.toLong() * yuv.height == it.height.toLong() * yuv.width }.maxByOrNull(::area)
            ?: jpegSizes.maxByOrNull(::area) ?: throw ElfException("カメラの写真の大きさが分かりません")
        AppLog.add("カメラ: 背面(id $id、向き $sensorOrientation°)、プレビュー ${yuv.width}x${yuv.height}、写真 ${jpeg.width}x${jpeg.height}")

        yuvReader = ImageReader.newInstance(yuv.width, yuv.height, ImageFormat.YUV_420_888, 3).apply {
            setOnImageAvailableListener({ r -> r.acquireLatestImage()?.use { convert(it) } }, handler)
        }
        jpegReader = ImageReader.newInstance(jpeg.width, jpeg.height, ImageFormat.JPEG, 2).apply {
            setOnImageAvailableListener({ r -> r.acquireNextImage()?.use { save(it) } }, handler)
        }
        if (orientation.canDetectOrientation()) orientation.enable()
        cm.openCamera(id, stateCallback, handler)
    }

    private val stateCallback = object : CameraDevice.StateCallback() {
        override fun onOpened(cam: CameraDevice) {
            if (closed) { cam.close(); return }
            device = cam
            val outputs = listOf(OutputConfiguration(yuvReader!!.surface), OutputConfiguration(jpegReader!!.surface))
            cam.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, executor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        if (closed) { s.close(); return }
                        session = s
                        val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(yuvReader!!.surface)
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                        }
                        s.setRepeatingRequest(req.build(), null, handler)
                        AppLog.add("カメラの映像を受け取り始めました")
                    }
                    override fun onConfigureFailed(s: CameraCaptureSession) = fail("カメラの準備に失敗しました")
                }))
        }
        override fun onDisconnected(cam: CameraDevice) {
            device = cam
            fail("カメラが使えなくなりました（ほかのアプリが使い始めたか、画面が消えました）")
        }
        override fun onError(cam: CameraDevice, error: Int) {
            device = cam
            fail("カメラのエラー（$error）")
        }
    }

    private fun fail(why: String) {
        if (closed) return
        close()
        onClosed(why)
    }

    /** シャッター。写真を撮って保存する(音を鳴らす) */
    fun shutter() = handler.post {
        val s = session ?: return@post
        val cam = device ?: return@post
        val now = SystemClock.elapsedRealtime()
        if (now - lastShutter < 600) return@post   // 押しっぱなしの連写を防ぐ
        lastShutter = now
        val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
            addTarget(jpegReader!!.surface)
            addTarget(yuvReader!!.surface)
            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            // 背面カメラ: センサーの向き + スマホの向き
            set(CaptureRequest.JPEG_ORIENTATION, (sensorOrientation + deviceOrientation) % 360)
            set(CaptureRequest.JPEG_QUALITY, 95.toByte())
        }
        try {
            s.capture(req.build(), null, handler)
            sound.play(MediaActionSound.SHUTTER_CLICK)
            SelfieState.shutterAt = now
        } catch (e: Exception) {
            AppLog.add("シャッターを切れません: ${e.message}")
        }
    }

    fun close() {
        if (closed) return
        closed = true
        orientation.disable()
        handler.post {
            try { session?.close() } catch (_: Exception) {}
            try { device?.close() } catch (_: Exception) {}
            yuvReader?.close()
            jpegReader?.close()
            session = null; device = null
            sound.release()
            SelfieState.clear()
            thread.quitSafely()
        }
    }

    // ---------------------------------------------------------------- プレビュー
    private fun buildMap(img: Image) {
        val w = img.width
        val h = img.height
        val (yP, uP, vP) = img.planes
        val sideways = sensorOrientation % 180 != 0
        val rw = if (sideways) h else w   // 回転したあとの大きさ
        val rh = if (sideways) w else h
        val scale = maxOf(outW.toFloat() / rw, outH.toFloat() / rh)   // 覆うように縮め、はみ出しは切る
        yIdx = IntArray(outW * outH); uIdx = IntArray(outW * outH); vIdx = IntArray(outW * outH)
        for (oy in 0 until outH) for (ox in 0 until outW) {
            val rx = ((ox + 0.5f - outW / 2f) / scale + rw / 2f).toInt().coerceIn(0, rw - 1)
            val ry = ((oy + 0.5f - outH / 2f) / scale + rh / 2f).toInt().coerceIn(0, rh - 1)
            // 回転したあとの (rx, ry) が、センサーの絵のどこか(センサーの向きだけ時計回りに回して正立させる)
            val (sx, sy) = when (sensorOrientation) {
                90 -> ry to (h - 1 - rx)
                180 -> (w - 1 - rx) to (h - 1 - ry)
                270 -> (w - 1 - ry) to rx
                else -> rx to ry
            }
            val i = oy * outW + (outW - 1 - ox)   // 鏡のように左右を反転する
            yIdx[i] = sy * yP.rowStride + sx * yP.pixelStride
            uIdx[i] = (sy / 2) * uP.rowStride + (sx / 2) * uP.pixelStride
            vIdx[i] = (sy / 2) * vP.rowStride + (sx / 2) * vP.pixelStride
        }
    }

    /** カメラの YUV(BT.601、全範囲)→ モニタの大きさの ARGB */
    private fun convert(img: Image) {
        if (yIdx.isEmpty()) buildMap(img)
        val (yP, uP, vP) = img.planes
        val yb = yP.buffer; val ub = uP.buffer; val vb = vP.buffer
        for (i in out.indices) {
            val y = yb.get(yIdx[i]).toInt() and 0xff
            val u = (ub.get(uIdx[i]).toInt() and 0xff) - 128
            val v = (vb.get(vIdx[i]).toInt() and 0xff) - 128
            val r = (y + ((359 * v) shr 8)).coerceIn(0, 255)
            val g = (y - ((88 * u + 183 * v) shr 8)).coerceIn(0, 255)
            val b = (y + ((454 * u) shr 8)).coerceIn(0, 255)
            out[i] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
        }
        SelfieState.publish(out, outW, outH)
    }

    // ---------------------------------------------------------------- 写真の保存
    private fun save(img: Image) {
        val buf = img.planes[0].buffer
        val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
        val name = "ElfMonitor_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date()) + ".jpg"
        try {
            val cr = ctx.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Elf Monitor")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw ElfException("保存先を作れません")
            cr.openOutputStream(uri)?.use { it.write(bytes) } ?: throw ElfException("保存先に書けません")
            cr.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            SelfieState.savedAt = SystemClock.elapsedRealtime()
            AppLog.add("写真を保存しました: Pictures/Elf Monitor/$name（${bytes.size / 1024}KB）")
        } catch (e: Exception) {
            AppLog.setStatus("写真を保存できません: ${e.message}")
        }
    }
}

/** モニタの「自撮り」の表示。撮影中はカメラの映像、そうでなければ始め方を出す */
class SelfieFace(ctx: Context, private val w: Int, private val h: Int) : Face {
    override val name = "自撮り"
    private val power = ctx.getSystemService(PowerManager::class.java)

    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textSize = w * 0.11f
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0xd0, 0xd0, 0xd8)
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textSize = w * 0.075f
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x90, 0x90, 0x98)
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textSize = w * 0.062f
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0xff, 0xb3, 0x00); style = Paint.Style.STROKE; strokeWidth = w * 0.022f
    }
    private val flashPaint = Paint().apply { color = Color.argb(200, 255, 255, 255) }
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(190, 0, 0, 0) }
    private val countPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        textSize = w * 0.6f
    }
    private val countEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 0, 0, 0)
        typeface = countPaint.typeface
        textSize = countPaint.textSize
        style = Paint.Style.STROKE
        strokeWidth = w * 0.035f
        strokeJoin = Paint.Join.ROUND
    }

    override fun draw(bmp: Bitmap, now: Calendar) {
        val c = Canvas(bmp)
        val cx = w / 2f
        if (SelfieState.active && SelfieState.copyTo(bmp)) {
            val t = SystemClock.elapsedRealtime()
            // セルフタイマー: 残りの秒数を大きく重ねる(縁取りして、明るい背景でも読めるように)
            val end = SelfieState.timerEndAt
            if (end > t) {
                val n = ((end - t + 999) / 1000).toString()
                val y = h * 0.5f + countPaint.textSize * 0.36f
                c.drawTextCentered(n, cx, y, countEdge)
                c.drawTextCentered(n, cx, y, countPaint)
            }
            if (t - SelfieState.shutterAt < 150) c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), flashPaint)
            if (t - SelfieState.savedAt < 1500) {
                val bw = w * 0.56f; val bh = h * 0.1f; val top = h * 0.8f
                c.drawRoundRect(RectF(cx - bw / 2, top, cx + bw / 2, top + bh), bh / 2, bh / 2, boxPaint)
                c.drawTextCentered("保存しました", cx, top + bh * 0.68f, textPaint)
            }
            return
        }
        c.drawColor(Color.BLACK)
        if (SelfieState.active) {
            c.drawTextCentered("カメラを準備しています", cx, h * 0.5f, textPaint)
            return
        }
        // カメラの絵(角丸の箱とレンズ)
        val iw = w * 0.34f; val ih = iw * 0.7f; val iy = h * 0.2f
        c.drawRoundRect(RectF(cx - iw / 2, iy, cx + iw / 2, iy + ih), ih * 0.2f, ih * 0.2f, iconPaint)
        c.drawCircle(cx, iy + ih / 2, ih * 0.28f, iconPaint)
        c.drawTextCentered("自撮り", cx, h * 0.5f, titlePaint)
        val lines = if (power.isInteractive)
            listOf("アプリの", "「撮影を始める」を", "押してください")
        else
            listOf("スマホの画面が", "消えているあいだは", "カメラを使えません")
        lines.forEachIndexed { i, s -> c.drawTextCentered(s, cx, h * (0.62f + 0.085f * i), textPaint) }
        c.drawTextCentered("音量ボタンでシャッター", cx, h * 0.92f, hintPaint)
    }
}
