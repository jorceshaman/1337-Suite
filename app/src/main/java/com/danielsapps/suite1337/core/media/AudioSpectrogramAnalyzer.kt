package com.danielsapps.suite1337.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.pow

data class AudioSpectrogramReport(
    val fileName: String,
    val spectrogramBitmap: Bitmap?,
    val spectrogramPngFile: File?,
    val sampleRateHz: Int,
    val channels: Int,
    val bitDepth: Int?,
    val codecLabel: String,
    val integratedLufs: Double?,
    val loudnessRangeLu: Double?,
    val truePeakDbTp: Double?,
    val rmsDb: Double?,
    val estimatedCutoffKhz: Double?,
    val isSuspectedLossyUpsample: Boolean
) {
    val recommendedReplayGainDb: Double?
        get() = integratedLufs?.let { (-18.0 - it).coerceIn(-24.0, 24.0) }

    val recommendedPeakLinear: Double?
        get() = truePeakDbTp?.let { 10.0.pow(it / 20.0).coerceIn(0.0001, 10.0) }
}

/**
 * Pure-JVM EBU R128 / astats log parser and lossless `REPLAYGAIN_*` metadata tag writer.
 */
object AudioReplayGainParserAndWriter {

    private val LUFS_REGEX = Regex("""I:\s*(-?\d+(?:\.\d+)?)\s*LUFS""")
    private val LRA_REGEX = Regex("""LRA:\s*(-?\d+(?:\.\d+)?)\s*LU""")
    private val TRUE_PEAK_REGEX = Regex("""Peak:\s*(-?\d+(?:\.\d+)?)\s*dBFS""")
    private val ASTATS_PEAK_REGEX = Regex("""Peak level dB:\s*(-?\d+(?:\.\d+)?)""")
    private val ASTATS_RMS_REGEX = Regex("""RMS level dB:\s*(-?\d+(?:\.\d+)?)""")

    fun parseLoudnessMetrics(ffmpegLogs: String): Triple<Double?, Double?, Double?> {
        val lufs = LUFS_REGEX.findAll(ffmpegLogs).lastOrNull()?.groupValues?.getOrNull(1)?.toDoubleOrNull()
        val lra = LRA_REGEX.findAll(ffmpegLogs).lastOrNull()?.groupValues?.getOrNull(1)?.toDoubleOrNull()
        val peak = TRUE_PEAK_REGEX.findAll(ffmpegLogs).lastOrNull()?.groupValues?.getOrNull(1)?.toDoubleOrNull()
            ?: ASTATS_PEAK_REGEX.findAll(ffmpegLogs).lastOrNull()?.groupValues?.getOrNull(1)?.toDoubleOrNull()
        return Triple(lufs, lra, peak)
    }

    fun parseRmsDb(ffmpegLogs: String): Double? =
        ASTATS_RMS_REGEX.findAll(ffmpegLogs).lastOrNull()?.groupValues?.getOrNull(1)?.toDoubleOrNull()

    fun formatGainDb(gainDb: Double): String = String.format(Locale.US, "%+.2f dB", gainDb)
    fun formatPeakLinear(peakLinear: Double): String = String.format(Locale.US, "%.6f", peakLinear)

    /**
     * Losslessly injects `REPLAYGAIN_TRACK_GAIN` and `REPLAYGAIN_TRACK_PEAK` into FLAC Vorbis
     * Comments or remuxes `-c copy` for M4A / Ogg / Opus / MP3 without re-encoding audio frames.
     */
    suspend fun writeReplayGainLossless(
        targetFile: File,
        gainDb: Double,
        peakLinear: Double
    ): Boolean = withContext(Dispatchers.IO) {
        if (!targetFile.isFile || !targetFile.canWrite()) return@withContext false
        val ext = targetFile.extension.lowercase(Locale.US)
        val gainStr = formatGainDb(gainDb)
        val peakStr = formatPeakLinear(peakLinear)
        val tempOut = File(targetFile.parentFile ?: targetFile.absoluteFile.parentFile, ".rg_tmp_${System.nanoTime()}.$ext")
        try {
            val args = arrayOf(
                "-y",
                "-i", targetFile.absolutePath,
                "-map", "0",
                "-c", "copy",
                "-metadata", "REPLAYGAIN_TRACK_GAIN=$gainStr",
                "-metadata", "REPLAYGAIN_TRACK_PEAK=$peakStr",
                tempOut.absolutePath
            )
            val session = FfmpegCancelableRunner.executeArguments(args)
            if (!ReturnCode.isSuccess(session.returnCode) || !tempOut.isFile || tempOut.length() == 0L) {
                return@withContext false
            }
            if (tempOut.renameTo(targetFile)) {
                true
            } else {
                tempOut.inputStream().use { inp -> targetFile.outputStream().use { out -> inp.copyTo(out) } }
                tempOut.delete()
                true
            }
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { tempOut.delete() }
        }
    }
}

/**
 * Spek-style audio spectrogram (`showspectrumpic`) + EBU R128 / `astats` analyzer to inspect
 * loudness, dynamic range, true peaks, and frequency cutoffs (spotting fake upsampled lossless).
 */
