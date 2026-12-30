package `is`.xyz.mpv.smb

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File
import java.io.IOException
import java.util.EnumSet
import java.util.concurrent.TimeUnit

/** Address and credentials of a computer. */
data class SmbAccount(
    val host: String,
    val user: String,
    val password: String,
    val shares: List<String>,
) {
    // keep the password out of logs
    override fun toString() = "SmbAccount($host)"
}

/**
 * Read-only access to the files on the configured computers.
 *
 * The connection to each of them is established on first use, shared by everyone and re-established
 * if it was lost.
 * All methods except [configure] block on the network and must not be called on the UI thread.
 */
object SmbClient {
    class NotConfiguredException : IOException("no computer configured")

    private class Link(val connection: Connection, val session: Session) {
        private val shares = mutableMapOf<String, DiskShare>()

        fun share(name: String): DiskShare = synchronized(shares) {
            shares.getOrPut(name) {
                session.connectShare(name) as? DiskShare
                    ?: throw IOException("\"$name\" is not a file share")
            }
        }
    }

    /** Each has its own [SMBClient], because that lets everyone wait while it connects somewhere. */
    private class Computer {
        private val client by lazy {
            SMBClient(
                SmbConfig.builder()
                    .withTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .build()
            )
        }

        // an existing connection with outdated credentials is replaced in connect()
        @Volatile
        var account: SmbAccount? = null
        private var link: Link? = null
        private var linkAccount: SmbAccount? = null

        @Synchronized
        private fun connect(): Link {
            val account = this.account ?: throw NotConfiguredException()
            link?.let {
                if (linkAccount == account && it.connection.isConnected)
                    return it
                drop(it)
            }

            val connection = client.connect(account.host)
            try {
                val domain = account.user.substringBefore('\\', "").ifEmpty { null }
                val auth = AuthenticationContext(
                    account.user.substringAfter('\\'), account.password.toCharArray(), domain)
                return Link(connection, connection.authenticate(auth)).also {
                    link = it
                    linkAccount = account
                }
            } catch (e: Exception) {
                closeForcibly(connection)
                throw e
            }
        }

        @Synchronized
        private fun drop(old: Link) {
            if (link !== old)
                return
            link = null
            closeForcibly(old.connection)
        }

        private fun closeForcibly(connection: Connection) {
            try {
                connection.close(true)
            } catch (_: Exception) {
                // nothing useful to do, it's likely dead already
            }
        }

        fun <T> withShare(name: String, block: (DiskShare) -> T): T {
            val first = connect()
            try {
                return block(first.share(name))
            } catch (e: Exception) {
                // The computer may have closed our connection while idle, which is only noticed on use
                if (!isConnectionLost(e))
                    throw e
                drop(first)
            }
            return block(connect().share(name))
        }
    }

    private val computers = SmbComputer.entries.associateWith { Computer() }

    private fun get(computer: SmbComputer) = computers.getValue(computer)

    private fun <T> withShare(path: SmbPath, block: (DiskShare) -> T) =
        get(path.computer).withShare(path.share, block)

    /** Topmost directory to be shown to the user. Shares are listed only if there's more than one. */
    fun getRoot(computer: SmbComputer): SmbPath {
        val root = SmbPath.root(computer)
        return get(computer).account?.shares?.singleOrNull()?.let { root.child(it, true) } ?: root
    }

    fun configure(computer: SmbComputer, account: SmbAccount?) {
        get(computer).account = account
    }

    /** @return whether an error means that it's worth trying again with a new connection */
    fun isConnectionLost(e: Throwable): Boolean {
        val chain = generateSequence(e) { it.cause }.take(10).toList()
        if (chain.any { it is InterruptedException || it is NotConfiguredException })
            return false
        val apiError = chain.filterIsInstance<SMBApiException>().firstOrNull()
            ?: return true
        return apiError.status in SESSION_LOST
    }

    /** List a directory, or the shares in case of [SmbPath.root]. */
    fun list(dir: SmbPath): List<SmbPath> {
        if (dir.share.isEmpty()) {
            val account = get(dir.computer).account ?: throw NotConfiguredException()
            return account.shares.map { dir.child(it, true) }
        }
        return withShare(dir) { share ->
            share.list(toNative(dir.path)).mapNotNull {
                if (it.fileName == "." || it.fileName == ".." || (it.fileAttributes and HIDDEN) != 0L)
                    null
                else
                    dir.child(it.fileName, (it.fileAttributes and DIRECTORY) != 0L)
            }
        }
    }

    /** Find files in a directory by a pattern with wildcards, upper and lower case are the same. */
    fun find(dir: SmbPath, pattern: String): List<SmbCover> = withShare(dir) { share ->
        share.list(toNative(dir.path), pattern).map {
            SmbCover(dir.child(it.fileName, (it.fileAttributes and DIRECTORY) != 0L),
                it.lastWriteTime.toEpochMillis(), it.endOfFile)
        }
    }

    /** Open a file for reading. */
    fun open(path: SmbPath): File = withShare(path) { share ->
        share.openFile(
            toNative(path.path),
            EnumSet.of(AccessMask.GENERIC_READ),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            null
        )
    }

    private fun toNative(path: String) = path.replace('/', '\\')

    private const val TIMEOUT_SECONDS = 10L

    private val DIRECTORY = FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value
    // covers things like "System Volume Information"
    private val HIDDEN = FileAttributes.FILE_ATTRIBUTE_HIDDEN.value or
            FileAttributes.FILE_ATTRIBUTE_SYSTEM.value

    private val SESSION_LOST = setOf(
        NtStatus.STATUS_USER_SESSION_DELETED,
        NtStatus.STATUS_NETWORK_SESSION_EXPIRED,
        NtStatus.STATUS_NETWORK_NAME_DELETED,
        NtStatus.STATUS_CONNECTION_DISCONNECTED,
        NtStatus.STATUS_CONNECTION_RESET,
        NtStatus.STATUS_FILE_CLOSED,
    )
}
