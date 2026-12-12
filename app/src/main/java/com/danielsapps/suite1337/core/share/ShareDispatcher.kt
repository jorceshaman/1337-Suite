package com.danielsapps.suite1337.core.share

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.danielsapps.suite1337.R

/**
 * Dispatches optimized `FileProvider` `content://` URIs via `ACTION_SEND` / `ACTION_SEND_MULTIPLE`
 * with explicit `FLAG_GRANT_READ_URI_PERMISSION` and `ClipData` attachment.
 * If a [targetPackage] is installed, optionally targets it directly; otherwise opens Android's native chooser.
 */
class ShareDispatcher(private val context: Context) {

    fun dispatchShare(
        uris: List<Uri>,
        mimeType: String,
        targetPackage: String? = null,
        chooserTitle: String = context.getString(R.string.share_chooser_optimized_media)
    ) {
        if (uris.isEmpty()) return

        val baseIntent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uris.first())
                clipData = ClipData.newRawUri("shared_media", uris.first())
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            val arrayList = ArrayList(uris)
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = mimeType
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayList)
                val clip = ClipData.newRawUri("shared_media", uris.first())
                uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }

        if (!targetPackage.isNullOrBlank()) {
            val direct = Intent(baseIntent).apply {
                setPackage(targetPackage)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (direct.resolveActivity(context.packageManager) != null) {
                context.startActivity(direct)
                return
            }
        }

        val chooser = Intent.createChooser(baseIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(chooser)
    }
}
