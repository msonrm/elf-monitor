// DicePhysics.kt
// サイコロの物理(Android に依存しない。手元の JVM でも動かせる)。
// モニタを「ガラスのふたが付いた浅い箱」に見立て、立方体のサイコロを箱の中で転がす。
//   - 長さの単位は画面の px、時間は秒。重力は「見かけの重力」(Motion)を px/s² にしたもの
//   - 箱: 床 z=0、ふた z=depth、壁は角の丸い長方形(パネルの角丸に合わせる)
//   - 当たり: サイコロの角(8 個)と、床・ふた・壁、ほかのサイコロ(箱として)。撃力で跳ね返し、摩擦をかける
//   - 立方体の慣性モーメントは向きによらない(スカラー)ので、回転の計算が簡単になる
//   - 止まったサイコロは眠らせる(揺れを抑え、電池も食わない)。傾きが変わるか、ぶつかると起きる
package elf.monitor

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

class DicePhysics(
    val w: Float, val h: Float,
    /** サイコロの一辺(px) */
    val size: Float,
    /** 壁の角の丸み(px) */
    val cornerR: Float,
    count: Int,
    seed: Long,
) {
    val half = size / 2
    /** 箱の深さ。サイコロが空中で回れるよう、一辺の 2 倍以上にする(立方体が回るには約 1.4 倍が要る) */
    var depth = size * 2.6f
    /** 摩擦係数。小さいと、少し傾けただけで滑る */
    var friction = 0.6f
    /** 壁(ガラス)とサイコロどうしの摩擦。小さくして、寄りかかったまま止まりにくくする */
    var wallFriction = 0.15f
    var pairFriction = 0.2f
    private val margin = 2f
    private val x0 = margin; private val x1 = w - margin
    private val y0 = margin; private val y1 = h - margin
    private val rc = cornerR

    private val rnd = java.util.Random(seed)

    class Die {
        val p = FloatArray(3)
        val v = FloatArray(3)
        /** 向き(四元数 w, x, y, z) */
        val q = floatArrayOf(1f, 0f, 0f, 0f)
        /** 角速度(ワールド座標) */
        val om = FloatArray(3)
        /** 回転行列(行優先)。列 i がサイコロの軸 i のワールドでの向き */
        val r = FloatArray(9)
        /** 角(8 個)のワールド座標 */
        val corners = Array(8) { FloatArray(3) }
        /** 辺の中点(12 個)。サイコロどうしの当たりで、角に加えて調べる */
        val edges = Array(12) { FloatArray(3) }
        var still = 0f
        var asleep = false
    }

    val dice = Array(count) { Die() }

    // 質量 1、慣性モーメント size²/6
    private val invI = 6f / (size * size)

    companion object {
        const val SUBSTEP = 1f / 500
        private const val ITER = 10
        private const val RESTITUTION = 0.35f
        /** これより遅くぶつかったときは跳ねない(px/s) */
        private const val BOUNCE_MIN = 120f
        /** これより速くぶつかったら、ランダムに回す(px/s) */
        private const val KICK_MIN = 500f
        /** 接触を拾い始める距離(px)。離れていても、このすき間を 1 刻みで詰める速さまでは近づける */
        private const val SLOP = 3f
        private const val SLEEP_SPEED = 40f
        private const val SLEEP_TIME = 0.4f
        /** 寝ているサイコロを起こす撃力 */
        private const val WAKE_J = 40f
        /** 局所座標での角の符号 */
        private val CORNER_SIGNS = Array(8) { i ->
            floatArrayOf(if (i and 1 == 0) -1f else 1f, if (i and 2 == 0) -1f else 1f, if (i and 4 == 0) -1f else 1f)
        }
        /** 局所座標での辺の中点の符号(どれか 1 つの軸が 0) */
        private val EDGE_SIGNS = Array(12) { i ->
            val zero = i / 4
            val a = if (i and 1 == 0) -1f else 1f
            val b = if (i and 2 == 0) -1f else 1f
            when (zero) { 0 -> floatArrayOf(0f, a, b); 1 -> floatArrayOf(a, 0f, b); else -> floatArrayOf(a, b, 0f) }
        }
    }

    init {
        // 2x2 に並べ、目の向きはばらばらに(面は床にぴったり)
        val cols = 2
        dice.forEachIndexed { i, d ->
            d.p[0] = w / 2 + (i % cols - 0.5f) * size * 1.6f
            d.p[1] = h / 2 + (i / cols - 0.5f) * size * 1.6f
            d.p[2] = half
            randomFlat(d)
            update(d)
        }
    }

    val allAsleep: Boolean get() = dice.all { it.asleep }

    /** 向きを 24 通りの「面が床に付く向き」のどれかに(どの面が上になるかは均等に) */
    private fun randomFlat(d: Die) {
        d.q[0] = 1f; d.q[1] = 0f; d.q[2] = 0f; d.q[3] = 0f
        val right = (Math.PI / 2).toFloat()
        when (rnd.nextInt(6)) {           // 上(+Z)に向ける面
            1 -> rotateWorld(d, 0, right)
            2 -> rotateWorld(d, 0, 2 * right)
            3 -> rotateWorld(d, 0, 3 * right)
            4 -> rotateWorld(d, 1, right)
            5 -> rotateWorld(d, 1, 3 * right)
        }
        repeat(rnd.nextInt(4)) { rotateWorld(d, 2, right) }
    }

    private fun rotateWorld(d: Die, axis: Int, angle: Float) {
        val s = kotlin.math.sin(angle / 2); val c = kotlin.math.cos(angle / 2)
        val a = floatArrayOf(c, 0f, 0f, 0f).also { it[1 + axis] = s }
        quatMul(a, d.q, d.q)
    }

    /** サイコロを投げる(すべて起こして、ばらばらに速さと回転を与える) */
    fun throwAll(strength: Float = 1f) {
        for (d in dice) {
            d.asleep = false; d.still = 0f
            d.v[0] = (rnd.nextFloat() - 0.5f) * 2400f * strength
            d.v[1] = (rnd.nextFloat() - 0.5f) * 2400f * strength
            d.v[2] = (600f + rnd.nextFloat() * 700f) * strength
            for (k in 0..2) d.om[k] = (rnd.nextFloat() - 0.5f) * 90f * strength
        }
    }

    fun wakeAll() { for (d in dice) { d.asleep = false; d.still = 0f } }

    /** total 秒ぶん進める。g: 見かけの重力(px/s²、X 右・Y 下・Z 手前) */
    fun step(total: Float, g: FloatArray) {
        var t = total
        while (t > 1e-6f) {
            val dt = min(t, SUBSTEP)
            substep(dt, g)
            t -= dt
        }
        for (d in dice) {
            if (d.asleep) continue
            val speed = len(d.v) + len(d.om) * half
            if (speed < SLEEP_SPEED) d.still += total else d.still = 0f
            if (d.still > SLEEP_TIME) {
                d.asleep = true
                d.v.fill(0f); d.om.fill(0f)
            }
        }
    }

    private var dt = SUBSTEP

    private fun substep(dt: Float, g: FloatArray) {
        this.dt = dt
        for (d in dice) {
            if (d.asleep) { d.v.fill(0f); d.om.fill(0f); continue }
            for (k in 0..2) d.v[k] += g[k] * dt
            // 空気と転がりの抵抗(止まりやすくする)
            val lin = 1f - 0.2f * dt
            val ang = 1f - 0.8f * dt
            for (k in 0..2) { d.v[k] *= lin; d.om[k] *= ang }
        }
        // 速さの補正(当たりの撃力)。箱との当たりは、この刻みのあいだ撃力をためて解く
        accN.fill(0f); accT.fill(0f)
        for (iter in 0 until ITER) {
            val bounce = iter == 0
            for ((di, d) in dice.withIndex()) {
                if (d.asleep) continue
                for ((ci, c) in d.corners.withIndex()) {
                    val n = boundary(c)
                    for (k in 0 until n) hitBox(d, (di * 8 + ci) * 4 + k, c, k, bnPen[k], bounce)
                }
            }
            for (i in dice.indices) for (j in i + 1 until dice.size) {
                val a = dice[i]; val b = dice[j]
                if (a.asleep && b.asleep) continue
                pairContacts(a, b, bounce)
                pairContacts(b, a, bounce)
                sphereContact(a, b)
            }
        }
        // 位置を進める
        for (d in dice) {
            if (d.asleep) continue
            for (k in 0..2) d.p[k] += d.v[k] * dt
            integrateRotation(d, dt)
            update(d)
        }
        // めり込みを押し戻す
        for (d in dice) if (!d.asleep) pushOutOfBox(d)
        for (i in dice.indices) for (j in i + 1 until dice.size) separate(dice[i], dice[j])
    }

    // ---------------------------------------------------------------- 箱との当たり
    private val bnN = FloatArray(3 * 4)
    private val bnPen = FloatArray(4)
    private val bnId = IntArray(4)

    /** 点 c が箱の外側にはみ出している(あるいは触れそうな)面を調べ、法線とめり込みを bnN, bnPen に入れる。個数を返す */
    private fun boundary(c: FloatArray): Int {
        var n = 0
        fun add(id: Int, nx: Float, ny: Float, nz: Float, pen: Float) {
            if (pen < -SLOP) return
            bnN[n * 3] = nx; bnN[n * 3 + 1] = ny; bnN[n * 3 + 2] = nz
            bnPen[n] = pen; bnId[n] = id
            n++
        }
        val x = c[0]; val y = c[1]; val z = c[2]
        add(0, 0f, 0f, 1f, -z)
        add(1, 0f, 0f, -1f, z - depth)
        val inCornerX = x < x0 + rc || x > x1 - rc
        val inCornerY = y < y0 + rc || y > y1 - rc
        if (inCornerX && inCornerY) {
            val ccx = if (x < x0 + rc) x0 + rc else x1 - rc
            val ccy = if (y < y0 + rc) y0 + rc else y1 - rc
            val dx = ccx - x; val dy = ccy - y
            val dist = sqrt(dx * dx + dy * dy)
            if (dist > 1e-4f) add(6 + (if (x < ccx) 0 else 1) + (if (y < ccy) 0 else 2), dx / dist, dy / dist, 0f, dist - rc)
        } else {
            add(2, 1f, 0f, 0f, x0 - x)
            add(3, -1f, 0f, 0f, x - x1)
            add(4, 0f, 1f, 0f, y0 - y)
            add(5, 0f, -1f, 0f, y - y1)
        }
        return n
    }

    private val pushBest = FloatArray(10)
    private val pushN = FloatArray(30)

    private fun pushOutOfBox(d: Die) {
        pushBest.fill(0f)
        for (c in d.corners) {
            val n = boundary(c)
            for (k in 0 until n) {
                val id = bnId[k]
                if (bnPen[k] > pushBest[id]) {
                    pushBest[id] = bnPen[k]
                    for (m in 0..2) pushN[id * 3 + m] = bnN[k * 3 + m]
                }
            }
        }
        var moved = false
        for (id in 0 until 10) {
            val pen = pushBest[id]
            if (pen <= 0f) continue
            for (m in 0..2) d.p[m] += pushN[id * 3 + m] * pen * 0.8f
            moved = true
        }
        if (moved) update(d)
    }

    // ---------------------------------------------------------------- サイコロどうし
    private val local = FloatArray(3)
    private val pairN = FloatArray(3)

    /** a の角が b の中に入っていたら、b の面の向きに押し返す */
    private fun pairContacts(a: Die, b: Die, bounce: Boolean) {
        for (k in 0 until 20) {
            val c = if (k < 8) a.corners[k] else a.edges[k - 8]
            if (!toLocal(b, c, local)) continue
            if (!insideNormal(b, local, pairN)) continue
            if (a.asleep) {
                // 寝ている側は動かない相手として扱う(向きを逆にして、起きている b に撃力をかける)
                for (m in 0..2) pairN[m] = -pairN[m]
                hit(b, a, c, pairN, 0, lastPen, if (bounce) RESTITUTION else 0f)
            } else hit(a, b, c, pairN, 0, lastPen, if (bounce) RESTITUTION else 0f)
        }
    }

    private val mid = FloatArray(3)

    /**
     * 角や辺の中点が入らない当たり(辺どうしが交差するとき)の備え: 内接球が触れたら、中心を結ぶ向きに押し返す。
     * 重なっていない立方体どうしの中心は一辺以上離れているので、早すぎる当たりにはならない
     */
    private fun sphereContact(a: Die, b: Die) {
        val dx = a.p[0] - b.p[0]; val dy = a.p[1] - b.p[1]; val dz = a.p[2] - b.p[2]
        val dist = sqrt(dx * dx + dy * dy + dz * dz)
        if (dist > size + SLOP || dist < 1e-4f) return
        pairN[0] = dx / dist; pairN[1] = dy / dist; pairN[2] = dz / dist
        for (m in 0..2) mid[m] = (a.p[m] + b.p[m]) / 2
        if (a.asleep) {
            for (m in 0..2) pairN[m] = -pairN[m]
            hit(b, a, mid, pairN, 0, size - dist, 0f)
        } else hit(a, b, mid, pairN, 0, size - dist, 0f)
    }

    /** c を b の局所座標にする。明らかに遠ければ false */
    private fun toLocal(b: Die, c: FloatArray, out: FloatArray): Boolean {
        val dx = c[0] - b.p[0]; val dy = c[1] - b.p[1]; val dz = c[2] - b.p[2]
        val lim = half + SLOP
        if (abs(dx) > lim * 1.8f || abs(dy) > lim * 1.8f || abs(dz) > lim * 1.8f) return false
        val r = b.r
        out[0] = r[0] * dx + r[3] * dy + r[6] * dz
        out[1] = r[1] * dx + r[4] * dy + r[7] * dz
        out[2] = r[2] * dx + r[5] * dy + r[8] * dz
        return abs(out[0]) < lim && abs(out[1]) < lim && abs(out[2]) < lim
    }

    /** 局所座標 l が箱の中なら、いちばん近い面の外向き法線(ワールド)を n に、めり込みを lastPen に入れて true */
    private fun insideNormal(b: Die, l: FloatArray, n: FloatArray): Boolean {
        var axis = 0
        var pen = half + SLOP - abs(l[0])
        for (k in 1..2) {
            val p = half + SLOP - abs(l[k])
            if (p < pen) { pen = p; axis = k }
        }
        if (pen < 0) return false
        val s = if (l[axis] >= 0) 1f else -1f
        n[0] = b.r[axis] * s; n[1] = b.r[3 + axis] * s; n[2] = b.r[6 + axis] * s
        lastPen = pen - SLOP
        return true
    }
    private var lastPen = 0f

    private val sepN = FloatArray(3)

    private fun separate(a: Die, b: Die) {
        if (a.asleep && b.asleep) return
        // 角のめり込み(深いものだけ押し戻す)
        var best = 0f
        for ((p, q) in arrayOf(a to b, b to a)) for (k in 0 until 20) {
            val c = if (k < 8) p.corners[k] else p.edges[k - 8]
            if (!toLocal(q, c, local) || !insideNormal(q, local, pairN)) continue
            if (lastPen > best) {
                best = lastPen
                val s = if (p === a) 1f else -1f
                for (m in 0..2) sepN[m] = pairN[m] * s
            }
        }
        // 角が入らない「辺どうし」の重なりの備え: 内接球が重なったら中心を離す
        val dx = a.p[0] - b.p[0]; val dy = a.p[1] - b.p[1]; val dz = a.p[2] - b.p[2]
        val dist = sqrt(dx * dx + dy * dy + dz * dz)
        if (dist < size * 0.98f && dist > 1e-4f && size * 0.98f - dist > best) {
            best = size * 0.98f - dist
            sepN[0] = dx / dist; sepN[1] = dy / dist; sepN[2] = dz / dist
        }
        if (best <= 0f) return
        val wa = if (a.asleep) 0f else 1f
        val wb = if (b.asleep) 0f else 1f
        val sum = wa + wb
        if (sum == 0f) return
        for (m in 0..2) {
            a.p[m] += sepN[m] * best * 0.8f * wa / sum
            b.p[m] -= sepN[m] * best * 0.8f * wb / sum
        }
        if (wa > 0) update(a)
        if (wb > 0) update(b)
    }

    // ---------------------------------------------------------------- 撃力
    private val ra = FloatArray(3)
    private val rb = FloatArray(3)
    private val vrel = FloatArray(3)
    private val tmp = FloatArray(3)
    private val tan = FloatArray(3)

    // 箱との当たりごとに、この刻みでかけた撃力(法線、接線 3 成分)と、目標の離れる速さ
    private val accN = FloatArray(dice.size * 8 * 4)
    private val accT = FloatArray(dice.size * 8 * 4 * 3)
    private val goal = FloatArray(dice.size * 8 * 4)

    /**
     * サイコロ d の角 c が箱に当たる(法線は bnN の k 番目)。撃力を刻みのあいだためて、合計が負にならないように解く。
     * 摩擦も合計を μ × 法線の撃力までに抑える。こうすると、床に置いたサイコロが少し傾けただけで滑ることがない
     * (1 回ごとに打ち切ると、止まっているサイコロには摩擦がほとんどかからない)
     */
    private fun hitBox(d: Die, idx: Int, c: FloatArray, k: Int, pen: Float, first: Boolean) {
        val nx = bnN[k * 3]; val ny = bnN[k * 3 + 1]; val nz = bnN[k * 3 + 2]
        for (m in 0..2) ra[m] = c[m] - d.p[m]
        pointVel(d, ra, vrel)
        val vn = vrel[0] * nx + vrel[1] * ny + vrel[2] * nz
        if (first) {
            // 速くぶつかったら跳ね返す。そうでなければ、すき間を 1 刻みで詰める速さまでは近づいてよい
            goal[idx] = if (vn < -BOUNCE_MIN && pen > -1f) -RESTITUTION * vn
                        else if (pen < 0f) pen / dt else 0f
        }
        val kn = 1f + crossSq(ra, nx, ny, nz) * invI
        val old = accN[idx]
        accN[idx] = maxOf(old + (goal[idx] - vn) / kn, 0f)
        val jn = accN[idx] - old
        if (jn != 0f) applyImpulse(d, ra, nx * jn, ny * jn, nz * jn)
        if (first && goal[idx] > 0f && vn < -KICK_MIN) kick(d, -vn, nz)
        if (accN[idx] == 0f && accT[idx * 3] == 0f && accT[idx * 3 + 1] == 0f && accT[idx * 3 + 2] == 0f) return
        // 摩擦
        pointVel(d, ra, vrel)
        val vn2 = vrel[0] * nx + vrel[1] * ny + vrel[2] * nz
        for (m in 0..2) tan[m] = vrel[m] - vn2 * bnN[k * 3 + m]
        val tl = len(tan)
        if (tl < 1e-4f) return
        val kt = 1f + crossSq(ra, tan[0] / tl, tan[1] / tl, tan[2] / tl) * invI
        val o = idx * 3
        val ox = accT[o]; val oy = accT[o + 1]; val oz = accT[o + 2]
        var ax = ox - tan[0] / kt; var ay = oy - tan[1] / kt; var az = oz - tan[2] / kt
        val al = sqrt(ax * ax + ay * ay + az * az)
        val lim = (if (abs(nz) > 0.5f) friction else wallFriction) * accN[idx]
        if (al > lim) { val f = lim / al; ax *= f; ay *= f; az *= f }
        accT[o] = ax; accT[o + 1] = ay; accT[o + 2] = az
        applyImpulse(d, ra, ax - ox, ay - oy, az - oz)
    }

    /**
     * サイコロどうしが点 c でぶつかる(b が寝ていれば動かない)。法線 n(b から a へ)は ns[off..off+2]、めり込みは pen
     * (負ならすき間)。すき間を 1 刻みで詰めるより速く近づいているときだけ、跳ね返し(e)と摩擦の撃力をかける
     */
    private fun hit(a: Die, b: Die?, c: FloatArray, ns: FloatArray, off: Int, pen: Float, e: Float) {
        val nx = ns[off]; val ny = ns[off + 1]; val nz = ns[off + 2]
        val bStatic = b == null || b.asleep
        for (k in 0..2) ra[k] = c[k] - a.p[k]
        pointVel(a, ra, vrel)
        if (b != null) {
            for (k in 0..2) rb[k] = c[k] - b.p[k]
            if (!bStatic) {
                pointVel(b, rb, tmp)
                for (k in 0..2) vrel[k] -= tmp[k]
            }
        }
        val vn = vrel[0] * nx + vrel[1] * ny + vrel[2] * nz
        val gapVel = if (pen < 0f) -pen / dt else 0f
        if (vn >= -gapVel) return
        val kn = 1f + crossSq(ra, nx, ny, nz) * invI +
                 (if (!bStatic) 1f + crossSq(rb, nx, ny, nz) * invI else 0f)
        val target = if (e > 0f && vn < -BOUNCE_MIN && pen > -1f) -e * vn else -gapVel
        val jn = (target - vn) / kn
        applyImpulse(a, ra, nx * jn, ny * jn, nz * jn)
        if (target > 0f && vn < -KICK_MIN) kick(a, -vn, nz)
        if (b != null) {
            if (!bStatic) applyImpulse(b, rb, -nx * jn, -ny * jn, -nz * jn)
            else if (b.asleep && jn > WAKE_J) { b.asleep = false; b.still = 0f }
        }
        // 摩擦(接線方向の滑りを止める向き、最大で μ・jn)
        for (k in 0..2) tan[k] = vrel[k] - vn * ns[off + k]
        val tl = len(tan)
        if (tl < 1e-3f) return
        val tx = tan[0] / tl; val ty = tan[1] / tl; val tz = tan[2] / tl
        val kt = 1f + crossSq(ra, tx, ty, tz) * invI +
                 (if (!bStatic) 1f + crossSq(rb!!, tx, ty, tz) * invI else 0f)
        val jt = min(tl / kt, (if (b == null) friction else pairFriction) * jn)
        applyImpulse(a, ra, -tx * jt, -ty * jt, -tz * jt)
        if (b != null && !bStatic) applyImpulse(b, rb, tx * jt, ty * jt, tz * jt)
    }

    /**
     * 強くぶつかったときに、少しランダムに回して跳ねさせる。本物のサイコロは角が丸く面もわずかに不ぞろいなので、
     * 平らな面どうしでぶつかっても転がる。これがないと、振っても滑るだけで目が変わらない
     */
    var kickSpin = 0.08f
    var kickHop = 0.25f

    private fun kick(d: Die, speed: Float, nz: Float) {
        val k = min(speed, 3000f)
        for (m in 0..2) d.om[m] += (rnd.nextFloat() - 0.5f) * k * kickSpin
        // 跳ねる向き: ふたに当たったら下へ、ほか(床・壁)は上へ
        d.v[2] += rnd.nextFloat() * k * kickHop * (if (nz < -0.5f) -1f else 1f)
    }

    private fun pointVel(d: Die, r: FloatArray, out: FloatArray) {
        val o = d.om
        out[0] = d.v[0] + o[1] * r[2] - o[2] * r[1]
        out[1] = d.v[1] + o[2] * r[0] - o[0] * r[2]
        out[2] = d.v[2] + o[0] * r[1] - o[1] * r[0]
    }

    /** |r × n|² */
    private fun crossSq(r: FloatArray, nx: Float, ny: Float, nz: Float): Float {
        val cx = r[1] * nz - r[2] * ny
        val cy = r[2] * nx - r[0] * nz
        val cz = r[0] * ny - r[1] * nx
        return cx * cx + cy * cy + cz * cz
    }

    private fun applyImpulse(d: Die, r: FloatArray, jx: Float, jy: Float, jz: Float) {
        d.v[0] += jx; d.v[1] += jy; d.v[2] += jz
        d.om[0] += (r[1] * jz - r[2] * jy) * invI
        d.om[1] += (r[2] * jx - r[0] * jz) * invI
        d.om[2] += (r[0] * jy - r[1] * jx) * invI
    }

    // ---------------------------------------------------------------- 向き
    private val dq = FloatArray(4)

    private fun integrateRotation(d: Die, dt: Float) {
        // q += 0.5 * (0, ω) * q * dt
        dq[0] = 0f; dq[1] = d.om[0]; dq[2] = d.om[1]; dq[3] = d.om[2]
        val q = d.q
        val w = -dq[1] * q[1] - dq[2] * q[2] - dq[3] * q[3]
        val x = dq[1] * q[0] + dq[2] * q[3] - dq[3] * q[2]
        val y = -dq[1] * q[3] + dq[2] * q[0] + dq[3] * q[1]
        val z = dq[1] * q[2] - dq[2] * q[1] + dq[3] * q[0]
        q[0] += 0.5f * dt * w; q[1] += 0.5f * dt * x; q[2] += 0.5f * dt * y; q[3] += 0.5f * dt * z
        val l = sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3])
        for (k in 0..3) q[k] /= l
    }

    /** 回転行列と角の位置を、いまの p と q から計算し直す */
    fun update(d: Die) {
        val (w, x, y, z) = d.q
        val r = d.r
        r[0] = 1 - 2 * (y * y + z * z); r[1] = 2 * (x * y - w * z);     r[2] = 2 * (x * z + w * y)
        r[3] = 2 * (x * y + w * z);     r[4] = 1 - 2 * (x * x + z * z); r[5] = 2 * (y * z - w * x)
        r[6] = 2 * (x * z - w * y);     r[7] = 2 * (y * z + w * x);     r[8] = 1 - 2 * (x * x + y * y)
        for (i in 0 until 8) {
            val s = CORNER_SIGNS[i]
            val lx = s[0] * half; val ly = s[1] * half; val lz = s[2] * half
            val c = d.corners[i]
            c[0] = d.p[0] + r[0] * lx + r[1] * ly + r[2] * lz
            c[1] = d.p[1] + r[3] * lx + r[4] * ly + r[5] * lz
            c[2] = d.p[2] + r[6] * lx + r[7] * ly + r[8] * lz
        }
        for (i in 0 until 12) {
            val s = EDGE_SIGNS[i]
            val lx = s[0] * half; val ly = s[1] * half; val lz = s[2] * half
            val c = d.edges[i]
            c[0] = d.p[0] + r[0] * lx + r[1] * ly + r[2] * lz
            c[1] = d.p[1] + r[3] * lx + r[4] * ly + r[5] * lz
            c[2] = d.p[2] + r[6] * lx + r[7] * ly + r[8] * lz
        }
    }

    /** 見ている人(+Z)に向いている面の目。軸 +X=2, -X=5, +Y=3, -Y=4, +Z=1, -Z=6 */
    fun topValue(d: Die): Int {
        var axis = 0
        for (k in 1..2) if (abs(d.r[6 + k]) > abs(d.r[6 + axis])) axis = k
        val pos = d.r[6 + axis] > 0
        return when (axis) { 0 -> if (pos) 2 else 5; 1 -> if (pos) 3 else 4; else -> if (pos) 1 else 6 }
    }

    /** 見ている人に向いた面の傾き(度)。ほかのサイコロや壁に寄りかかって止まると大きくなる */
    fun tiltDeg(d: Die): Float {
        var m = 0f
        for (k in 0..2) m = maxOf(m, abs(d.r[6 + k]))
        return Math.toDegrees(kotlin.math.acos(m.coerceAtMost(1f).toDouble())).toFloat()
    }

    private fun quatMul(a: FloatArray, b: FloatArray, out: FloatArray) {
        val w = a[0] * b[0] - a[1] * b[1] - a[2] * b[2] - a[3] * b[3]
        val x = a[0] * b[1] + a[1] * b[0] + a[2] * b[3] - a[3] * b[2]
        val y = a[0] * b[2] - a[1] * b[3] + a[2] * b[0] + a[3] * b[1]
        val z = a[0] * b[3] + a[1] * b[2] - a[2] * b[1] + a[3] * b[0]
        out[0] = w; out[1] = x; out[2] = y; out[3] = z
    }

    private fun len(v: FloatArray) = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
}

/**
 * 加速度センサーの値から、サイコロにかける重力を作る。
 * ゆっくりした成分(傾き)はそのまま、速い成分(揺れ)は強める。ただし手で傾けたときの小さな揺れまで
 * 強めると、少し傾けただけで滑りだすので、dead(m/s²)までの揺れは捨て、それを超えた分だけを強める。
 */
class ShakeFilter(var gain: Float = 6f, var dead: Float = 1.5f, private val tau: Float = 0.12f) {
    private val low = floatArrayOf(0f, 0f, -9.81f)

    /** raw: 見かけの重力(m/s²)。out: 同じ単位で、サイコロにかける重力 */
    fun apply(raw: FloatArray, dt: Float, out: FloatArray) {
        val a = 1f - kotlin.math.exp(-dt / tau)
        for (k in 0..2) low[k] += (raw[k] - low[k]) * a
        val fx = raw[0] - low[0]; val fy = raw[1] - low[1]; val fz = raw[2] - low[2]
        val f = sqrt(fx * fx + fy * fy + fz * fz)
        val s = if (f > dead) 1f + (gain - 1f) * (f - dead) / f else 1f
        out[0] = low[0] + fx * s; out[1] = low[1] + fy * s; out[2] = low[2] + fz * s
    }
}
