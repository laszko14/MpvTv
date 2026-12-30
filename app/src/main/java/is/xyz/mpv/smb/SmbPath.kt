package `is`.xyz.mpv.smb

import java.io.ByteArrayOutputStream

/**
 * Location of a file or directory on a configured computer.
 *
 * @param share name of the network share, empty for the list of all shares
 * @param path path inside the share, separated by '/', empty for the top of the share
 */
data class SmbPath(
    val computer: SmbComputer,
    val share: String,
    val path: String,
    val isDir: Boolean,
) {
    val name: String
        get() = if (path.isEmpty()) share else path.substringAfterLast('/')

    val parent: SmbPath
        get() = when {
            path.isEmpty() -> root(computer)
            else -> SmbPath(computer, share, path.substringBeforeLast('/', ""), true)
        }

    fun child(name: String, isDir: Boolean) = when {
        share.isEmpty() -> SmbPath(computer, name, "", isDir)
        path.isEmpty() -> SmbPath(computer, share, name, isDir)
        else -> SmbPath(computer, share, "$path/$name", isDir)
    }

    /** URL that can be given to mpv. Consists only of ASCII characters. */
    fun toUrl(): String {
        if (share.isEmpty())
            return PREFIX + computer.urlPrefix
        return PREFIX + computer.urlPrefix + encode(share) + (if (path.isEmpty()) "" else "/" + encode(path))
    }

    companion object {
        // Not "smb", so that this can never collide with the protocol of the same name in FFmpeg
        const val PROTOCOL = "smbj"
        const val PREFIX = "$PROTOCOL://"

        /** The list of all shares */
        fun root(computer: SmbComputer) = SmbPath(computer, "", "", true)

        fun isSmbUrl(url: String) = url.startsWith(PREFIX)

        fun fromUrl(url: String, isDir: Boolean): SmbPath {
            require(isSmbUrl(url)) { "not an SMB URL" }
            val location = url.removePrefix(PREFIX)
            val computer = SmbComputer.entries.find {
                it.urlPrefix.isNotEmpty() && location.startsWith(it.urlPrefix)
            } ?: SmbComputer.HOME
            val parts = location.removePrefix(computer.urlPrefix).trim('/').split('/', limit = 2)
            return SmbPath(computer, decode(parts[0]), decode(parts.getOrElse(1) { "" }), isDir)
        }

        private const val UNRESERVED =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~/"

        private fun encode(s: String) = buildString {
            for (b in s.toByteArray(Charsets.UTF_8)) {
                val c = (b.toInt() and 0xff).toChar()
                if (c in UNRESERVED)
                    append(c)
                else
                    append('%').append("%02X".format(null, c.code))
            }
        }

        private fun decode(s: String): String {
            val out = ByteArrayOutputStream(s.length)
            var i = 0
            while (i < s.length) {
                val hex = if (s[i] == '%' && i + 2 < s.length) s.substring(i + 1, i + 3).toIntOrNull(16) else null
                if (hex != null) {
                    out.write(hex)
                    i += 3
                } else {
                    out.write(s[i].toString().toByteArray(Charsets.UTF_8))
                    i++
                }
            }
            return out.toString("UTF-8")
        }
    }
}
