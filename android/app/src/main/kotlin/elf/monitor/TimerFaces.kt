// TimerFaces.kt
// タイマーの表示。どれも、この表示に切り替わってから 5 秒後に数え始める
// (音量ボタンで通り過ぎるだけなら始まらない)。別の表示に移ると最初に戻る。
// モニタには音が出ないので、終わりや切り替わりはスマホの振動で知らせる。
package elf.monitor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.util.Calendar

private const val GRACE_MS = 5_000L
private val AMBER = Color.rgb(0xff, 0xb3, 0x00)
private val TRACK = Color.rgb(0x2a, 0x2a, 0x32)

/** 指定した分数のカウントダウン。残り時間を数字と輪で見せる */
class CountdownFace(
    private val w: Int, private val h: Int,
    private val clock: FaceClock, private val buzz: (LongArray) -> Unit,
    private val minutes: Int,
) : Face {
    override val name = "${minutes}分タイマー"

    private var start = 0L
    private var buzzed = false

    private val cx = w / 2f
    private val cy = h * 0.45f
    private val r = w * 0.40f
    private val oval = RectF(cx - r, cy - r, cx + r, cy + r)

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = w * 0.05f; color = TRACK
    }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = w * 0.05f; strokeCap = Paint.Cap.ROUND
    }
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        fontFeatureSettings = "tnum"
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        textSize = w * 0.085f
    }

    init {
        big.textSize = 100f
        big.textSize = 100f * (r * 1.35f) / big.measureText("8:88")
    }

    override fun onShow() {
        start = clock.now() + GRACE_MS
        buzzed = false
    }

    override fun draw(bmp: Bitmap, now: Calendar) {
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        val t = clock.now()
        val total = minutes * 60_000L
        val labelY = (cy + r + h) / 2f + label.textSize * 0.35f
        val textY = cy - (big.descent() + big.ascent()) / 2

        when {
            t < start -> {                       // 開始前: 5 → 1 と数える
                c.drawCircle(cx, cy, r, track)
                arc.color = AMBER
                c.drawArc(oval, -90f, 360f * (start - t) / GRACE_MS, false, arc)
                big.color = AMBER
                c.drawText(((start - t + 999) / 1000).toString(), cx, textY, big)
                c.drawTextCentered(name, cx, labelY, label)
            }
            t < start + total -> {               // 数えている
                val left = start + total - t
                c.drawCircle(cx, cy, r, track)
                arc.color = Color.WHITE
                c.drawArc(oval, -90f, 360f * left / total, false, arc)
                val sec = (left + 999) / 1000
                big.color = Color.WHITE
                c.drawText("%d:%02d".format(sec / 60, sec % 60), cx, textY, big)
                c.drawTextCentered(name, cx, labelY, label)
            }
            else -> {                            // 終わり: 赤く点滅
                if (!buzzed) { buzzed = true; buzz(longArrayOf(0, 400, 200, 400, 200, 800)) }
                val on = (t / 1000) % 2 == 0L
                arc.color = Color.rgb(0xff, 0x3b, 0x30)
                c.drawCircle(cx, cy, r, if (on) arc else track)
                big.color = if (on) Color.rgb(0xff, 0x3b, 0x30) else Color.WHITE
                c.drawText("0:00", cx, textY, big)
                c.drawTextCentered("時間です", cx, labelY, label)
            }
        }
    }
}

/**
 * ポモドーロ: 25 分集中 + 5 分休憩 を 4 回。数字は出さない。
 *   輪 = いまのサイクル(1 周 30 分)。赤が集中、緑が休憩。過ぎた部分は暗くなり、白い印がいまの位置
 *   下の丸 = 4 サイクルの並び(大きい丸が集中、小さい丸が休憩)。下線がいまの位置
 */
