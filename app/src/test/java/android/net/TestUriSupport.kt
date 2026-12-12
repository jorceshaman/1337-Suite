package android.net

import android.os.Parcel

private class ConcreteTestUri : Uri() {
    var rawUriString: String? = null
    var customScheme: String? = null
    var customPath: String? = null

    private fun resolved(): String = rawUriString ?: "content://media/video/1"

    override fun isHierarchical(): Boolean = true
    override fun isRelative(): Boolean = false
    override fun getScheme(): String = customScheme ?: "content"
    override fun getEncodedSchemeSpecificPart(): String = resolved().substringAfter(":", "//media/video/1")
    override fun getSchemeSpecificPart(): String = resolved().substringAfter(":", "//media/video/1")
    override fun getEncodedAuthority(): String = "media"
    override fun getAuthority(): String = "media"
    override fun getEncodedUserInfo(): String? = null
    override fun getUserInfo(): String? = null
    override fun getHost(): String = "media"
    override fun getPort(): Int = -1
    override fun getEncodedPath(): String = customPath ?: "/video/1"
    override fun getPath(): String = customPath ?: "/video/1"
    override fun getEncodedQuery(): String? = null
    override fun getQuery(): String? = null
    override fun getEncodedFragment(): String? = null
    override fun getFragment(): String? = null
    override fun getPathSegments(): MutableList<String> = mutableListOf("video", "1")
    override fun getLastPathSegment(): String = resolved().substringAfterLast('/')
    override fun buildUpon(): Builder = Builder()
    override fun toString(): String = resolved()
    override fun equals(other: Any?): Boolean = other is Uri && other.toString() == toString()
    override fun hashCode(): Int = toString().hashCode()
    override fun describeContents(): Int = 0
    override fun writeToParcel(out: Parcel, flags: Int) = Unit
}

object TestUriSupport {
    fun create(uriString: String? = null): Uri =
        allocate(uriString = uriString, scheme = null, path = null)

    fun fileUri(path: String): Uri =
        allocate(uriString = "file://$path", scheme = "file", path = path)

    fun parse(uriString: String): Uri {
        val scheme = uriString.substringBefore("://", missingDelimiterValue = "")
            .ifBlank { uriString.substringBefore(":", "content") }
        val afterScheme = uriString.substringAfter("://", missingDelimiterValue = "")
        val path = when {
            scheme == "file" -> "/" + afterScheme.trimStart('/')
            afterScheme.contains('/') -> "/" + afterScheme.substringAfter('/')
            else -> "/video/1"
        }
        return allocate(uriString = uriString, scheme = scheme, path = path)
    }

    private fun allocate(uriString: String?, scheme: String?, path: String?): Uri {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe").apply {
            isAccessible = true
        }
        val unsafe = unsafeField.get(null)
        val allocateMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val instance = allocateMethod.invoke(unsafe, ConcreteTestUri::class.java) as ConcreteTestUri
        instance.rawUriString = uriString
        instance.customScheme = scheme
        instance.customPath = path
        return instance
    }
}
