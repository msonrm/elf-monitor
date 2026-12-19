// GameFace.kt
// 表示「ゲーム」: .p8 のゲームの画面か、カートの一覧を描く。中身は Game が受け持つ。
// 一覧はカートの絵(.p8.png は 160x205)をそのまま並べ、左右に送る。
package elf.monitor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import java.io.File
import java.util.Calendar

class GameFace(private val ctx: Context, private val w: Int, private val h: Int) : Face {
    override val name = "ゲーム"
    override val frameMs = 33L

    private val pixels = IntArray(GameCore.W * GameCore.H)
    private val small = Bitmap.createBitmap(GameCore.W, GameCore.H, Bitmap.Config.ARGB_8888)
    private val big = Bitmap.createBitmap(GameCore.W * 2, GameCore.H * 2, Bitmap.Config.ARGB_8888)
    private val bigCanvas = Canvas(big)
    private val smallRect = Rect(0, 0, GameCore.W, GameCore.H)
    // ドットをそのまま大きくする。Android 9 からは Paint() でも補間がオンなので、はっきり切る
    private val nearest = Paint().apply { isFilterBitmap = false }
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)            // 2 倍から縮めるときだけ補間する
    private val dim = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = 90 }
    private val cardPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        textSize = w * 0.07f
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0xb0, 0xb0, 0xb8)
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        textSize = w * 0.055f
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        textSize = 18f
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0xb0, 0xb0, 0xb8)
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
        textSize = 13.5f
    }
    private val pagePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x80, 0x80, 0x88)
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        textSize = 12f
    }
    private val msgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0xff, 0xf1, 0xe8)
        typeface = Typeface.MONOSPACE
        textSize = 12.5f
    }
    private val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(200, 0, 0, 0) }

    /** 一覧の送りの動き(選んでいる位置に向かって近づく) */
    private var listPos = Float.NaN
    private val images = object : LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?) = size > 24
    }

    override fun draw(bmp: Bitmap, now: Calendar) {
        Game.touch(ctx)
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        val notice = Game.notice
        when {
            notice != null -> renderNotice(c, notice)
            Game.playing && Game.copyFrame(pixels) -> renderGame(c, pixels, Game.scale)
            else -> renderList(c)
        }
        if (SystemClock.elapsedRealtime() - Game.scaleChangedAt < 1200) badge(c, "拡大: ${Game.scale.label}")
    }

    // ---------------------------------------------------------------- ゲームの画面
    fun renderGame(c: Canvas, px: IntArray, scale: Game.Scale) {
        small.setPixels(px, 0, GameCore.W, 0, 0, GameCore.W, GameCore.H)
        val cx = w / 2f
        val cy = h / 2f
        when (scale) {
            Game.Scale.SINGLE -> c.drawBitmap(small, cx - 64, cy - 64, nearest)
            Game.Scale.DOUBLE -> c.drawBitmap(small, smallRect, RectF(cx - 128, cy - 128, cx + 128, cy + 128), nearest)
            Game.Scale.FIT -> {
                // シャープバイリニア: 整数倍(2 倍)にしてから、少しだけ縮める。ドットの大きさがそろい、境目だけがなじむ
                bigCanvas.drawBitmap(small, smallRect, Rect(0, 0, big.width, big.height), nearest)
                val s = FIT_SIZE / 2f
                c.drawBitmap(big, null, RectF(cx - s, cy - s, cx + s, cy + s), smooth)
            }
        }
    }

    // ---------------------------------------------------------------- 一覧
    /** selIndex: 選んでいるカート。snap: 送りの動きをせず、その位置で描く(確認用の書き出し) */
    fun renderList(c: Canvas, selIndex: Int = Game.selected, snap: Boolean = false) {
        val carts = Game.carts
        val cx = w / 2f
        if (carts.isEmpty()) {
            c.drawTextCentered("ゲームがありません", cx, h * 0.45f, textPaint)
            c.drawTextCentered("アプリの「ゲームを追加」から", cx, h * 0.56f, hintPaint)
            c.drawTextCentered(".p8.png を入れてください", cx, h * 0.64f, hintPaint)
            return
        }
        val sel = selIndex.coerceIn(0, carts.size - 1)
        if (snap) listPos = sel.toFloat()
        listPos = if (listPos.isNaN()) sel.toFloat() else listPos + (sel - listPos) * 0.4f
        if (kotlin.math.abs(sel - listPos) < 0.01f) listPos = sel.toFloat()

        // カートの絵はそのままの大きさ(160x205)で上に寄せ、下の 85px に名前と何本目かを入れる
        val cw = Carts.CART_W.toFloat()
        val ch = Carts.CART_H.toFloat()
        val gap = 12f
        val top = 6f
        val first = kotlin.math.floor(listPos).toInt() - 1
        for (i in first..first + 3) {
            val f = carts.getOrNull(i) ?: continue
            val x = cx - cw / 2 + (i - listPos) * (cw + gap)
            if (x > w || x + cw < 0) continue
            c.drawBitmap(image(f), null, RectF(x, top, x + cw, top + ch), if (i == sel) cardPaint else dim)
        }

        // 名前の欄: ゲームの名前と 2 行目(作者など)。下の角丸の内側に入るよう、何本目かは小さく一番下に
        val info = Carts.info(carts[sel])
        val maxW = w - 24f
        val nameTop = top + ch + 24f
        if (titlePaint.measureText(info.title) > maxW && info.sub.isEmpty()) {
            // 2 行目がなく名前が長いときは、名前を 2 行に分ける(語の切れ目で)
            var k = titlePaint.breakText(info.title, true, maxW, null)
            info.title.lastIndexOf(' ', k).takeIf { it > 0 }?.let { k = it }
            c.drawTextCentered(info.title.take(k).trim(), cx, nameTop, titlePaint)
            c.drawTextCentered(fit(info.title.drop(k).trim(), titlePaint, maxW), cx, nameTop + 21f, titlePaint)
        } else {
            c.drawTextCentered(fit(info.title, titlePaint, maxW), cx, nameTop, titlePaint)
            if (info.sub.isNotEmpty()) c.drawTextCentered(fit(info.sub, subPaint, maxW), cx, nameTop + 19f, subPaint)
        }
        c.drawTextCentered("${if (sel > 0) "◀  " else "    "}${sel + 1} / ${carts.size}${if (sel < carts.size - 1) "  ▶" else "    "}",
                           cx, h - 13f, pagePaint)
    }

    /** 幅に入らなければ、後ろを … にする */
    private fun fit(s: String, p: Paint, maxW: Float): String {
        if (p.measureText(s) <= maxW) return s
        val n = p.breakText(s, true, maxW - p.measureText("…"), null)
        return s.take(n).trimEnd() + "…"
    }

    // ---------------------------------------------------------------- エラーの知らせ
    fun renderNotice(c: Canvas, n: Game.Notice) {
        val cx = w / 2f
        c.drawColor(Color.rgb(0x1d, 0x2b, 0x53))
        c.drawTextCentered("止まりました", cx, 62f, titlePaint)
        c.drawTextCentered(fit(n.title, subPaint, w - 40f), cx, 86f, subPaint)
        // エラーの文は英語なので、幅で折り返す(長ければ 9 行まで)
        var y = 118f
        var rest = n.message
        var lines = 0
        while (rest.isNotEmpty() && lines < 9) {
            var k = msgPaint.breakText(rest, true, w - 44f, null).coerceAtLeast(1)
            if (k < rest.length) rest.lastIndexOf(' ', k).takeIf { it > k / 2 }?.let { k = it + 1 }
            c.drawText(rest.take(k).trimEnd(), 22f, y, msgPaint)
            rest = rest.drop(k).trimStart()
            y += msgPaint.textSize * 1.3f
            lines++
        }
        c.drawTextCentered("ボタンを押すと一覧へ", cx, h - 34f, hintPaint)
    }

    private fun image(f: File): Bitmap {
        val key = "${f.path}:${f.lastModified()}"
        return images.getOrPut(key) { Carts.image(f) }
    }

    private fun badge(c: Canvas, text: String) {
        val y = h - h * 0.07f
        val tw = hintPaint.measureText(text) / 2 + 10
        c.drawRoundRect(RectF(w / 2f - tw, y - hintPaint.textSize - 4, w / 2f + tw, y + 8), 8f, 8f, badgeBg)
        c.drawTextCentered(text, w / 2f, y, hintPaint)
    }

    companion object {
        /** 「全体」の大きさ。240x296 の角丸(半径 50px ほど)の内側に、四隅まで入る */
        const val FIT_SIZE = 224
    }
}
