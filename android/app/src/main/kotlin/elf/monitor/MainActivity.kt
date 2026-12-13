// MainActivity.kt
// 操作画面: モニタの状態、「時計を映す」「止める」、ログ。
package elf.monitor

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {

    companion object {
        private const val ACTION_USB_PERMISSION = "elf.monitor.USB_PERMISSION"
    }

    private lateinit var statusView: TextView
    private lateinit var deviceView: TextView
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var startButton: Button
    private lateinit var stopButton: Button
    private val um by lazy { getSystemService(USB_SERVICE) as UsbManager }

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_USB_PERMISSION) return
            if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                AppLog.add("USB の許可をもらいました")
                startClock()
            } else {
                AppLog.setStatus("USB の許可がもらえませんでした")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        root.addView(TextView(this).apply {
            text = "Elf Monitor"
            textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
        })
        deviceView = TextView(this).apply { textSize = 15f; setPadding(0, pad / 2, 0, 0) }
        statusView = TextView(this).apply { textSize = 17f; setPadding(0, pad / 2, 0, pad / 2) }
        root.addView(deviceView)
        root.addView(statusView)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.START }
        startButton = Button(this).apply { text = "時計を映す"; setOnClickListener { onStartClicked() } }
        stopButton = Button(this).apply { text = "止める"; setOnClickListener { ClockService.stop(this@MainActivity) } }
        val copyButton = Button(this).apply { text = "ログをコピー"; setOnClickListener { copyLog() } }
        row.addView(startButton)
        row.addView(stopButton)
        row.addView(copyButton)
        root.addView(row)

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

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) AppLog.add("モニタがつながりました")
        refresh()
    }

    override fun onResume() {
        super.onResume()
        AppLog.listener = { refresh() }
        refresh()
    }

    override fun onPause() {
        AppLog.listener = null
        super.onPause()
    }

    override fun onDestroy() {
        unregisterReceiver(permissionReceiver)
        super.onDestroy()
    }

    private fun refresh() {
        val dev = UsbLink.find(um)
        deviceView.text = when {
            dev == null -> "モニタ: つながっていません"
            um.hasPermission(dev) -> "モニタ: ${dev.productName ?: "Elfcast"}（許可あり）"
            else -> "モニタ: ${dev.productName ?: "Elfcast"}（許可なし）"
        }
        statusView.text = AppLog.status
        startButton.isEnabled = !ClockService.running
        stopButton.isEnabled = ClockService.running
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
            startClock()
        } else {
            AppLog.add("USB の許可を求めます")
            val pi = PendingIntent.getBroadcast(this, 0, Intent(ACTION_USB_PERMISSION).setPackage(packageName),
                                                PendingIntent.FLAG_MUTABLE)
            um.requestPermission(dev, pi)
        }
    }

    private fun startClock() {
        ClockService.start(this)
        startButton.isEnabled = false
        stopButton.isEnabled = true
    }

    private fun copyLog() {
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("Elf Monitor のログ", AppLog.text()))
    }
}
