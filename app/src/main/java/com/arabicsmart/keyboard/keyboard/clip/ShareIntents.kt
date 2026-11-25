package com.arabicsmart.keyboard.clip

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/**
 * بناء نوايا المشاركة. النص ≤ 50,000 نقطة في EXTRA_TEXT، وما فوقه ملف عبر FileProvider
 * (content://) بصلاحية قراءة مؤقتة فقط، وبلا EXTRA_TEXT ولا مسار محلي ولا صلاحية كتابة.
 */
object ShareIntents {

    const val AUTHORITY_SUFFIX = ".fileprovider"

    fun authority(context: Context): String = context.packageName + AUTHORITY_SUFFIX

    fun textShare(title: String, text: String): Intent {
        val send = Intent(Intent.ACTION_SEND)
        send.type = "text/plain"
        send.putExtra(Intent.EXTRA_TEXT, text)

        return chooser(send, title)
    }

    fun fileShare(context: Context, title: String, file: File): Intent {
        val uri = FileProvider.getUriForFile(context, authority(context), file)

        val send = Intent(Intent.ACTION_SEND)
        send.type = "text/plain"
        send.putExtra(Intent.EXTRA_STREAM, uri)
        send.clipData = ClipData.newRawUri("", uri)
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

        val chooser = chooser(send, title)
        chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

        return chooser
    }

    private fun chooser(send: Intent, title: String): Intent {
        val chooser = Intent.createChooser(send, title)
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        return chooser
    }
}