class AudioSpectrogramAnalyzer(
    private val context: Context,
    private val storage: ScopedMediaStorage,
    private val exportDestinationManager: ExportDestinationManager
) {
    suspend fun analyze(uri: Uri, displayNameHint: String? = null): AudioSpectrogramReport = withContext(Dispatchers.IO) {
        val displayName = displayNameHint?.takeIf { it.isNotBlank() } ?: storage.resolveDisplayName(uri)
        val ext = storage.resolveExtension(uri, "wav")
        val directLocal = storage.resolveLocalFileOrNull(uri)?.takeIf { it.isFile && it.canRead() }
        val scratchIn = if (directLocal != null) null else storage.copyUriToScratchFile(uri, "spec_in", ext)
        val inputFile = directLocal ?: scratchIn!!
        val outPng = File(context.cacheDir, "spec_${System.nanoTime()}.png")
        try {
            val probeSession = runCatching { FFprobeKit.getMediaInformation(inputFile.absolutePath) }.getOrNull()
            val audioStream = probeSession?.mediaInformation?.streams?.firstOrNull {
                it.type.equals("audio", ignoreCase = true)
            }
            val sr = audioStream?.sampleRate?.toIntOrNull() ?: 44_100
            val channels = audioStream?.allProperties?.optInt("channels", 2)?.takeIf { it > 0 } ?: 2
            val bitDepth = audioStream?.allProperties?.optInt("bits_per_raw_sample", 0)?.takeIf { it > 0 }
                ?: audioStream?.allProperties?.optInt("bits_per_sample", 0)?.takeIf { it > 0 }
            val codecLabel = audioStream?.codec?.uppercase(Locale.US)?.ifBlank { ext.uppercase(Locale.US) }
                ?: ext.uppercase(Locale.US)

            val specArgs = arrayOf(
                "-y",
                "-i", inputFile.absolutePath,
                "-lavfi", "showspectrumpic=s=1280x640:legend=1:scale=log:fscale=lin:color=intensity:drange=120",
                "-frames:v", "1",
                outPng.absolutePath
            )
            FfmpegCancelableRunner.executeArguments(specArgs)

            val lufsArgs = arrayOf(
                "-i", inputFile.absolutePath,
                "-af", "ebur128=peak=true,astats=metadata=1:reset=0",
                "-f", "null",
                "-"
            )
            val lufsSession = FfmpegCancelableRunner.executeArguments(lufsArgs)
            val logs = lufsSession.allLogsAsString.orEmpty()
            val (lufs, lra, peak) = AudioReplayGainParserAndWriter.parseLoudnessMetrics(logs)
            val rms = AudioReplayGainParserAndWriter.parseRmsDb(logs)

            val bitmap = if (outPng.isFile && outPng.length() > 0L) {
                BitmapFactory.decodeFile(outPng.absolutePath)
            } else null

            val cutoffKhz = bitmap?.let { estimateCutoffKhz(it, sr) }
            val nyquistKhz = (sr / 2000.0)
            val suspectUpsample = cutoffKhz != null && nyquistKhz >= 20.0 && cutoffKhz < (nyquistKhz - 3.5) &&
                ext.lowercase(Locale.US) in setOf("flac", "wav", "alac", "aiff", "wv", "ape")

            AudioSpectrogramReport(
                fileName = displayName,
                spectrogramBitmap = bitmap,
                spectrogramPngFile = outPng.takeIf { it.isFile },
                sampleRateHz = sr,
                channels = channels,
                bitDepth = bitDepth,
                codecLabel = codecLabel,
                integratedLufs = lufs,
                loudnessRangeLu = lra,
                truePeakDbTp = peak,
                rmsDb = rms,
                estimatedCutoffKhz = cutoffKhz,
                isSuspectedLossyUpsample = suspectUpsample
            )
        } finally {
            scratchIn?.delete()
        }
    }

    suspend fun saveSpectrogramPng(report: AudioSpectrogramReport): Uri = withContext(Dispatchers.IO) {
        val file = report.spectrogramPngFile ?: throw IOException("No spectrogram image generated.")
        val base = report.fileName.substringBeforeLast('.').ifBlank { "audio" }
        exportDestinationManager.exportFile(
            sourceFile = file,
            extension = "png",
            mimeType = "image/png",
            filenameContext = ExportFilenameContext(originalName = "${base}_spectrogram.png", tool = "spectrogram")
        )
    }

    /**
     * Scans horizontal plot area of the `showspectrumpic` output from top (Nyquist) downward to
     * locate the highest frequency band carrying consistent signal energy.
     */
    private fun estimateCutoffKhz(bitmap: Bitmap, sampleRateHz: Int): Double? {
        if (bitmap.width < 200 || bitmap.height < 200) return null
        val xStart = (bitmap.width * 0.14).toInt()
        val xEnd = (bitmap.width * 0.86).toInt()
        val yTop = (bitmap.height * 0.08).toInt()
        val yBottom = (bitmap.height * 0.88).toInt()
        val plotHeight = (yBottom - yTop).coerceAtLeast(1)
        val stepX = ((xEnd - xStart) / 64).coerceAtLeast(1)
        var detectedY = yBottom
        for (y in yTop until yBottom step 2) {
            var brightCount = 0
            var total = 0
            for (x in xStart until xEnd step stepX) {
                val px = bitmap.getPixel(x, y)
                val luma = (Color.red(px) * 30 + Color.green(px) * 59 + Color.blue(px) * 11) / 100
                if (luma > 34) brightCount++
                total++
            }
            if (total > 0 && brightCount.toFloat() / total.toFloat() >= 0.14f) {
                detectedY = y
                break
            }
        }
        val fractionFromBottom = ((yBottom - detectedY).toDouble() / plotHeight.toDouble()).coerceIn(0.0, 1.0)
        return (sampleRateHz / 2000.0) * fractionFromBottom
    }
}
