// Breakout.kt
// 円形のブロック崩しの中身(Android に依存しない。手元の JVM でも動かせる)。
//   - フィールドは円。中心に芯(壊れない)、そのまわりに輪になったブロック(3 重)
//   - パドルは外周に沿って動く弧。スマホを傾けた「下」の向きにパドルが来る
//   - 外周に壁はない。パドルで受けそこねると 1 ミス(3 回で終わり、少し待って最初から)
//   - 全部壊すと次の面。面が進むと、ボールが速くなり、ブロックの輪が回りだす
// 角度は画面の座標(右が 0、下が +π/2)。長さは px、時間は秒。
package elf.monitor

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

class Breakout(val w: Float, val h: Float, seed: Long = System.nanoTime()) {
    enum class State { READY, PLAY, MISS, CLEAR, OVER }

    class Brick(val ring: Int, val r0: Float, val r1: Float, val mid: Float, val halfA: Float) {
        var alive = true
    }

    val cx = w / 2
    val cy = h / 2
    /** フィールドの半径(これより外に出たらミス) */
    val fieldR = min(w, h) / 2 - 4
    val paddleThick = 7f
    /** パドルの弧の中心線の半径 */
    val paddleR = fieldR - paddleThick / 2 - 1
    /** パドルの半分の角度 */
    val paddleHalf = 0.30f
    val ballR = 4.5f
    val coreR = 7f

    var paddleAngle = (PI / 2).toFloat()
        private set
    var ballX = 0f; private set
    var ballY = 0f; private set
    private var vx = 0f
    private var vy = 0f

    var state = State.READY; private set
    /** いまの状態になってからの秒数 */
    var stateT = 0f; private set
    var score = 0; private set
    var lives = 3; private set
    var level = 1; private set

    /** 輪ごとの回転(面が進むと回る) */
    val ringRot = FloatArray(RINGS)
    /** 面の始まり(まだ 1 度も打ち出していない)。「LEVEL n」を出す */
    var freshLevel = true; private set
    val bricks = ArrayList<Brick>()

    /** ミスしたとき・面をクリアしたときなどに呼ばれる(振動で知らせる) */
    var onEvent: (State) -> Unit = {}

    private val rnd = java.util.Random(seed)

    companion object {
        const val RINGS = 3
        /** ブロックの輪: 内側の半径、輪ごとの間隔、厚み、いちばん内側の輪の個数と、外へ増える個数 */
        private const val RING_R0 = 13f
        private const val RING_STEP = 11f
        private const val RING_THICK = 9f
        private const val RING_N0 = 6
        private const val RING_DN = 3
        /** ブロックのいちばん外の半径 */
        const val BRICKS_OUTER = RING_R0 + (RINGS - 1) * RING_STEP + RING_THICK
        /** パドルを止めておく・動かし始めるしきい値(ラジアン)。傾きの細かい揺れでパドルが震えないように */
        private const val DEAD_START = 0.07f
        private const val DEAD_STOP = 0.015f
        private const val READY_TIME = 1.5f
        private const val MISS_TIME = 1.0f
        private const val CLEAR_TIME = 2.0f
        private const val OVER_TIME = 4.0f
        /** ボールが 1 刻みで進む最大の距離(すり抜けないように) */
        private const val MAX_MOVE = 1.5f
        private val TWO_PI = (2 * PI).toFloat()

        fun wrap(a: Float): Float {
            var x = a % TWO_PI
            if (x > PI) x -= TWO_PI
            if (x < -PI) x += TWO_PI
            return x
        }
    }

    init { resetBricks(); toReady() }

    private fun resetBricks() {
        bricks.clear()
        for (ring in 0 until RINGS) {
            val r0 = RING_R0 + ring * RING_STEP
            val r1 = r0 + RING_THICK
            val n = RING_N0 + ring * RING_DN
            val gap = 2f / ((r0 + r1) / 2)
            val step = TWO_PI / n
            for (i in 0 until n) bricks += Brick(ring, r0, r1, i * step + (if (ring % 2 == 1) step / 2 else 0f), step / 2 - gap / 2)
        }
        ringRot.fill(0f)
        freshLevel = true
    }

    private val speed: Float get() = min(105f + 10f * (level - 1) + speedUp, 210f)
    private var speedUp = 0f

    private fun toReady() {
        state = State.READY; stateT = 0f; speedUp = 0f
        placeOnPaddle()
    }

    private fun placeOnPaddle() {
        val r = paddleR - paddleThick / 2 - ballR - 1
        ballX = cx + cos(paddleAngle) * r
        ballY = cy + sin(paddleAngle) * r
    }

    /**
     * dt 秒進める。target: パドルを向けたい角度(null なら今の位置のまま)。
     * auto なら、ボールを追いかける(センサーがないときの見本)
     */
    fun step(dt: Float, target: Float?, auto: Boolean = false) {
        stateT += dt
        movePaddle(dt, if (auto) autoTarget() else target)
        for (i in 0 until RINGS) {
            if (level >= 2) ringRot[i] += dt * 0.25f * (level - 1).coerceAtMost(4) * (if (i % 2 == 0) 1 else -1)
        }
        when (state) {
            State.READY -> {
                placeOnPaddle()
                if (stateT >= READY_TIME) launch()
            }
            State.PLAY -> moveBall(dt)
            State.MISS -> if (stateT >= MISS_TIME) {
                if (lives <= 0) { state = State.OVER; stateT = 0f; onEvent(State.OVER) } else toReady()
            }
            State.CLEAR -> if (stateT >= CLEAR_TIME) { level++; resetBricks(); toReady() }
            State.OVER -> if (stateT >= OVER_TIME) { score = 0; lives = 3; level = 1; resetBricks(); toReady() }
        }
    }

