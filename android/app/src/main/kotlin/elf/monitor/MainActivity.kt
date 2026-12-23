// MainActivity.kt
// 操作画面: モニタの状態、表示の選択、開始・停止、設定、ログ。
package elf.monitor

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Typeface
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {

    companion object {
        private const val ACTION_USB_PERMISSION = "elf.monitor.USB_PERMISSION"
        private const val PICK_IMAGE = 10
        private const val REQ_CAMERA = 11
        private const val PICK_CARTS = 12
        /** 自撮りの案内の通知から開いたとき: 開いたらすぐ撮影を始める */
        const val EXTRA_SELFIE_START = "elf.selfieStart"
    }

    private lateinit var statusView: TextView
    private lateinit var deviceView: TextView
    private lateinit var faceView: TextView
    private lateinit var batteryView: TextView
    private lateinit var batteryButton: Button
    private lateinit var imageRow: View
    private lateinit var gameRow: View
    private lateinit var selfieRow: View
    private lateinit var selfieStartButton: Button
    private lateinit var selfieStopButton: Button
    private lateinit var shutterButton: Button
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var startButton: Button
    private lateinit var stopButton: Button
    private val um by lazy { getSystemService(USB_SERVICE) as UsbManager }
    private var receiverRegistered = false
    /** 前面に出たら撮影を始める(カメラはアプリが前面にあるときにしか使い始められない) */
    private var pendingSelfieStart = false

    // プレビュー(パネルの角丸も付ける)。映しているときはモニタに送っている絵そのもの、
    // 止めているときはここで描く(長押しでタイマーを 5 分進められる。モニタには影響しない)
    private lateinit var preview: ImageView
    private val previewBmp = Bitmap.createBitmap(240, 296, Bitmap.Config.ARGB_8888)
    private val previewClock = FaceClock()
    private val previewFaces by lazy { Faces.all(this, 240, 296, previewClock) }
    private var previewShown = -1
    private val ui = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            val live = DisplayService.latestFrame
            val i = Settings.faceIndex(this@MainActivity).mod(previewFaces.size)
            val toNextSecond = 1000 - System.currentTimeMillis() % 1000 + 5
            val delay: Long
            if (DisplayService.running && live != null) {
                previewMotion(false)
                preview.setImageBitmap(live)
                previewShown = -1
                // 動きのある表示は、送っている絵をこまめに映す
                delay = if (SelfieState.active || Faces.usesMotion(i) || i == Faces.GAME) 66L else toNextSecond
            } else {
                // 止めているときは、ここで描く。傾きを使う表示は、スマホの画面側から見た向きで遊べる
                previewMotion(Faces.usesMotion(i) && !DisplayService.running)
                if (i != previewShown) { previewShown = i; previewClock.offsetMs = 0; previewFaces[i].onShow() }
                previewFaces[i].draw(previewBmp, java.util.Calendar.getInstance())
                preview.setImageBitmap(previewBmp)
                preview.invalidate()
                val fm = previewFaces[i].frameMs
                delay = if (fm > 0) fm else toNextSecond
            }
            ui.postDelayed(this, delay)
        }
    }

    private var previewMotionOn = false

    /** プレビューで傾きを使う表示のあいだだけ、加速度センサーを動かす */
    private fun previewMotion(on: Boolean) {
        if (on == previewMotionOn) return
        previewMotionOn = on
        if (on) Motion.start(this, fromScreen = true) else Motion.stop()
    }

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_USB_PERMISSION) return
            if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                AppLog.add("USB の許可をもらいました")
                DisplayService.start(this@MainActivity, "ボタン")
            } else {
                AppLog.setStatus("USB の許可がもらえませんでした")
            }
        }
    }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        views.forEach { addView(it) }
    }

    private fun button(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        setOnClickListener { onClick() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.hasExtra("elf.render") == true) { renderSamples(); finish(); return }
        if (savedInstanceState == null) takeSelfieRequest(intent)
        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // 見出しはタイトルバー(アプリ名)に任せる
        deviceView = TextView(this).apply { textSize = 15f }
        statusView = TextView(this).apply { textSize = 17f; setPadding(0, pad / 2, 0, pad / 2) }
        root.addView(deviceView)
        root.addView(statusView)

        startButton = button("映す") { onStartClicked() }
        stopButton = button("止める") { DisplayService.stop(this) }
        root.addView(row(startButton, stopButton))

        faceView = TextView(this).apply { textSize = 17f; setPadding(pad / 2, 0, pad / 2, 0) }
        preview = ImageView(this).apply {
            setImageBitmap(previewBmp)
            scaleType = ImageView.ScaleType.FIT_CENTER
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, view.width * 50f / 240f)
                }
            }
        }
        val previewRow = row(preview, LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, 0, 0, 0)
            addView(faceView)
            addView(row(button("◀") { DisplayService.prev(this@MainActivity) },
                        button("▶") { DisplayService.next(this@MainActivity) }))
        })
        preview.layoutParams = LinearLayout.LayoutParams((120 * dp).toInt(), (148 * dp).toInt())
        preview.setOnLongClickListener {
            previewClock.offsetMs += 5 * 60_000L
            ui.removeCallbacks(tick); ui.post(tick)
            true
        }
        root.addView(previewRow)
        imageRow = row(button("画像を選ぶ") { pickImage() })
        root.addView(imageRow)
        gameRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(row(button("ゲームを追加") { pickCarts() }, button("選んでいるゲームを削除") { confirmDeleteCart() }))
            addView(CheckBox(this@MainActivity).apply {
                text = "ゲームの音（スマホのスピーカーから）"
                isChecked = Settings.gameSound(this@MainActivity)
                setOnCheckedChangeListener { _, on -> Game.setSoundOn(this@MainActivity, on) }
            })
            addView(TextView(this@MainActivity).apply {
                textSize = 13f
                text = "Bluetooth のゲームパッドで遊びます（このアプリを開いて、スマホの画面が点いているあいだ）。" +
                       "十字キーで移動、A が 🅾、B が ❎。START で一覧（左右で選んで A）、START 長押しでゲームのメニュー、" +
                       "SELECT で拡大のしかた（全体・2倍・等倍）。ゲームの説明にあるキーボードのキーは、Z・C・N が 🅾、X・V・M が ❎ です。" +
                       "カートは .p8.png（PICO-8 の BBS の「Cart」）か .p8 です。削除は、一覧で選んでいるゲームが消えます。"
            })
        }
        root.addView(gameRow)
        selfieStartButton = button("撮影を始める") { onSelfieStartClicked() }
        selfieStopButton = button("撮影を終える") { DisplayService.selfieStop(this) }
        shutterButton = button("シャッター") { DisplayService.shutter(this) }
        selfieRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(row(selfieStartButton, selfieStopButton, shutterButton))
            addView(CheckBox(this@MainActivity).apply {
                text = "セルフタイマー（3 秒後に撮る）"
                isChecked = Settings.selfTimer(this@MainActivity)
                setOnCheckedChangeListener { _, on ->
                    Settings.setSelfTimer(this@MainActivity, on)
                    AppLog.add("セルフタイマー: ${if (on) "オン" else "オフ"}")
                }
            })
            addView(TextView(this@MainActivity).apply {
                textSize = 13f
                text = "背面カメラの映像を、鏡のように左右を反転してモニタに映します（写真は反転しません）。撮影中は、音量ボタンがシャッターになります" +
                       "（表示の切り替えは ◀▶ で。切り替えると撮影は終わります）。スマホの画面が消えると、撮影は終わります。" +
                       "写真は「Pictures/Elf Monitor」に保存されます。"
            })
        }
        root.addView(selfieRow)
        root.addView(TextView(this).apply {
            textSize = 13f
            text = "映しているあいだは、スマホの音量ボタン（＋で次、−で前）や通知でも切り替えられます。画面が消えていても使えます。"
            setPadding(0, 0, 0, pad / 2)
        })

        root.addView(CheckBox(this).apply {
            text = "モニタをつないだら自動で映す"
            isChecked = Settings.autoStart(this@MainActivity)
            setOnCheckedChangeListener { _, on -> Settings.setAutoStart(this@MainActivity, on) }
        })
        root.addView(CheckBox(this).apply {
            text = "左右反転（モニタの絵が裏返しに映るとき）"
            isChecked = Settings.mirror(this@MainActivity)
            setOnCheckedChangeListener { _, on ->
                Settings.setMirror(this@MainActivity, on)
                AppLog.add("左右反転: ${if (on) "オン" else "オフ"}")
            }
        })
        batteryView = TextView(this).apply { textSize = 13f }
        batteryButton = button("電池の最適化を外す") { requestBatteryExemption() }
        root.addView(batteryView)
        root.addView(batteryButton)

        root.addView(row(button("ログをコピー") { copyLog() }, button("ライセンス") { showLicenses() }))
        logView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
        }
        logScroll = ScrollView(this).apply { addView(logView) }
        root.addView(logScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        // 画面の端まで描かれる(targetSdk 35 以降)ので、システムバーの分だけ内側に寄せる
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars())
            v.setPadding(pad + bars.left, pad + bars.top, pad + bars.right, pad + bars.bottom)
            insets
        }
        setContentView(root)

        val filter = IntentFilter(ACTION_USB_PERMISSION)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(permissionReceiver, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(permissionReceiver, filter)
        receiverRegistered = true

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasExtra("elf.render")) renderSamples()
        takeSelfieRequest(intent)
    }

    private fun takeSelfieRequest(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_SELFIE_START, false) != true) return
        intent.removeExtra(EXTRA_SELFIE_START)
        pendingSelfieStart = true
    }

    override fun onResume() {
        super.onResume()
        AppLog.listener = { refresh() }
        refresh()
        ui.post(tick)
        if (pendingSelfieStart) {
            pendingSelfieStart = false
            AppLog.add("通知から開きました: 撮影を始めます")
            if (!SelfieState.active) onSelfieStartClicked()
        }
    }

    override fun onPause() {
        AppLog.listener = null
        ui.removeCallbacks(tick)
        previewMotion(false)
        super.onPause()
    }

    override fun onDestroy() {
        // 確認用の書き出しで起動したときは、登録せずに閉じている
        if (receiverRegistered) unregisterReceiver(permissionReceiver)
        super.onDestroy()
    }

    private fun ignoringBatteryOptimizations() =
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun refresh() {
        val dev = UsbLink.find(um)
        deviceView.text = when {
            dev == null -> "モニタ: つながっていません"
            um.hasPermission(dev) -> "モニタ: ${dev.productName ?: "Elfcast"}（許可あり）"
            else -> "モニタ: ${dev.productName ?: "Elfcast"}（許可なし）"
        }
        statusView.text = AppLog.status
        val face = Settings.faceIndex(this).mod(Faces.names.size)
        faceView.text = Faces.names[face]
        imageRow.visibility = if (face == Faces.IMAGE) View.VISIBLE else View.GONE
        gameRow.visibility = if (face == Faces.GAME) View.VISIBLE else View.GONE
        selfieRow.visibility = if (face == Faces.SELFIE) View.VISIBLE else View.GONE
        val shooting = SelfieState.active
        selfieStartButton.isEnabled = DisplayService.running && !shooting
        selfieStopButton.isEnabled = shooting
        shutterButton.isEnabled = shooting
        // 撮影中は、スマホの画面が時間で消えないようにする(消えると撮影が終わるため)。
        // ゲームも、画面が消えるとゲームパッドの入力が届かなくなるので消さない
        if (shooting || face == Faces.GAME) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        startButton.isEnabled = !DisplayService.running
        stopButton.isEnabled = DisplayService.running
        val exempt = ignoringBatteryOptimizations()
        batteryView.text = if (exempt) "電池の最適化: 制限なし（画面が消えていても自動で始められます）"
                           else "電池の最適化: あり（画面が消えているときに自動で始められないことがあります）"
        batteryButton.visibility = if (exempt) View.GONE else View.VISIBLE
        val atBottom = !logScroll.canScrollVertically(1)
        logView.text = AppLog.text()
        if (atBottom) logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun onStartClicked() {
        val dev = UsbLink.find(um)
        if (dev == null) {
            AppLog.setStatus("モニタが見つかりません。USB-C でつないでください")
            return
        }
        if (um.hasPermission(dev)) {
            DisplayService.start(this, "ボタン")
        } else {
            AppLog.add("USB の許可を求めます")
            val pi = PendingIntent.getBroadcast(this, 0, Intent(ACTION_USB_PERMISSION).setPackage(packageName),
                                                PendingIntent.FLAG_MUTABLE)
            um.requestPermission(dev, pi)
        }
    }

    private fun onSelfieStartClicked() {
        if (!DisplayService.running) {
            AppLog.setStatus("先に「映す」でモニタに映してください")
            return
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            DisplayService.selfieStart(this)
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_CAMERA) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) DisplayService.selfieStart(this)
        else AppLog.setStatus("カメラの許可がないので、撮影できません")
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                             Uri.parse("package:$packageName")))
    }

    /**
     * 確認用: 各表示を決まった時刻の状態で files/render/ に PNG で書き出す(画面は操作しない)。
     *   adb shell am start -n io.github.msonrm.elfmonitor/elf.monitor.MainActivity --ez elf.render true
     *   adb exec-out run-as io.github.msonrm.elfmonitor cat files/render/<名前>.png > <名前>.png
     */
    private fun renderSamples() {
        val dir = java.io.File(filesDir, "render").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val clock = FaceClock()
        val faces = Faces.all(this, 240, 296, clock)
        val bmp = Bitmap.createBitmap(240, 296, Bitmap.Config.ARGB_8888)
        val now = java.util.Calendar.getInstance()
        fun out(name: String, face: Face, afterMs: Long) {
            clock.offsetMs = afterMs
            face.draw(bmp, now)
            java.io.File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val min = 60_000L
        // (名前, 表示の番号, 切り替えてからの時間)
        val samples = listOf(
            Triple("digital", 0, 0L), Triple("analog", 1, 0L), Triple("image", 2, 0L),
            Triple("timer_grace", 3, 1_000L), Triple("timer_run", 3, 5_000L + 47_000L), Triple("timer_end", 3, 5_000L + 3 * min),
            Triple("pomo_grace", 4, 1_000L), Triple("pomo_10m", 4, 5_000L + 10 * min), Triple("pomo_rest", 4, 5_000L + 27 * min),
            Triple("pomo_c3", 4, 5_000L + 75 * min), Triple("pomo_done", 4, 5_000L + 121 * min),
            Triple("selfie_idle", Faces.SELFIE, 0L),
        )
        for ((name, i, after) in samples) {
            clock.offsetMs = 0
            faces[i].onShow()
            out(name, faces[i], after)
        }
        // 自撮りのセルフタイマー中(カメラの代わりに模様を使う。撮影中は書き出さない)
        if (!SelfieState.active) {
            val fake = IntArray(240 * 296) { k ->
                val x = k % 240; val y = k / 240
                android.graphics.Color.rgb(90 + x / 3, 120 + y / 6, 170 - x / 4)
            }
            SelfieState.publish(fake, 240, 296)
            SelfieState.active = true
            for ((name, leftMs) in listOf("selfie_timer3" to 2_500L, "selfie_timer1" to 400L)) {
                SelfieState.timerEndAt = android.os.SystemClock.elapsedRealtime() + leftMs
                out(name, faces[Faces.SELFIE], 0)
            }
            SelfieState.timerEndAt = 0
            SelfieState.active = false
            SelfieState.clear()
        }
        // サイコロ: 決まった種で投げ、転がっている途中と止まったあと。スマホを立てたとき(重力が画面の下向き)
        fun save(name: String) =
            java.io.File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        for ((name, g) in listOf("dice" to floatArrayOf(0f, 0f, -Motion.G), "dice_upright" to floatArrayOf(0f, Motion.G, 0f))) {
            val dice = DiceFace(240, 296, clock, { g }, seed = 7)
            dice.onShow()
            dice.simulate(0.12f)
            if (name == "dice") { dice.render(bmp, false); save("dice_rolling") }
            dice.simulate(3f)
            dice.render(bmp, true); save(name)
            if (name == "dice") { dice.renderRetry(bmp); save("dice_retry") }
        }
        // ブロック崩し: 見本の操作で、面の始まりと、しばらく遊んだところ
        val bo = BreakoutFace(240, 296, clock, { null }, {}, seed = 3)
        bo.advance(0.5f); bo.render(bmp); save("breakout_ready")
        repeat(30 * 8) { bo.advance(1f / 30) }
        bo.render(bmp); save("breakout_play")
        // ゲーム: 拡大のしかた 3 つを、縁と 8 ドットごとの目盛りがある模様で。一覧は入っているカートで
        val pattern = IntArray(GameCore.W * GameCore.H) { k ->
            val x = k % GameCore.W; val y = k / GameCore.W
            when {
                x == 0 || y == 0 || x == GameCore.W - 1 || y == GameCore.H - 1 -> Carts.PALETTE[7]
                x % 8 == 0 || y % 8 == 0 -> Carts.PALETTE[5]
                (x / 16 + y / 16) % 2 == 0 -> Carts.PALETTE[1 + (x / 16 + y / 16 * 8) % 15]
                else -> Carts.PALETTE[0]
            }
        }
        val gf = GameFace(this, 240, 296)
        for (sc in Game.Scale.entries) {
            val c = android.graphics.Canvas(bmp)
            c.drawColor(android.graphics.Color.BLACK)
            gf.renderGame(c, pattern, sc)
            save("game_${sc.name.lowercase()}")
        }
        if (!Game.playing) { gf.draw(bmp, now); save("game_list") }
        for (i in Game.carts.indices.take(4)) {
            val c = android.graphics.Canvas(bmp)
            c.drawColor(android.graphics.Color.BLACK)
            gf.renderList(c, i, snap = true)
            save("game_list_$i")
        }
        gf.renderNotice(android.graphics.Canvas(bmp), Game.Notice("Slimeclimb",
            "582 行目: attempt to perform arithmetic on field 't' (a function value)"))
        save("game_error")
        AppLog.add("確認用の絵を書き出しました: ${dir.path}")
    }

    /** システムの写真選択ツール(Android 13 以降)で選ぶ。使えない端末ではファイルの選択画面 */
    private fun pickImage() {
        val intent = if (Build.VERSION.SDK_INT >= 33) Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*")
                     else Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
        startActivityForResult(intent, PICK_IMAGE)
    }

    @Deprecated("Activity の古い API だが、依存ライブラリなしで使える")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == PICK_CARTS && resultCode == RESULT_OK && data != null) {
            val clip = data.clipData
            val uris = if (clip != null) (0 until clip.itemCount).map { clip.getItemAt(it).uri } else listOfNotNull(data.data)
            importCarts(uris)
            return
        }
        val uri = data?.data
        if (requestCode != PICK_IMAGE || resultCode != RESULT_OK || uri == null) return
        Thread {
            try {
                ImageStore.save(this, uri)
                runOnUiThread { DisplayService.select(this, Faces.IMAGE); refresh() }
            } catch (e: Exception) {
                AppLog.setStatus("画像を読めません: ${e.message}")
            }
        }.start()
    }

    // ---------------------------------------------------------------- ゲームパッド
    private fun padOf(keyCode: Int): Game.Pad? = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT -> Game.Pad.LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> Game.Pad.RIGHT
        KeyEvent.KEYCODE_DPAD_UP -> Game.Pad.UP
        KeyEvent.KEYCODE_DPAD_DOWN -> Game.Pad.DOWN
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_X -> Game.Pad.O
        KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_Y -> Game.Pad.X
        KeyEvent.KEYCODE_BUTTON_START -> Game.Pad.START
        KeyEvent.KEYCODE_BUTTON_SELECT -> Game.Pad.SELECT
        else -> null
    }

    private fun fromPad(source: Int) =
        source and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD ||
        source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK ||
        source and InputDevice.SOURCE_DPAD == InputDevice.SOURCE_DPAD

    private fun onGameFace() = Settings.faceIndex(this).mod(Faces.names.size) == Faces.GAME

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val pad = if (fromPad(event.source)) padOf(event.keyCode) else null
        if (pad == null) return super.dispatchKeyEvent(event)
        if (!onGameFace()) {
            // ほかの表示のときは、START で「ゲーム」に切り替える。ほかのボタンはふだんどおり
            if (pad != Game.Pad.START) return super.dispatchKeyEvent(event)
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                DisplayService.select(this, Faces.GAME)
                refresh()
            }
            return true
        }
        if (event.repeatCount == 0) {
            when (event.action) {
                KeyEvent.ACTION_DOWN -> Game.press(pad, true)
                KeyEvent.ACTION_UP -> Game.press(pad, false)
            }
        }
        return true
    }

    /** スティックと、十字キーを軸で送ってくるゲームパッド(HAT)。いま倒している向きをボタンに直す */
    private var stickDirs = emptySet<Game.Pad>()

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (!onGameFace() || event.action != MotionEvent.ACTION_MOVE ||
            event.source and InputDevice.SOURCE_JOYSTICK != InputDevice.SOURCE_JOYSTICK) {
            return super.dispatchGenericMotionEvent(event)
        }
        val x = event.getAxisValue(MotionEvent.AXIS_HAT_X).let { if (it != 0f) it else event.getAxisValue(MotionEvent.AXIS_X) }
        val y = event.getAxisValue(MotionEvent.AXIS_HAT_Y).let { if (it != 0f) it else event.getAxisValue(MotionEvent.AXIS_Y) }
        val now = buildSet {
            if (x < -0.5f) add(Game.Pad.LEFT)
            if (x > 0.5f) add(Game.Pad.RIGHT)
            if (y < -0.5f) add(Game.Pad.UP)
            if (y > 0.5f) add(Game.Pad.DOWN)
        }
        for (p in stickDirs - now) Game.press(p, false)
        for (p in now - stickDirs) Game.press(p, true)
        stickDirs = now
        return true
    }

    /** カートを選ぶ(いくつでも)。.p8.png は画像、.p8 は文字のファイルなので、種類は問わない */
    private fun pickCarts() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        startActivityForResult(intent, PICK_CARTS)
    }

    /** 一覧で選んでいるカート(モニタやプレビューに出ているもの)を、確かめてから消す */
    private fun confirmDeleteCart() {
        val f = Game.selectedCart()
        if (f == null) { AppLog.setStatus("削除するゲームがありません"); return }
        val info = Carts.info(f)
        android.app.AlertDialog.Builder(this)
            .setTitle("ゲームを削除")
            .setMessage("「${info.title}」（${f.name}）を削除しますか？\nゲームの保存データは残ります。")
            .setPositiveButton("削除") { _, _ -> Game.delete(f); refresh() }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun importCarts(uris: List<Uri>) = Thread {
        var last: java.io.File? = null
        for (u in uris) {
            try { last = Carts.import(this, u) }
            catch (e: Exception) { AppLog.setStatus("ゲームを入れられません: ${e.message}") }
        }
        Game.refreshCarts(select = last)
        runOnUiThread { refresh() }
    }.start()

    /** 表示「ゲーム」で使っている fake-08 などのライセンス文(assets/third_party_licenses.txt) */
    private fun showLicenses() {
        val text = try { assets.open("third_party_licenses.txt").bufferedReader().use { it.readText() } }
                   catch (e: Exception) { "読めません: ${e.message}" }
        val view = TextView(this).apply {
            this.text = text
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("使っているソフトウェア")
            .setView(ScrollView(this).apply { addView(view) })
            .setPositiveButton("閉じる", null)
            .show()
    }

    private fun copyLog() {
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("Elf Monitor のログ", AppLog.text()))
    }
}
