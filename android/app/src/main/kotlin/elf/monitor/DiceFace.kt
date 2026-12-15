// DiceFace.kt
// 表示「サイコロ」: 4 つのサイコロが、スマホの傾きと揺れで箱の中を転がる(物理は DicePhysics)。
// サイコロは白、目の色はサイコロごとに赤・黄・青・黒。振ると転がり、止まるとそれぞれの目と合計を出す。
// 少し上から見下ろす遠近(近いものほど大きい)で描き、面の向きで明るさを変えて立体に見せる。
package elf.monitor

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.CornerPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import java.util.Calendar
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

class DiceFace(
    private val w: Int, private val h: Int,
    private val clock: FaceClock,
    /** 見かけの重力(m/s²、Motion.read)。null ならモニタを上に向けて置いた状態とみなす */
    private val motion: () -> FloatArray?,
    seed: Long = System.nanoTime(),
) : Face {
    override val name = "サイコロ"

    /** 動いているあいだは 1 秒に約 30 枚。全部止まったら間引く(振ればすぐ起きる) */
    override val frameMs: Long get() = if (phys.allAsleep && stillSince != 0L) 150L else 33L

    private val size = w * 0.2f
    private val phys = DicePhysics(w.toFloat(), h.toFloat(), size, 46f, 4, seed)
    /** 1 m を何 px とみなすか(サイコロの一辺を 16 mm とする) */
    private val pxPerM = size / 0.016f

    private val cx = w / 2f
    private val cy = h / 2f
    /** カメラの高さ(床から)。大きいほど遠近が弱い */
    private val camZ = size * 14f
    /** 一辺の 2 倍の高さが等倍になるように縮める(壁ぎわや積み重なっても、ほぼはみ出さない。
     *  ふたの近くまで跳ねたときだけ、少しはみ出す) */
    private val fit = (camZ - size * 2f) / camZ

    // 目の色(赤・黄・青・黒)
    private val pipColors = intArrayOf(
        Color.rgb(0xe0, 0x1c, 0x2c), Color.rgb(0xf2, 0xb0, 0x00),
        Color.rgb(0x1e, 0x50, 0xe6), Color.rgb(0x16, 0x16, 0x1a))
    private val bodyColor = floatArrayOf(246f, 246f, 242f)
    private val edgeColor = floatArrayOf(150f, 150f, 146f)
    // 光の向き(左上の手前から)
    private val light = floatArrayOf(-0.35f, -0.55f, 1f).also { v ->
        val l = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]); for (k in 0..2) v[k] /= l
    }

    private val floorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x1a, 0x1c, 0x24) }
    private val wallPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x0c, 0x0c, 0x10) }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2f; color = Color.rgb(0x2c, 0x2e, 0x38)
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK; maskFilter = BlurMaskFilter(size * 0.12f, BlurMaskFilter.Blur.NORMAL)
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pipPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val totalBox = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(200, 0, 0, 0) }
    private val totalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textSize = w * 0.085f
    }
    private val path = Path()

    private var lastNs = 0L
    private val gRef = floatArrayOf(0f, 0f, -Motion.G)
    private val g = FloatArray(3)
    /** 全部止まった時刻。合計は少し待ってから出す(すぐ出すと、転がりきる前のように見える) */
    private var stillSince = 0L
    /** 出している目(赤・黄・青・黒の順、斜めのものは "?")。出していなければ null */
    private var shown: List<String>? = null

    override fun onShow() {
        lastNs = 0L
        phys.throwAll()
        stillSince = 0L
        shown = null
    }

    /**
     * 振ると、その揺れを強めて伝える(実物の箱より小さく、手で振ってもあまり動かないため)。
     * 手で傾けたときの小さな揺れは強めない(強めると、少し傾けただけで滑りだす)
     */
    private val shake = ShakeFilter()

    /** 見かけの重力を読み、物理を dt 秒進める */
    fun advance(dt: Float) {
        val raw = motion() ?: floatArrayOf(0f, 0f, -Motion.G)
        shake.apply(raw, dt, g)
        for (k in 0..2) g[k] *= pxPerM
        // 寝ているサイコロは、傾きや揺れが変わったら起こす
        if (phys.dice.any { it.asleep }) {
            val dx = raw[0] - gRef[0]; val dy = raw[1] - gRef[1]; val dz = raw[2] - gRef[2]
            if (dx * dx + dy * dy + dz * dz > 1.0f) { phys.wakeAll(); stillSince = 0L }
        } else raw.copyInto(gRef)
        val wasAsleep = phys.allAsleep
        phys.step(dt, g)
        if (!wasAsleep && phys.allAsleep) raw.copyInto(gRef)
        if (!phys.allAsleep) stillSince = 0L
    }

    override fun draw(bmp: Bitmap, now: Calendar) {
        val t = clock.now()
        val dt = if (lastNs == 0L) 1f / 30 else min((t - lastNs) / 1000f, 0.05f)
        lastNs = t
        advance(dt)
        if (phys.allAsleep && stillSince == 0L) stillSince = t
        // 止まってから少し待って出す。出したあとは、滑る程度なら残し、目が変わったら消す
        // (転がりだすと途中で斜めになり "?" に変わるので、ここで消える)
        if (phys.allAsleep && t - stillSince >= 300) shown = reading()
        else if (shown != null && reading() != shown) shown = null
        renderWith(bmp, shown)
    }

    private fun reading() = phys.dice.map { if (phys.tiltDeg(it) > TILT_MAX) "?" else "${phys.topValue(it)}" }

    /** 確認用: 物理だけを seconds 秒進める(書き出しの前に転がしきる) */
    fun simulate(seconds: Float) {
        var left = seconds
        while (left > 0) { advance(min(left, 1f / 30)); left -= 1f / 30 }
    }

    fun render(bmp: Bitmap, showTotal: Boolean) = renderWith(bmp, if (showTotal) reading() else null)

    /** 確認用: 黄のサイコロが斜めに止まったことにして描く(振り直しの表示) */
    fun renderRetry(bmp: Bitmap) = renderWith(bmp, reading().mapIndexed { i, v -> if (i == 1) "?" else v })

    private fun renderWith(bmp: Bitmap, label: List<String>?) {
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        // 箱: 縁(ふたの高さ)から床(奥)までの壁を暗く、床を少し明るく
        c.drawRoundRect(RectF(1f, 1f, w - 1f, h - 1f), 48f, 48f, wallPaint)
        val floor = RectF(sx(2f, 0f), sy(2f, 0f), sx(w - 2f, 0f), sy(h - 2f, 0f))
        val fr = 46f * scale(0f)
        c.drawRoundRect(floor, fr, fr, floorPaint)
        c.drawRoundRect(floor, fr, fr, rimPaint)

        // 影(床に落ちる、真上からの光)。高いほど薄い
        for (d in phys.dice) {
            hull(d.corners, floor = true)
            shadowPaint.alpha = (150 * (1f - d.p[2] / phys.depth * 0.7f)).toInt().coerceIn(30, 150)
            c.drawPath(path, shadowPaint)
        }
        // 低いものから描く(上に乗っているサイコロが手前になる)
        val order = phys.dice.indices.sortedBy { phys.dice[it].p[2] }
        for (i in order) drawDie(c, phys.dice[i], pipColors[i % pipColors.size])

        if (label != null) drawTotal(c, label)
    }

    /**
     * 「2 + 3 + 1 + 6 = 12」。目は赤・黄・青・黒の順に、サイコロと同じ白地の札に、その色で書く。
     * ほかのサイコロや壁に寄りかかって斜めに止まったものは「?」にし、2 行目で振り直しを促す
     * (どうせ振り直すので、少しサイコロに掛かってもよい)
     */
    private fun drawTotal(c: Canvas, values: List<String>) {
        val retry = "?" in values
        val tail = if (retry) "" else " = ${values.sumOf { it.toInt() }}"
        val line1 = values.joinToString(" + ") + tail
        val line2 = "振り直してね"
        // 札の分を見込んで、画面の幅に収まる大きさにする
        totalPaint.textSize = w * 0.075f
        val pad = totalPaint.textSize * 0.25f
        fun width1() = totalPaint.measureText(line1) + values.size * pad * 2
        if (width1() + totalPaint.textSize > w * 0.96f) totalPaint.textSize *= w * 0.96f / (width1() + totalPaint.textSize)
        val th = totalPaint.textSize
        val tw = maxOf(width1(), if (retry) totalPaint.measureText(line2) else 0f)
        val lineH = th * 1.6f
        val bh = if (retry) lineH + th * 1.2f else lineH
        // 上か下の、サイコロが少ないほうに出す
        fun crowd(top: Float) = phys.dice.count { d ->
            val y = sy(d.p[1], d.p[2]); y > top - size * 0.7f && y < top + bh + size * 0.7f
        }
        val upper = h * 0.035f
        val lower = h * 0.965f - bh
        val top = if (crowd(upper) <= crowd(lower)) upper else lower
        val box = RectF(cx - tw / 2 - th * 0.5f, top, cx + tw / 2 + th * 0.5f, top + bh)
        c.drawRoundRect(box, lineH / 2, lineH / 2, totalBox)
        val mid = top + lineH / 2
        val base = mid + th * 0.36f
        var x = cx - width1() / 2
        fun put(s: String) {
            totalPaint.color = Color.WHITE
            c.drawText(s, x, base, totalPaint); x += totalPaint.measureText(s)
        }
        values.forEachIndexed { i, v ->
            if (i > 0) put(" + ")
            val dw = totalPaint.measureText(v) + pad * 2
            val tile = RectF(x, mid - th * 0.62f, x + dw, mid + th * 0.62f)
            totalPaint.color = Color.rgb(246, 246, 242)
            c.drawRoundRect(tile, th * 0.2f, th * 0.2f, totalPaint)
            totalPaint.color = pipColors[i % pipColors.size]
            c.drawText(v, x + pad, base, totalPaint)
            x += dw
        }
        if (retry) {
            totalPaint.color = Color.WHITE
            c.drawTextCentered(line2, cx, top + lineH + th * 0.82f, totalPaint)
        } else put(tail)
    }

    // ---------------------------------------------------------------- 投影
    private fun scale(z: Float) = camZ / (camZ - z) * fit
    private fun sx(x: Float, z: Float) = cx + (x - cx) * scale(z)
    private fun sy(y: Float, z: Float) = cy + (y - cy) * scale(z)

    private val hullX = FloatArray(8)
    private val hullY = FloatArray(8)
    private val hullIdx = IntArray(17)

    /** 8 つの角を画面に写した点の凸包を path に入れる。floor なら床(z=0)に落とした影の形 */
    private fun hull(pts: Array<FloatArray>, floor: Boolean) {
        for (i in 0 until 8) {
            val z = if (floor) 0f else pts[i][2]
            hullX[i] = sx(pts[i][0], z); hullY[i] = sy(pts[i][1], z)
        }
        // monotone chain
        val idx = (0 until 8).sortedWith(compareBy({ hullX[it] }, { hullY[it] }))
        var k = 0
        fun cross(o: Int, a: Int, b: Int) =
            (hullX[a] - hullX[o]) * (hullY[b] - hullY[o]) - (hullY[a] - hullY[o]) * (hullX[b] - hullX[o])
        for (i in idx) {
            while (k >= 2 && cross(hullIdx[k - 2], hullIdx[k - 1], i) <= 0) k--
            hullIdx[k++] = i
        }
        val lower = k + 1
        for (j in idx.indices.reversed()) {
            val i = idx[j]
            while (k >= lower && cross(hullIdx[k - 2], hullIdx[k - 1], i) <= 0) k--
            hullIdx[k++] = i
        }
        path.rewind()
        for (j in 0 until k - 1) {
            val i = hullIdx[j]
            if (j == 0) path.moveTo(hullX[i], hullY[i]) else path.lineTo(hullX[i], hullY[i])
        }
        path.close()
    }

    // ---------------------------------------------------------------- サイコロ
    /** 面: 局所の法線の軸と向き、面の上の 2 方向(u, v の軸)、目の数 */
    private class FaceDef(val axis: Int, val sign: Float, val u: Int, val v: Int, val pips: Int)
    private val faces = arrayOf(
        FaceDef(2, 1f, 0, 1, 1), FaceDef(2, -1f, 0, 1, 6),
        FaceDef(0, 1f, 1, 2, 2), FaceDef(0, -1f, 1, 2, 5),
        FaceDef(1, 1f, 2, 0, 3), FaceDef(1, -1f, 2, 0, 4),
    )
    /** 目の位置(面の中心から、-1〜1) */
    private val pipLayout = arrayOf(
        floatArrayOf(),
        floatArrayOf(0f, 0f),
        floatArrayOf(-1f, -1f, 1f, 1f),
        floatArrayOf(-1f, -1f, 0f, 0f, 1f, 1f),
        floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f),
        floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f, 0f, 0f),
        floatArrayOf(-1f, -1f, -1f, 0f, -1f, 1f, 1f, -1f, 1f, 0f, 1f, 1f),
    )

    private val fc = FloatArray(3)
    private val nW = FloatArray(3)
    private val uW = FloatArray(3)
    private val vW = FloatArray(3)

    private fun drawDie(c: Canvas, d: DicePhysics.Die, pipColor: Int) {
        val half = phys.half
        val sc = scale(d.p[2])
        // 外形(辺の色)。面を少し内側に描くので、辺が丸く縁取られて見える
        hull(d.corners, floor = false)
        fillPaint.pathEffect = CornerPathEffect(size * 0.16f * sc)
        fillPaint.color = shade(edgeColor, 0.8f)
        c.drawPath(path, fillPaint)

        for (f in faces) {
            for (k in 0..2) {
                nW[k] = d.r[k * 3 + f.axis] * f.sign
                uW[k] = d.r[k * 3 + f.u]
                vW[k] = d.r[k * 3 + f.v]
                fc[k] = d.p[k] + nW[k] * half
            }
            // カメラから見える面だけ
            val vx = cx - fc[0]; val vy = cy - fc[1]; val vz = camZ - fc[2]
            if (nW[0] * vx + nW[1] * vy + nW[2] * vz <= 0f) continue
            val lit = 0.6f + 0.4f * maxOf(0f, nW[0] * light[0] + nW[1] * light[1] + nW[2] * light[2])

            // 面(少し内側に縮め、角を丸める)
            val inset = half * 0.9f
            path.rewind()
            for ((j, s) in SQUARE.withIndex()) {
                val px = fc[0] + (uW[0] * s[0] + vW[0] * s[1]) * inset
                val py = fc[1] + (uW[1] * s[0] + vW[1] * s[1]) * inset
                val pz = fc[2] + (uW[2] * s[0] + vW[2] * s[1]) * inset
                if (j == 0) path.moveTo(sx(px, pz), sy(py, pz)) else path.lineTo(sx(px, pz), sy(py, pz))
            }
            path.close()
            fillPaint.pathEffect = CornerPathEffect(size * 0.14f * sc)
            fillPaint.color = shade(bodyColor, lit)
            c.drawPath(path, fillPaint)

            // 目(面の上の円を、画面に写した形で描く)
            val pr = size * (if (f.pips == 1) 0.13f else 0.085f)
            val off = size * 0.26f
            pipPaint.color = shadeColor(pipColor, lit)
            val lay = pipLayout[f.pips]
            for (p in lay.indices step 2) {
                val pu = lay[p] * off; val pv = lay[p + 1] * off
                path.rewind()
                for (a in 0 until 12) {
                    val th = a * (Math.PI / 6).toFloat()
                    val cu = pu + cos(th) * pr; val cv = pv + sin(th) * pr
                    val px = fc[0] + uW[0] * cu + vW[0] * cv
                    val py = fc[1] + uW[1] * cu + vW[1] * cv
                    val pz = fc[2] + uW[2] * cu + vW[2] * cv
                    if (a == 0) path.moveTo(sx(px, pz), sy(py, pz)) else path.lineTo(sx(px, pz), sy(py, pz))
                }
                path.close()
                c.drawPath(path, pipPaint)
            }
        }
    }

    private fun shade(rgb: FloatArray, k: Float) =
        Color.rgb((rgb[0] * k).toInt().coerceIn(0, 255), (rgb[1] * k).toInt().coerceIn(0, 255), (rgb[2] * k).toInt().coerceIn(0, 255))

    private fun shadeColor(color: Int, k: Float) =
        Color.rgb((Color.red(color) * k).toInt(), (Color.green(color) * k).toInt(), (Color.blue(color) * k).toInt())

    companion object {
        /** これより傾いて止まったサイコロは、目を読まずに振り直しを促す(度) */
        private const val TILT_MAX = 15f
        private val SQUARE = arrayOf(floatArrayOf(-1f, -1f), floatArrayOf(1f, -1f), floatArrayOf(1f, 1f), floatArrayOf(-1f, 1f))
    }
}
