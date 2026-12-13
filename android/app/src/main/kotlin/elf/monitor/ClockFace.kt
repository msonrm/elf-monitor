// ClockFace.kt
// 時計の絵を描く。パネルは 240x296 の縦長で角が大きく丸い(半径 50px くらい)ので、
// 大事なものは真ん中に寄せる。
package elf.monitor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.util.Calendar

class ClockFace(private val w: Int, private val h: Int) {

    private val weekdays = arrayOf("日", "月", "火", "水", "木", "金", "土")

    private val timePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        fontFeatureSettings = "tnum"   // 数字の幅をそろえる(秒が変わっても揺れない)
    }
    private val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0xb0, 0xb0, 0xb8)
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        textSize = w * 0.095f
    }
    private val secPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0xff, 0xb3, 0x00)
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        textSize = w * 0.12f
        fontFeatureSettings = "tnum"
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x30, 0x30, 0x38) }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0xff, 0xb3, 0x00) }

    init {
        // 「88:88」が幅の 88% に収まる大きさ
        timePaint.textSize = 100f
        timePaint.textSize = 100f * (w * 0.88f) / timePaint.measureText("88:88")
    }

    fun draw(bmp: Bitmap, now: Calendar) {
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        val cx = w / 2f
        val hh = now.get(Calendar.HOUR_OF_DAY)
        val mm = now.get(Calendar.MINUTE)
        val ss = now.get(Calendar.SECOND)

        val date = "${now.get(Calendar.MONTH) + 1}月${now.get(Calendar.DAY_OF_MONTH)}日（${weekdays[now.get(Calendar.DAY_OF_WEEK) - 1]}）"
        c.drawText(date, cx, h * 0.27f, datePaint)

        c.drawText("%d:%02d".format(hh, mm), cx, h * 0.53f, timePaint)

        // 秒: 細い棒(1 分で端まで)と数字
        val left = w * 0.16f
        val right = w * 0.84f
        val top = h * 0.62f
        val bar = h * 0.018f
        c.drawRoundRect(RectF(left, top, right, top + bar), bar / 2, bar / 2, trackPaint)
        c.drawRoundRect(RectF(left, top, left + (right - left) * (ss + 1) / 60f, top + bar), bar / 2, bar / 2, barPaint)
        c.drawText("%02d".format(ss), cx, h * 0.76f, secPaint)
    }
}
