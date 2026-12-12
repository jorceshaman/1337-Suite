package com.danielsapps.suite1337.core.music.stats

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileOutputStream
import java.util.Locale

/**
 * Renders a 1080×1350 shareable **1337 Suite Wrapped** summary PNG strictly on device, stages it
 * into `cacheDir/smart_share/`, and returns a `FileProvider` URI for [SmartShareBottomSheet].
 */
object WrappedSummaryCardRenderer {

    suspend fun renderAndStage(
        context: Context,
        storage: ScopedMediaStorage,
        snapshot: ListeningStatsSnapshot,
        rangeLabel: String,
        personaLabel: String
    ): Uri = withContext(Dispatchers.IO) {
        val width = 1080
        val height = 1350
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            drawCard(context, canvas, width.toFloat(), height.toFloat(), snapshot, rangeLabel, personaLabel)
            val file = storage.createSmartShareFile("1337_wrapped_${snapshot.range.name.lowercase(Locale.US)}", "png")
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
            }
            storage.fileProviderUriFor(file)
        } finally {
            bitmap.recycle()
        }
    }

    private fun drawCard(
        context: Context,
        canvas: Canvas,
        w: Float,
        h: Float,
        snapshot: ListeningStatsSnapshot,
        rangeLabel: String,
        personaLabel: String
    ) {
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, w, h,
                intArrayOf(0xFF141226.toInt(), 0xFF281C4C.toInt(), 0xFF103747.toInt()),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x22FFFFFF }
        canvas.drawRoundRect(RectF(56f, 56f, w - 56f, h - 56f), 44f, 44f, panelPaint)

        val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF9DF0E4.toInt()
            textSize = 36f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            textSize = 68f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFDAD6F5.toInt()
            textSize = 34f
        }
        val sectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF9DF0E4.toInt()
            textSize = 28f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            textSize = 34f
        }
        val mutedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFB8B3D1.toInt()
            textSize = 26f
        }

        var y = 140f
        canvas.drawText(context.getString(R.string.stats_wrapped_card_brand), 104f, y, brandPaint)
        y += 84f
        canvas.drawText(context.getString(R.string.stats_wrapped_hero_title, rangeLabel), 104f, y, titlePaint)
        y += 56f
        canvas.drawText(context.getString(R.string.stats_wrapped_persona_label, personaLabel), 104f, y, subPaint)

        y += 72f
        val statCardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x26FFFFFF }
        val cardW = (w - 208f - 28f) / 2f
        canvas.drawRoundRect(RectF(104f, y, 104f + cardW, y + 150f), 28f, 28f, statCardPaint)
        canvas.drawRoundRect(RectF(132f + cardW, y, w - 104f, y + 150f), 28f, 28f, statCardPaint)

        val hoursText = if (snapshot.totalHours >= 1.0) {
            context.getString(R.string.stats_metric_hours_val, snapshot.totalHours)
        } else {
            context.getString(R.string.stats_metric_minutes_val, (snapshot.totalListenedMs / 60_000L).toInt())
        }
        canvas.drawText(context.getString(R.string.stats_metric_hours), 132f, y + 48f, mutedPaint)
        canvas.drawText(hoursText, 132f, y + 114f, titlePaint.apply { textSize = 52f })
        canvas.drawText(context.getString(R.string.stats_metric_plays), 160f + cardW, y + 48f, mutedPaint)
        canvas.drawText(snapshot.totalPlays.toString(), 160f + cardW, y + 114f, titlePaint)

        y += 215f
        canvas.drawText(context.getString(R.string.stats_wrapped_card_top_artists), 104f, y, sectionPaint)
        y += 50f
        snapshot.topArtists.take(4).forEachIndexed { idx, entry ->
            val label = "#${idx + 1}  ${entry.label}".take(34)
            canvas.drawText(label, 104f, y, bodyPaint)
            y += 48f
        }

        y += 38f
        canvas.drawText(context.getString(R.string.stats_wrapped_card_top_tracks), 104f, y, sectionPaint)
        y += 50f
        snapshot.topTracks.take(4).forEachIndexed { idx, entry ->
            val label = "#${idx + 1}  ${entry.label}".take(34)
            canvas.drawText(label, 104f, y, bodyPaint)
            y += 48f
        }

        y += 38f
        if (snapshot.topGenres.isNotEmpty()) {
            canvas.drawText(context.getString(R.string.stats_wrapped_card_top_genres), 104f, y, sectionPaint)
            y += 48f
            canvas.drawText(
                snapshot.topGenres.take(4).joinToString("  •  ") { it.label }.take(44),
                104f,
                y,
                subPaint
            )
        }

        val footerY = h - 104f
        canvas.drawText(context.getString(R.string.stats_wrapped_card_footer), 104f, footerY, mutedPaint)
    }
}
