// Motion.kt
// スマホの傾きと揺れ(加速度センサー)を、モニタから見た向きに直して渡す。
// サイコロやブロック崩しが使う。使う表示のあいだだけセンサーを動かす(電池のため)。
//
// 向き: モニタを見ている人から見て、右が +X、下が +Y、手前(見ている人の側)が +Z。
// 値は「見かけの重力」(m/s²): 静かに持てば重力そのもの、振ればその揺れが足される。
// 加速度センサーの値 f(重力の反対向き + 動き)と見かけの重力は符号が逆だが、
// モニタはスマホの背面に付くので X と Z も裏返り、結局 X と Y と Z の符号は
//   背面のモニタから見るとき: (fx, fy, fz)
//   スマホの画面から見るとき: (-fx, fy, -fz)   ← 操作画面のプレビューで遊ぶとき
// になる(Y はどちらも、スマホの上が「上」)。
package elf.monitor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock

object Motion {
    /** 地球の重力(m/s²)。センサーがないときは、モニタを上に向けて置いた状態とみなす */
    const val G = 9.81f

    @Volatile private var latest: FloatArray? = null
    @Volatile private var at = 0L
    @Volatile private var front = false
    private var users = 0
    private var manager: SensorManager? = null

    /** いまの見かけの重力(X, Y, Z)。センサーが止まっている・古い(0.5 秒以上)ときは null */
    fun read(): FloatArray? = latest?.takeIf { SystemClock.elapsedRealtime() - at < 500 }

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val v = e.values
            latest = if (front) floatArrayOf(-v[0], v[1], -v[2]) else floatArrayOf(v[0], v[1], v[2])
            at = SystemClock.elapsedRealtime()
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    /**
     * センサーを動かす(メインスレッドで呼ぶ)。start と stop は対にする。
     * fromScreen: スマホの画面側から見る(操作画面のプレビュー)なら true
     */
    fun start(ctx: Context, fromScreen: Boolean) {
        front = fromScreen
        if (users++ > 0) return
        val sm = ctx.getSystemService(SensorManager::class.java) ?: return
        val s = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: run {
            AppLog.add("加速度センサーがありません")
            return
        }
        manager = sm
        sm.registerListener(listener, s, SensorManager.SENSOR_DELAY_GAME)
    }

    fun stop() {
        if (users == 0 || --users > 0) return
        manager?.unregisterListener(listener)
        manager = null
        latest = null
    }
}
