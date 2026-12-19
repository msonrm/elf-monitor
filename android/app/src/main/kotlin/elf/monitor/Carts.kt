// Carts.kt
// ゲームのカート(.p8.png と .p8)の置き場。アプリの中(files/carts)に写して持つ。
// .p8.png はカートの絵そのものなので、一覧ではそのまま見せる。.p8(文字のカート)は、
// 中のラベルの絵(__label__)とはじめのコメント 2 行から、カートらしい絵を作る。
package elf.monitor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

object Carts {
    /** .p8.png の大きさ */
    const val CART_W = 160
    const val CART_H = 205

    /** PICO-8 の色(0〜15 と、隠し色の 128〜143) */
    val PALETTE = intArrayOf(
        0x000000, 0x1d2b53, 0x7e2553, 0x008751, 0xab5236, 0x5f574f, 0xc2c3c7, 0xfff1e8,
        0xff004d, 0xffa300, 0xffec27, 0x00e436, 0x29adff, 0x83769c, 0xff77a8, 0xffccaa,
        0x291814, 0x111d35, 0x422136, 0x125359, 0x742f29, 0x49333b, 0xa28879, 0xf3ef7d,
        0xbe1250, 0xff6c24, 0xa8e72e, 0x00b543, 0x065ab5, 0x754665, 0xff6e59, 0xff9d81,
    ).map { it or 0xff000000.toInt() }.toIntArray()

    fun dir(ctx: Context) = File(ctx.filesDir, "carts").apply { mkdirs() }

    /** 新しく入れた順 */
    fun list(ctx: Context): List<File> =
        dir(ctx).listFiles { f -> f.isFile && isCartName(f.name) }.orEmpty()
            .sortedWith(compareByDescending<File> { it.lastModified() }.thenBy { it.name })

    private fun isCartName(name: String) = name.endsWith(".p8.png", true) || name.endsWith(".p8", true)

    /** 選ばれたファイルを写して入れる。同じ名前があれば入れ替える。入れたファイルを返す */
    fun import(ctx: Context, uri: Uri): File {
        val cr = ctx.contentResolver
        var name = cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment ?: "cart"
        name = name.substringAfterLast('/').replace(Regex("[^\\w.\\-]"), "_")
        val head = cr.openInputStream(uri)?.use { it.readNBytes(64) } ?: throw IllegalArgumentException("読めません")
        val isPng = head.size >= 8 && head[0] == 0x89.toByte() && head[1] == 'P'.code.toByte()
        val isText = String(head, Charsets.ISO_8859_1).startsWith("pico-8 cartridge")
        when {
            isPng -> if (!name.endsWith(".p8.png", true)) name = name.removeSuffix(".png").removeSuffix(".PNG") + ".p8.png"
            isText -> if (!name.endsWith(".p8", true)) name += ".p8"
            else -> throw IllegalArgumentException("カート(.p8.png か .p8)ではありません")
        }
        if (isPng) {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
            if (o.outWidth != CART_W || o.outHeight != CART_H)
                throw IllegalArgumentException("カートの絵の大きさ(160x205)ではありません: ${o.outWidth}x${o.outHeight}")
        }
        val dst = File(dir(ctx), name)
        val tmp = File(dir(ctx), "$name.tmp")
        cr.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } }
        if (!tmp.renameTo(dst)) throw IllegalStateException("保存できません")
        dst.setLastModified(System.currentTimeMillis())
        AppLog.add("ゲームを入れました: $name")
        return dst
    }

    /** 一覧に見せる絵(160x205) */
    fun image(file: File): Bitmap {
        if (file.name.endsWith(".png", true)) {
            BitmapFactory.decodeFile(file.path)?.let { return it }
        }
        return textCartImage(file)
    }

    /** 一覧の名前の欄に出すもの。title はゲームの名前、sub は 2 行目(作者など。なければ空) */
    class Info(val title: String, val sub: String)

    private val infos = HashMap<String, Info>()

    /**
     * カートの名前と 2 行目。PICO-8 と同じく、コードの先頭のコメント 2 行から取る(なければファイル名)。
     * PICO-8 のコードでは小文字が大きい字、大文字が小さい字に見えるので、「iNTO rUINS」「BY ERIC」のように
     * 大文字が多いときは大小を入れ替える
     */
    fun info(file: File): Info {
        val key = "${file.path}:${file.lastModified()}"
        synchronized(infos) { infos[key]?.let { return it } }
        val lines = try { GameCore.nativeCartHeader(file.path) } catch (_: Throwable) { "" }
            .split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val info = Info(lines.getOrNull(0)?.let(::picoCase) ?: title(file).replace('_', ' '),
                        lines.getOrNull(1)?.let(::picoCase) ?: "")
        synchronized(infos) { infos[key] = info }
        return info
    }

    private fun picoCase(s: String): String {
        val upper = s.count { it in 'A'..'Z' }
        val lower = s.count { it in 'a'..'z' }
        if (upper <= lower) return s
        return s.map { if (it.isUpperCase()) it.lowercaseChar() else it.uppercaseChar() }.joinToString("")
    }

    /** カートを消す(保存データ cartdata は残る) */
    fun delete(file: File): Boolean {
        val ok = file.delete()
        if (ok) AppLog.add("ゲームを削除しました: ${file.name}")
        return ok
    }

    /** 表示用の名前(拡張子を除く) */
    fun title(file: File) = file.name.removeSuffix(".png").removeSuffix(".PNG").removeSuffix(".p8").removeSuffix(".P8")

    private fun textCartImage(file: File): Bitmap {
        val bmp = Bitmap.createBitmap(CART_W, CART_H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x2a, 0x2a, 0x30) }
        c.drawRoundRect(RectF(0f, 0f, CART_W.toFloat(), CART_H.toFloat()), 10f, 10f, body)
        var lines = emptyList<String>()
        try { lines = file.readLines(Charsets.UTF_8) } catch (_: Exception) {}
        // ラベルの絵: __label__ の後の 128 行(1 文字 = 1 画素、0-9a-v)
        val at = lines.indexOfFirst { it.trim() == "__label__" }
        val label = IntArray(128 * 128) { PALETTE[1] }
        if (at >= 0) {
            for (y in 0 until 128) {
                val row = lines.getOrNull(at + 1 + y) ?: break
                for (x in 0 until minOf(128, row.length)) {
                    val v = Character.digit(row[x], 32)
                    if (v in 0..31) label[y * 128 + x] = PALETTE[v]
                }
            }
        }
        c.drawBitmap(Bitmap.createBitmap(label, 128, 128, Bitmap.Config.ARGB_8888), 16f, 24f, null)
        // 名前: __lua__ のはじめのコメント 2 行(なければファイル名)
        val lua = lines.indexOfFirst { it.trim() == "__lua__" }
        val comments = if (lua >= 0) lines.drop(lua + 1).take(2).takeWhile { it.startsWith("--") }
                                        .map { it.removePrefix("--").trim() } else emptyList()
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0xff, 0xf1, 0xe8); textSize = 11f; typeface = Typeface.MONOSPACE
        }
        val shown = comments.ifEmpty { listOf(title(file)) }
        shown.forEachIndexed { i, s -> c.drawText(s.take(22), 16f, 168f + i * 14f, text) }
        return bmp
    }
}
