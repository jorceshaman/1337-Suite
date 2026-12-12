package com.danielsapps.suite1337.core.documents.pdf

import java.io.IOException

class PdfPasswordRequiredException(
    val wrongPassword: Boolean = false,
    message: String = if (wrongPassword) "Incorrect PDF password." else "PDF requires a password."
) : IOException(message)

enum class PdfColorTheme {
    ORIGINAL,
    SEPIA,
    NIGHT_DARK,
    AMOLED;

    companion object {
        fun fromStored(raw: String?): PdfColorTheme =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: ORIGINAL
    }
}

enum class PdfPageSizePreset {
    FIT_IMAGE,
    A4,
    US_LETTER
}

data class PdfPageEditSpec(
    val sourcePageIndex: Int,
    val extraRotationDegrees: Int = 0
)

data class PdfOutlineNode(
    val title: String,
    val pageIndex: Int,
    val depth: Int = 0,
    val children: List<PdfOutlineNode> = emptyList()
)

data class PdfSearchMatch(
    val pageIndex: Int,
    val boundsNorm: List<PdfNormRect>
)

data class PdfNormRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

data class PdfPageTextSpan(
    val text: String,
    val boundsNorm: List<PdfNormRect>
)

data class PdfGotoLink(
    val boundsNorm: List<PdfNormRect>,
    val targetPageIndex: Int
)

data class PdfPageSize(
    val widthPt: Int,
    val heightPt: Int
) {
    val aspectRatio: Float
        get() = if (heightPt > 0) widthPt.toFloat() / heightPt.toFloat() else 0.707f
}

enum class PdfEncryptionCipher(val keyLengthBits: Int, val useAes: Boolean, val label: String) {
    RC4_128(128, false, "RC4-128"),
    AES_128(128, true, "AES-128"),
    AES_256(256, true, "AES-256")
}

enum class PdfFormFieldKind {
    TEXT,
    CHECKBOX,
    RADIO,
    DROPDOWN,
    LISTBOX,
    SIGNATURE
}

data class PdfAcroFormField(
    val name: String,
    val label: String,
    val kind: PdfFormFieldKind,
    val textValue: String = "",
    val checked: Boolean = false,
    val options: List<String> = emptyList(),
    val isReadOnly: Boolean = false,
    val isRequired: Boolean = false,
    val pageIndex: Int = 0,
    val boundsNorm: PdfNormRect? = null
)

data class PdfExtractedImageInfo(
    val pageIndex: Int,
    val imageIndex: Int,
    val width: Int,
    val height: Int,
    val format: String,
    val losslessRawStream: Boolean,
    val bytes: ByteArray = ByteArray(0)
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PdfExtractedImageInfo) return false
        return pageIndex == other.pageIndex &&
            imageIndex == other.imageIndex &&
            width == other.width &&
            height == other.height &&
            format == other.format &&
            losslessRawStream == other.losslessRawStream &&
            bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = pageIndex
        result = 31 * result + imageIndex
        result = 31 * result + width
        result = 31 * result + height
        result = 31 * result + format.hashCode()
        result = 31 * result + losslessRawStream.hashCode()
        result = 31 * result + bytes.contentHashCode()
        return result
    }
}

data class PdfSignatureVerification(
    val fieldName: String,
    val signerName: String,
    val subjectDn: String,
    val issuerDn: String,
    val reason: String,
    val location: String,
    val signDateMs: Long?,
    val signatureValid: Boolean,
    val coversWholeDocument: Boolean,
    val certificateTimeValid: Boolean,
    val chainVerified: Boolean = false,
    val certChainLength: Int = 0
)