    private var paddleMoving = false

    private fun movePaddle(dt: Float, target: Float?) {
        if (target == null) return
        val diff = wrap(target - paddleAngle)
        // 止まっているときは少し大きくずれるまで動かさず、動き出したら目標の近くまで追う
        if (paddleMoving) { if (abs(diff) < DEAD_STOP) paddleMoving = false }
        else if (abs(diff) > DEAD_START) paddleMoving = true
        if (!paddleMoving) return
        // なめらかに追う(傾きの細かい揺れを抑える)。速すぎる回りこみは抑える
        val follow = diff * min(1f, dt / 0.06f)
        val maxStep = 9f * dt
        paddleAngle = wrap(paddleAngle + follow.coerceIn(-maxStep, maxStep))
    }

    /** 見本の操作: ボールが外周に届く位置へパドルを回す */
    private fun autoTarget(): Float {
        if (state != State.PLAY) return paddleAngle
        val dx = ballX - cx; val dy = ballY - cy
        // ボールの進む先と、パドルの円との交点
        val b = dx * vx + dy * vy
        val vv = vx * vx + vy * vy
        val c = dx * dx + dy * dy - paddleR * paddleR
        val disc = b * b - vv * c
        if (vv < 1e-3f || disc < 0) return atan2(dy, dx)
        val t = (-b + sqrt(disc)) / vv
        return atan2(dy + vy * t, dx + vx * t) + autoOffset   // 受ける位置を毎回少し変える
    }

    private var autoOffset = 0.1f

    private fun launch() {
        state = State.PLAY; stateT = 0f
        freshLevel = false
        // 中心に向けて、少し角度をずらして打ち出す
        val a = paddleAngle + PI.toFloat() + (rnd.nextFloat() - 0.5f) * 0.6f
        vx = cos(a) * speed; vy = sin(a) * speed
    }

    private fun moveBall(dt: Float) {
        val dist = hypot(vx, vy) * dt
        val n = maxOf(1, (dist / MAX_MOVE).toInt() + 1)
        val sdt = dt / n
        repeat(n) {
            if (state != State.PLAY) return
            ballX += vx * sdt; ballY += vy * sdt
            collide()
        }
    }

    private fun collide() {
        val dx = ballX - cx; val dy = ballY - cy
        val d = hypot(dx, dy)

        // 芯(壊れない)
        if (d < coreR + ballR && d > 1e-3f) {
            val nx = dx / d; val ny = dy / d
            reflect(nx, ny)
            ballX = cx + nx * (coreR + ballR); ballY = cy + ny * (coreR + ballR)
            return
        }

        // ブロック(1 刻みで 1 つまで)
        if (d < BRICKS_OUTER + ballR) {
            val ang = atan2(dy, dx)
            for (b in bricks) {
                if (!b.alive) continue
                val rot = ringRot[b.ring]
                val da = wrap(ang - (b.mid + rot))
                val cr = d.coerceIn(b.r0, b.r1)
                val ca = da.coerceIn(-b.halfA, b.halfA)
                val qa = b.mid + rot + ca
                val qx = cx + cos(qa) * cr; val qy = cy + sin(qa) * cr
                val ex = ballX - qx; val ey = ballY - qy
                val e = hypot(ex, ey)
                if (e >= ballR) continue
                val (nx, ny) = if (e > 1e-3f) ex / e to ey / e
                               else (if (d < (b.r0 + b.r1) / 2) -dx / d to -dy / d else dx / d to dy / d)
                reflect(nx, ny)
                ballX = qx + nx * ballR; ballY = qy + ny * ballR
                b.alive = false
                score += (RINGS - b.ring) * 10
                if (bricks.none { it.alive }) {
                    state = State.CLEAR; stateT = 0f; onEvent(State.CLEAR)
                }
                return
            }
        }

        // パドル(外へ向かっているときだけ)
        val outward = dx * vx + dy * vy > 0
        if (outward && d + ballR >= paddleR - paddleThick / 2 && d - ballR <= paddleR + paddleThick / 2) {
            val ang = atan2(dy, dx)
            val diff = wrap(ang - paddleAngle)
            if (abs(diff) <= paddleHalf + ballR / paddleR) {
                // 端で受けるほど、斜めに返す
                // 少しだけ揺らす(同じ所で受け続けても、同じ道筋をくり返さないように)
                val out = ang + PI.toFloat() - (diff / paddleHalf).coerceIn(-1f, 1f) * 0.9f +
                          (rnd.nextFloat() - 0.5f) * 0.16f
                speedUp += 3f
                autoOffset = (rnd.nextFloat() - 0.5f) * 0.4f
                vx = cos(out) * speed; vy = sin(out) * speed
                return
            }
        }

        if (d > fieldR + 14f) {
            lives--
            state = State.MISS; stateT = 0f
            onEvent(State.MISS)
        }
    }

    /** 法線 (nx, ny) の面で跳ね返す(近づいているときだけ) */
    private fun reflect(nx: Float, ny: Float) {
        val vn = vx * nx + vy * ny
        if (vn >= 0) return
        vx -= 2 * vn * nx; vy -= 2 * vn * ny
    }
}
