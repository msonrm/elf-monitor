// BreakoutFace.kt
// 表示「ブロック崩し」: 円形のフィールドで、外周のパドルをスマホの傾きで動かす(中身は Breakout)。
// 傾けた「下」の向きにパドルが来る。モニタを上に向けて持つなら、パドルを置きたい側へ傾ける。
// センサーが動いていない(操作画面のプレビューなど)ときは、見本としてパドルが勝手にボールを追う。
package elf.monitor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import java.util.Calendar
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sqrt

class BreakoutFace(
    private val w: Int, private val h: Int,
    private val clock: FaceClock,
    /** 見かけの重力(m/s²、Motion.read)。null なら見本の操作 */
    private val motion: () -> FloatArray?,
    private val buzz: (LongArray) -> Unit,
    seed: Long = System.nanoTime(),
) : Face {
    override val name = "ブロック崩し"
    override val frameMs: Long get() = 33L

    val game = Breakout(w.toFloat(), h.toFloat(), seed).apply {
        onEvent = { s ->
            when (s) {
                Breakout.State.MISS -> buzz(longArrayOf(0, 90))
                Breakout.State.OVER -> buzz(longArrayOf(0, 300))
                Breakout.State.CLEAR -> buzz(longArrayOf(0, 40, 80, 40))
                else -> {}
            }
        }
    }

    private val ringColors = intArrayOf(
        Color.rgb(0xff, 0x3d, 0x4f), Color.rgb(0xff, 0xc4, 0x00), Color.rgb(0x2e, 0xc4, 0xff))

    private val fieldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f; color = Color.rgb(0x2a, 0x2a, 0x34)
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = game.paddleThick; color = Color.rgb(0x16, 0x16, 0x1e)
    }
    private val brickPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x70, 0x70, 0x7c) }
    private val paddlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = game.paddleThick; strokeCap = Paint.Cap.ROUND; color = Color.WHITE
    }
    private val ballPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val hudPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        textSize = w * 0.075f
        fontFeatureSettings = "tnum"
    }
    private val lifePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0xff, 0xb3, 0x00) }
    private val lifeOff = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x3a, 0x3a, 0x44) }
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(215, 0, 0, 0) }
    private val msgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textSize = w * 0.09f
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0xd0, 0xd0, 0xd8)
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textSize = w * 0.065f
    }
    private val path = Path()
    private val oval = RectF()

    private var lastMs = 0L
    private var target: Float? = null
    /** ならした重力(面内)。手のふるえでパドルが震えないように */
    private var gx = 0f
    private var gy = 0f
    private var smoothed = false

    override fun onShow() { lastMs = 0L }

    /** 傾きからパドルの向きを決めて、dt 秒進める */
    fun advance(dt: Float) {
        val g = motion()
        if (g == null) {
            game.step(dt, null, auto = true)
            return
        }
        // 画面の面内の重力の向き = 「下」。値をならしてから向きにする。
        // 傾きが小さすぎるときは、向きが定まらないので動かさない
        val a = if (smoothed) 1f - exp(-dt / 0.1f) else 1f
        smoothed = true
        gx += (g[0] - gx) * a; gy += (g[1] - gy) * a
        val inPlane = sqrt(gx * gx + gy * gy)
        if (inPlane > 1.0f) target = atan2(gy, gx)
        game.step(dt, target)
    }

    override fun draw(bmp: Bitmap, now: Calendar) {
        val t = clock.now()
        val dt = if (lastMs == 0L) 1f / 30 else min((t - lastMs) / 1000f, 0.05f)
        lastMs = t
        advance(dt)
        render(bmp)
    }

    fun render(bmp: Bitmap) {
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        val cx = game.cx; val cy = game.cy

        // フィールドの縁とパドルの通り道
        c.drawCircle(cx, cy, game.paddleR, trackPaint)
        c.drawCircle(cx, cy, game.fieldR, fieldPaint)

        // ブロック
        for (b in game.bricks) {
            if (!b.alive) continue
            val a0 = Math.toDegrees((b.mid + game.ringRot[b.ring] - b.halfA).toDouble()).toFloat()
            val sweep = Math.toDegrees((2 * b.halfA).toDouble()).toFloat()
            path.rewind()
            oval.set(cx - b.r1, cy - b.r1, cx + b.r1, cy + b.r1)
            path.arcTo(oval, a0, sweep, true)
            oval.set(cx - b.r0, cy - b.r0, cx + b.r0, cy + b.r0)
            path.arcTo(oval, a0 + sweep, -sweep)
            path.close()
            brickPaint.color = ringColors[b.ring % ringColors.size]
            c.drawPath(path, brickPaint)
        }
        c.drawCircle(cx, cy, game.coreR, corePaint)

        // パドル(弧)
        val pr = game.paddleR
        oval.set(cx - pr, cy - pr, cx + pr, cy + pr)
        val pa = Math.toDegrees((game.paddleAngle - game.paddleHalf).toDouble()).toFloat()
        c.drawArc(oval, pa, Math.toDegrees((2 * game.paddleHalf).toDouble()).toFloat(), false, paddlePaint)

        // ボール(ミスした直後は点滅)
        val st = game.state
        val blink = st == Breakout.State.MISS && (game.stateT * 6).toInt() % 2 == 1
        if (st != Breakout.State.OVER && st != Breakout.State.CLEAR && !blink)
            c.drawCircle(game.ballX, game.ballY, game.ballR, ballPaint)

        // 点数(上)と残り(下)
        c.drawTextCentered("${game.score}", w / 2f, (cy - game.fieldR) * 0.5f + hudPaint.textSize * 0.38f, hudPaint)
        val ly = (cy + game.fieldR + h) / 2f
        for (i in 0 until 3) {
            c.drawCircle(w / 2f + (i - 1) * 13f, ly, 4f, if (i < game.lives) lifePaint else lifeOff)
        }

        when (st) {
            Breakout.State.READY -> if (game.freshLevel) message(c, "LEVEL ${game.level}", null)
            Breakout.State.CLEAR -> message(c, "CLEAR!", "${game.score}")
            Breakout.State.OVER -> message(c, "GAME OVER", "${game.score} 点")
            else -> {}
        }
    }

    private fun message(c: Canvas, title: String, sub: String?) {
        val cx = w / 2f; val cy = h / 2f
        val bw = w * 0.74f
        val bh = if (sub != null) h * 0.25f else h * 0.15f
        val box = RectF(cx - bw / 2, cy - bh / 2, cx + bw / 2, cy + bh / 2)
        c.drawRoundRect(box, 14f, 14f, boxPaint)
        if (sub == null) {
            c.drawTextCentered(title, cx, cy + msgPaint.textSize * 0.36f, msgPaint)
        } else {
            c.drawTextCentered(title, cx, cy - bh * 0.08f, msgPaint)
            c.drawTextCentered(sub, cx, cy + bh * 0.3f, subPaint)
        }
    }
}
