package com.danielsapps.suite1337.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavArgCodecTest {

    private val nasty = listOf(
        "content://media/external/images/media/1234",
        "file:///storage/emulated/0/My Photos/100% real #1?.jpg",
        "hidden:/storage/emulated/0/.vault/Trip & Family/a+b=c",
        "/storage/1234-5678/DCIM/\u00DCber/\u65E5\u672C\u8A9E.mp4",
        "content://com.android.externalstorage.documents/tree/primary%3APrivate/document/primary%3APrivate%2Fa b.jpg",
        "{braces}/{id}",
        "50%",
        "%2F%25",
        "a/b\\c|d<e>f\"g"
    )

    @Test
    fun `round trip is lossless for slashes spaces percent hash and query characters`() {
        nasty.forEach { raw ->
            assertEquals(raw, NavArgCodec.decode(NavArgCodec.encode(raw)))
        }
    }

    @Test
    fun `encoded form only contains url safe route characters`() {
        val allowed = Regex("[A-Za-z0-9_-]*")
        nasty.forEach { raw ->
            val encoded = NavArgCodec.encode(raw)
            assertTrue("'$encoded' must be route safe", allowed.matches(encoded))
        }
    }

    @Test
    fun `double decoding by navigation never corrupts the value`() {
        // Uri.decode applied by Navigation (and again by the screen) must be a no-op on the token.
        nasty.forEach { raw ->
            val token = NavArgCodec.encode(raw)
            assertEquals(token, java.net.URLDecoder.decode(token, "UTF-8"))
        }
    }

    @Test
    fun `null empty and malformed input never throw`() {
        assertEquals("", NavArgCodec.encode(null))
        assertEquals("", NavArgCodec.encode(""))
        assertEquals("", NavArgCodec.decode(null))
        assertEquals("", NavArgCodec.decode(""))
        assertEquals("", NavArgCodec.decode("%%%not base64***"))
        assertNull(NavArgCodec.decodeOrNull(""))
        assertNull(NavArgCodec.decodeOrNull("***"))
        assertEquals("x", NavArgCodec.decodeOrNull(NavArgCodec.encode("x")))
    }

    @Test
    fun `hidden bucket ids are recognised and never numeric`() {
        val id = "hidden:/storage/emulated/0/.vault"
        assertTrue(NavArgCodec.isHiddenId(id))
        assertNull(id.toLongOrNull())
        assertEquals(id, NavArgCodec.decode(NavArgCodec.encode(id)))
        assertTrue(!NavArgCodec.isHiddenId("12345"))
        assertTrue(!NavArgCodec.isHiddenId(null))
    }

    @Test
    fun `privacy guard still detects hidden folders after route encoding`() {
        val hiddenId = "hidden:/storage/emulated/0/.vault/Trip & Family"
        val folderRoute = AppRoutes.folderDetailRoute(hiddenId, ".vault")
        val viewerRoute = AppRoutes.mediaViewerRoute("camera", hiddenId)
        assertTrue("encoded route no longer contains the raw prefix", !folderRoute.contains("hidden:"))
        assertTrue(AppRoutes.routeTargetsHiddenFolder(folderRoute))
        assertTrue(AppRoutes.routeTargetsHiddenFolder(viewerRoute))
        assertTrue(!AppRoutes.routeTargetsHiddenFolder(AppRoutes.folderDetailRoute("12345", "Camera")))
        assertTrue(!AppRoutes.routeTargetsHiddenFolder(AppRoutes.mediaViewerRoute("12345", "img_9")))
    }
}
