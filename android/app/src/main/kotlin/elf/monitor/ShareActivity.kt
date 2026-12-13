// ShareActivity.kt
// 写真アプリなどの「共有」から Elf Monitor を選ぶと、その画像をモニタに映す画像として保存し、
// 表示を「画像」に切り替える。画面は出さずにすぐ閉じる。
package elf.monitor

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast

class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri: Uri? = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
        try {
            if (uri == null) throw IllegalArgumentException("画像がありません")
            ImageStore.save(this, uri)
            DisplayService.select(this, Faces.IMAGE)
            Toast.makeText(this, if (DisplayService.running) "モニタに映しました" else "画像を設定しました",
                           Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            AppLog.add("共有された画像を読めません: ${e.message}")
            Toast.makeText(this, "画像を読めませんでした", Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}
