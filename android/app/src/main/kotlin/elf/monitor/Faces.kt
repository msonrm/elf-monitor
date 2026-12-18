// Faces.kt
// モニタに映す「表示」。パネルは 240x296 の縦長で角が大きく丸い(半径 50px くらい)ので、
// 大事なものは真ん中に寄せる。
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
import java.util.Calendar

/** モニタに映す表示 1 つぶん。ふだんは 1 秒ごと(秒の切り替わり)に draw が呼ばれる */
interface Face {
    val name: String
    /** 動きのある表示は、描く間隔(ミリ秒)を返す。0 なら 1 秒ごと。いつでも変えてよい */
    val frameMs: Long get() = 0L
    /** この表示に切り替わったとき(サービスの開始時も)に呼ばれる。タイマーはここから数え始める */
    fun onShow() {}
    fun draw(bmp: Bitmap, now: Calendar)
}

/** タイマーが使う時計。プレビューでは早送りできる(offsetMs を足す) */
class FaceClock {
    @Volatile var offsetMs = 0L
    fun now(): Long = SystemClock.elapsedRealtime() + offsetMs
}

/** 表示の一覧。音量ボタンや画面のボタンで、この順に切り替わる */
object Faces {
    const val IMAGE = 2
    const val SELFIE = 5
    const val DICE = 6
    const val BREAKOUT = 7
    const val GAME = 8
    val names = listOf("デジタル時計", "アナログ時計", "画像", "3分タイマー", "ポモドーロ", "自撮り",
                       "サイコロ", "ブロック崩し", "ゲーム")

    /** スマホの傾き(加速度センサー)を使う表示。この表示のあいだだけセンサーを動かす */
    fun usesMotion(i: Int) = i == DICE || i == BREAKOUT

    /**
     * buzz: スマホを振動させる(タイマーの終わりなど)。プレビューでは何もしない
     * motion: 見かけの重力(Motion.read)。確認用の書き出しでは決まった値を渡す
     */
    fun all(ctx: Context, w: Int, h: Int, clock: FaceClock = FaceClock(),
            buzz: (LongArray) -> Unit = {}, motion: () -> FloatArray? = Motion::read): List<Face> = listOf(
        DigitalClockFace(w, h),
        AnalogClockFace(w, h),
        ImageFace(ctx, w, h),
        CountdownFace(w, h, clock, buzz, minutes = 3),
        PomodoroFace(w, h, clock, buzz),
        SelfieFace(ctx, w, h),
        DiceFace(w, h, clock, motion),
        BreakoutFace(w, h, clock, motion, buzz),
        GameFace(ctx, w, h),
    ).also { list -> check(list.map { it.name } == names) }
}

private val WEEKDAYS = arrayOf("日", "月", "火", "水", "木", "金", "土")

private val inkBounds = Rect()

/**
 * 文字を、実際に描かれる線の範囲で左右の中央にそろえて描く。
 * 全角の丸括弧は文字の枠の片側に寄っているので、枠でそろえると中央がずれて見える。
 */
fun Canvas.drawTextCentered(text: String, cx: Float, y: Float, paint: Paint) {
    val align = paint.textAlign
    paint.textAlign = Paint.Align.LEFT
    paint.getTextBounds(text, 0, text.length, inkBounds)
    drawText(text, cx - (inkBounds.left + inkBounds.right) / 2f, y, paint)
    paint.textAlign = align
}
private val AMBER = Color.rgb(0xff, 0xb3, 0x00)

class DigitalClockFace(private val w: Int, private val h: Int) : Face {
    override val name = "デジタル時計"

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
        color = AMBER
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        textSize = w * 0.12f
        fontFeatureSettings = "tnum"
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x30, 0x30, 0x38) }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AMBER }

    init {
        // 「88:88」が幅の 88% に収まる大きさ
        timePaint.textSize = 100f
        timePaint.textSize = 100f * (w * 0.88f) / timePaint.measureText("88:88")
    }

    override fun draw(bmp: Bitmap, now: Calendar) {
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        val cx = w / 2f
        val ss = now.get(Calendar.SECOND)

        val date = "${now.get(Calendar.MONTH) + 1}月${now.get(Calendar.DAY_OF_MONTH)}日（${WEEKDAYS[now.get(Calendar.DAY_OF_WEEK) - 1]}）"
        c.drawTextCentered(date, cx, h * 0.27f, datePaint)

        c.drawText("%d:%02d".format(now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE)), cx, h * 0.53f, timePaint)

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