class PomodoroFace(
    private val w: Int, private val h: Int,
    private val clock: FaceClock, private val buzz: (LongArray) -> Unit,
) : Face {
    override val name = "ポモドーロ"

    private companion object {
        const val FOCUS = 25 * 60_000L
        const val REST = 5 * 60_000L
        const val CYCLE = FOCUS + REST
        const val CYCLES = 4
    }

    private var start = 0L
    private var lastPhase = -1

    private val focusOn = Color.rgb(0xff, 0x2d, 0x20)
    private val focusDim = Color.rgb(0x55, 0x14, 0x10)
    private val restOn = Color.rgb(0x20, 0xd0, 0x50)
    private val restDim = Color.rgb(0x0c, 0x48, 0x1a)

    // 輪は外側の大きさを保ったまま、内側へ太くする
    private val cx = w / 2f
    private val cy = h * 0.385f
    private val outer = w * 0.40f
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = w * 0.15f
    }
    private val r = outer - ring.strokeWidth / 2   // 線の中心の半径
    private val oval = RectF(cx - r, cy - r, cx + r, cy + r)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textSize = w * 0.085f
    }
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = w * 0.03f; strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val count = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AMBER
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        textSize = w * 0.30f
    }

    override fun onShow() {
        start = clock.now() + GRACE_MS
        lastPhase = -1
    }

    /** 輪の一部(12 時から時計回りに from〜from+sweep 度)。そのうち先頭 done 度ぶんは過ぎた色 */
    private fun Canvas.segment(from: Float, sweep: Float, done: Float, on: Int, dim: Int) {
        val d = done.coerceIn(0f, sweep)
        if (d > 0f) { ring.color = dim; drawArc(oval, from - 90f, d, false, ring) }
        if (d < sweep) { ring.color = on; drawArc(oval, from - 90f + d, sweep - d, false, ring) }
    }

    override fun draw(bmp: Bitmap, now: Calendar) {
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        val t = clock.now()
        val elapsed = t - start
        val done = elapsed >= CYCLE * CYCLES
        val cycle = if (elapsed < 0) 0 else minOf((elapsed / CYCLE).toInt(), CYCLES - 1)
        val inCycle = when {
            elapsed < 0 -> 0L
            done -> CYCLE
            else -> elapsed % CYCLE
        }
        val resting = inCycle >= FOCUS
        // フェーズ: 0,2,4,6 が集中、1,3,5,7 が休憩、8 が全部おわり
        val phase = when { elapsed < 0 -> -1; done -> CYCLES * 2; else -> cycle * 2 + if (resting) 1 else 0 }

        if (phase != lastPhase) {
            if (lastPhase != -1 || phase == 0) when {
                phase == CYCLES * 2 -> buzz(longArrayOf(0, 300, 150, 300, 150, 300, 150, 800))
                phase % 2 == 1 -> buzz(longArrayOf(0, 200, 150, 200))   // 休憩へ
                else -> buzz(longArrayOf(0, 600))                      // 集中へ(始まり含む)
            }
            lastPhase = phase
        }

        // 輪
        val focusDeg = 360f * FOCUS / CYCLE
        val doneDeg = 360f * inCycle / CYCLE
        c.segment(0f, focusDeg, doneDeg, focusOn, focusDim)
        c.segment(focusDeg, 360f - focusDeg, doneDeg - focusDeg, restOn, restDim)

        // 開始前は、輪の真ん中に 5 → 1 と数える
        if (elapsed < 0) {
            c.drawText(((-elapsed + 999) / 1000).toString(), cx, cy - (count.descent() + count.ascent()) / 2, count)
        }

        // いまの位置の印(開始前は点滅、おわったら出さない)
        val blinkOff = elapsed < 0 && (t / 500) % 2 == 1L
        if (!done && !blinkOff) {
            val a = Math.toRadians(doneDeg.toDouble())
            val sx = Math.sin(a).toFloat()
            val sy = -Math.cos(a).toFloat()
            val r0 = r - ring.strokeWidth * 0.62f
            val r1 = r + ring.strokeWidth * 0.62f
            mark.color = Color.WHITE
            c.drawLine(cx + sx * r0, cy + sy * r0, cx + sx * r1, cy + sy * r1, mark)
        }

        // 4 サイクルの並び
        val big = w * 0.036f
        val small = w * 0.022f
        val gap = w * 0.032f
        val sizes = (0 until CYCLES * 2).map { if (it % 2 == 0) big else small }
        val totalW = sizes.sumOf { (it * 2).toDouble() }.toFloat() + gap * (sizes.size - 1)
        val labelY = h * 0.925f
        val y = (cy + outer + labelY - label.textSize) / 2f
        var x = cx - totalW / 2
        for ((i, rad) in sizes.withIndex()) {
            val isFocus = i % 2 == 0
            val past = phase > i
            val current = phase == i || (phase == -1 && i == 0)
            fill.color = when {
                past || current -> if (isFocus) focusOn else restOn
                else -> if (isFocus) focusDim else restDim
            }
            c.drawCircle(x + rad, y, rad, fill)
            if (current) {
                fill.color = Color.WHITE
                c.drawRoundRect(RectF(x, y + big + w * 0.025f, x + rad * 2, y + big + w * 0.04f), w * 0.01f, w * 0.01f, fill)
            }
            x += rad * 2 + gap
        }

        c.drawTextCentered("ポモドーロタイマー", cx, labelY, label)
    }
}
