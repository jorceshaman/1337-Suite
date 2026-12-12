package com.danielsapps.suite1337.ui.navigation

import java.util.Base64

/**
 * Crash-proof codec for Navigation Compose string arguments carrying file paths, `file://` /
 * `content://` URIs, `"hidden:..."` bucket ids and display names.
 *
 * Raw values may contain `/`, spaces, `%`, `#`, `?`, `&`, `{`, `}` or non-ASCII text, any of which
 * can break route matching or be double-decoded by `Uri.decode`. URL-safe Base64 (no padding)
 * only emits `[A-Za-z0-9_-]`, so the encoded form is always a single, inert route segment and the
 * round-trip is lossless regardless of how many times Navigation decodes the route.
 *
 * Pure JVM (`java.util.Base64`) so it can be unit-tested without Robolectric.
 */
object NavArgCodec {
    private val encoder: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder: Base64.Decoder = Base64.getUrlDecoder()

    /** Encodes [raw] into a route-safe token. `null`/empty input yields `""` (the nav default). */
    fun encode(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        return encoder.encodeToString(raw.toByteArray(Charsets.UTF_8))
    }

    /** Decodes a token produced by [encode]. Malformed input yields `""` instead of throwing. */
    fun decode(token: String?): String {
        if (token.isNullOrEmpty()) return ""
        return try {
            String(decoder.decode(token), Charsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            ""
        }
    }

    /** Like [decode] but returns `null` for blank / missing / malformed tokens. */
    fun decodeOrNull(token: String?): String? = decode(token).takeIf { it.isNotEmpty() }

    /** True when [id] is a synthetic `"hidden:..."` folder/item id that is not a numeric MediaStore id. */
    fun isHiddenId(id: String?): Boolean = id?.startsWith("hidden:") == true
}