class AnalogClockFace(private val w: Int, private val h: Int) : Face {
    override val name = "アナログ時計"

    // 文字盤は少し上に寄せ、下の余白に日付を置く(針に隠れない)
    private val r = minOf(w, h) * 0.43f
    private val cx = w / 2f
    private val cy = h / 2f - h * 0.035f

    private val dialPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x16, 0x16, 0x1c) }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x3a, 0x3a, 0x44); style = Paint.Style.STROKE; strokeWidth = r * 0.025f
    }
    private val minuteTick = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x70, 0x70, 0x7a); strokeWidth = r * 0.012f; strokeCap = Paint.Cap.ROUND
    }
    private val hourTick = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0xe0, 0xe0, 0xe6); strokeWidth = r * 0.035f; strokeCap = Paint.Cap.ROUND
    }
    private val bigTick = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; strokeWidth = r * 0.06f; strokeCap = Paint.Cap.ROUND
    }
    private val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0xb0, 0xb0, 0xb8)
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        textSize = r * 0.17f
    }
    private val hourHand = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; strokeWidth = r * 0.075f; strokeCap = Paint.Cap.ROUND
    }
    private val minuteHand = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; strokeWidth = r * 0.05f; strokeCap = Paint.Cap.ROUND
    }
    private val secondHand = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AMBER; strokeWidth = r * 0.018f; strokeCap = Paint.Cap.ROUND
    }
    private val capPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AMBER }
    private val capInner = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x16, 0x16, 0x1c) }

    /** 12 時を 0 度として、時計回りの角度 deg の方向に、中心から from〜to(半径に対する割合)の線 */
    private fun Canvas.ray(deg: Float, from: Float, to: Float, p: Paint) {
        val a = Math.toRadians(deg.toDouble())
        val sx = Math.sin(a).toFloat()
        val cy0 = -Math.cos(a).toFloat()
        drawLine(cx + sx * r * from, cy + cy0 * r * from, cx + sx * r * to, cy + cy0 * r * to, p)
    }

    override fun draw(bmp: Bitmap, now: Calendar) {
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        c.drawCircle(cx, cy, r, dialPaint)
        c.drawCircle(cx, cy, r, rimPaint)

        for (i in 0 until 60) {
            val deg = i * 6f
            when {
                i % 15 == 0 -> c.ray(deg, 0.74f, 0.9f, bigTick)
                i % 5 == 0 -> c.ray(deg, 0.78f, 0.9f, hourTick)
                else -> c.ray(deg, 0.85f, 0.9f, minuteTick)
            }
        }

        val hh = now.get(Calendar.HOUR)
        val mm = now.get(Calendar.MINUTE)
        val ss = now.get(Calendar.SECOND)

        // 日付(文字盤の下の余白)
        val dateY = (cy + r + h) / 2f + datePaint.textSize * 0.25f
        c.drawTextCentered("${now.get(Calendar.MONTH) + 1}/${now.get(Calendar.DAY_OF_MONTH)}（${WEEKDAYS[now.get(Calendar.DAY_OF_WEEK) - 1]}）",
                           cx, dateY, datePaint)

        c.ray((hh + mm / 60f) * 30f, -0.1f, 0.5f, hourHand)
        c.ray((mm + ss / 60f) * 6f, -0.1f, 0.76f, minuteHand)
        c.ray(ss * 6f, -0.2f, 0.84f, secondHand)
        c.drawCircle(cx, cy, r * 0.06f, capPaint)
        c.drawCircle(cx, cy, r * 0.025f, capInner)
    }
}
