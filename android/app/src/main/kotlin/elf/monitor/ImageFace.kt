// ImageFace.kt
// 指定した画像を 1 枚そのまま映す。全体が入るように縮め、余りは黒。
// 画像はアプリの中に保存しておく(元の写真を消しても残る)。
package elf.monitor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import java.io.File
import java.util.Calendar

object ImageStore {
    private const val MAX_SIDE = 960   // パネルは 240x296。拡大縮小の余裕を見ても十分

    fun file(ctx: Context) = File(ctx.filesDir, "image.png")

    /** 画像を読み込み、縮めて保存する。写真の向き(EXIF)は ImageDecoder が直す */
    fun save(ctx: Context, uri: Uri) {
        val src = ImageDecoder.createSource(ctx.contentResolver, uri)
        val bmp = ImageDecoder.decodeBitmap(src) { dec, info, _ ->
            val s = minOf(1f, MAX_SIDE.toFloat() / maxOf(info.size.width, info.size.height))
            dec.setTargetSize(maxOf(1, (info.size.width * s).toInt()), maxOf(1, (info.size.height * s).toInt()))
            dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val tmp = File(ctx.filesDir, "image.tmp")
        tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        if (!tmp.renameTo(file(ctx))) throw IllegalStateException("画像を保存できません")
        AppLog.add("画像を保存しました: ${bmp.width}x${bmp.height}")
    }
}

class ImageFace(private val ctx: Context, private val w: Int, private val h: Int) : Face {
    override val name = "画像"

    private var image: Bitmap? = null
    private var loadedStamp = -1L
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0xb0, 0xb0, 0xb8)
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        textSize = w * 0.075f
    }

    /** 保存し直されたら読み直す */
    private fun current(): Bitmap? {
        val f = ImageStore.file(ctx)
        val stamp = if (f.exists()) f.lastModified() xor f.length() else 0L
        if (stamp != loadedStamp) {
            loadedStamp = stamp
            image = if (stamp != 0L) BitmapFactory.decodeFile(f.path) else null
        }
        return image
    }

    override fun draw(bmp: Bitmap, now: Calendar) {
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        val img = current()
        if (img == null) {
            c.drawTextCentered("画像が", w / 2f, h * 0.45f, text)
            c.drawTextCentered("選ばれていません", w / 2f, h * 0.45f + text.textSize * 1.4f, text)
            return
        }
        val s = minOf(w.toFloat() / img.width, h.toFloat() / img.height)
        val dw = img.width * s
        val dh = img.height * s
        c.drawBitmap(img, null, RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), paint)
    }
}
