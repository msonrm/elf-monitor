// UsbAttachActivity.kt
// モニタがつながったときに Android が開く、画面を持たない入口。
// Android は、ここを開く前に USB の許可をアプリに与える。ここでは表示を始めるだけで、すぐ閉じる
// (スマホの画面は点けない)。自動で始めない設定のときは、操作画面を開く。
package elf.monitor

import android.app.Activity
import android.content.Intent
import android.os.Bundle

class UsbAttachActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.add("モニタがつながりました")
        when {
            DisplayService.running -> {}
            Settings.autoStart(this) -> DisplayService.start(this, "モニタの接続")
            else -> startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        finish()
    }
}
