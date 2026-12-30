package `is`.xyz.mpv.tv

import android.content.Context
import android.net.Uri
import android.util.Log
import `is`.xyz.mpv.R
import `is`.xyz.mpv.smb.SmbAccountStore
import `is`.xyz.mpv.smb.SmbClient
import `is`.xyz.mpv.smb.SmbPath
import `is`.xyz.mpv.smb.SmbPickerFragment
import `is`.xyz.mpv.xtream.XtreamAccountStore
import `is`.xyz.mpv.xtream.XtreamClient
import `is`.xyz.mpv.xtream.XtreamException
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URL
import kotlin.math.abs

/** Loads the channels of a [TvList] and keeps a copy, so that they're there at once the next time. */
object TvChannels {
    /** @param time when the list was requested, in ms */
    class Entry(val playlist: TvPlaylist, private val time: Long) {
        // the clock of a TV can be wrong for a while after it's turned on
        val isOutdated get() = abs(System.currentTimeMillis() - time) > MAX_AGE
    }

    private const val TAG = "mpv"
    // to be increased when the contents of the files change
    private const val FORMAT = 2
    private const val MAX_AGE = 6 * 3600_000L
    // stands for the real address, which contains the credentials
    private const val XTREAM_PREFIX = "xtream-live:"

    private val memory = mutableMapOf<String, Entry>()

    /** What was loaded the last time, null if there is nothing usable. Not for the UI thread. */
    @Synchronized
    fun getSaved(context: Context, list: TvList): Entry? {
        val entry = memory[list.id] ?: try {
            getFile(context, list.id).takeIf { it.exists() }?.let { read(it) }
        } catch (e: IOException) {
            Log.w(TAG, "Failed to read saved channels", e)
            null
        } ?: return null
        memory[list.id] = entry
        // the user may have chosen other groups since then
        if (list.type == TvListType.XTREAM && entry.playlist.groups.map { it.id } !=
            TvListStore.loadChosenGroups(context, list).orEmpty().map { it.id })
            return null
        return entry
    }

    /** Asks the provider. Blocks for up to a minute, any failure is an [IOException]. */
    fun load(context: Context, list: TvList): Entry {
        val time = System.currentTimeMillis()
        val playlist = when (list.type) {
            TvListType.XTREAM -> loadXtream(context, list)
            TvListType.URL ->
                XtreamClient.openAddress(URL(list.address)) { M3uParser.parse(it, list.address) }
            TvListType.SMB -> readSmb(context, list.address) { M3uParser.parse(it, null) }
            TvListType.FILE -> openFile(context, list.address).use { M3uParser.parse(it, null) }
        }
        val entry = Entry(playlist, time)
        save(context, list, entry)
        return entry
    }

    private fun loadXtream(context: Context, list: TvList): TvPlaylist {
        val account = XtreamAccountStore.load(context)
            ?: throw XtreamException(XtreamException.Reason.LOGIN)
        val chosen = TvListStore.loadChosenGroups(context, list).orEmpty()
        val channels = XtreamClient.getLiveStreams(account, chosen.map { it.id }.toSet())
            .groupBy { it.category }
        return TvPlaylist(chosen.map { TvGroup(it.id, it.name) }, chosen.flatMap { group ->
            channels[group.id].orEmpty().map {
                TvChannel(it.id, it.name, it.logo, group.id, it.guideId, XTREAM_PREFIX + it.id,
                    archive = it.archiveDays?.let { days ->
                        TvArchive(TvArchive.Mode.XTREAM, TvArchive.limitDays(days))
                    })
            }
        }.distinctBy { it.key })
    }

    fun <T> readSmb(context: Context, address: String, read: (InputStream) -> T): T {
        SmbAccountStore.applyAll(context)
        try {
            return SmbClient.open(SmbPath.fromUrl(address, false)).use { file ->
                file.inputStream.use(read)
            }
        } catch (e: RuntimeException) {
            // what smbj throws if the computer refuses something
            throw IOException(e.message, e)
        }
    }

    fun openFile(context: Context, path: String): InputStream = try {
        if (path.startsWith("content://"))
            context.contentResolver.openInputStream(Uri.parse(path)) ?: throw IOException("no data")
        else
            File(path).inputStream()
    } catch (e: SecurityException) {
        throw IOException(e.message, e)
    }

    /**
     * Real addresses of a channel, in the order in which they should be tried. Must not be logged.
     * @return empty if the account is gone
     */
    fun resolve(context: Context, channel: TvChannel): List<String> {
        val id = getXtreamId(channel) ?: return listOf(channel.url)
        val account = XtreamAccountStore.load(context) ?: return emptyList()
        val base = account.server + "/live/" + Uri.encode(account.user) + "/" +
                Uri.encode(account.password) + "/" + Uri.encode(id)
        // some accounts permit only one of these
        return listOf("$base.ts", "$base.m3u8")
    }

    /** @return null if this channel doesn't come from the account */
    fun getXtreamId(channel: TvChannel) =
        if (channel.url.startsWith(XTREAM_PREFIX)) channel.url.removePrefix(XTREAM_PREFIX) else null

    fun describeError(context: Context, list: TvList, error: Throwable): String = when {
        error is NoChannelsException -> context.getString(R.string.tv_error_no_channels)
        list.type == TvListType.XTREAM -> XtreamClient.describeError(context, error)
        list.type == TvListType.SMB -> SmbPickerFragment.describeError(
            context, SmbPath.fromUrl(list.address, false).computer, error)
        list.type == TvListType.FILE -> context.getString(R.string.tv_error_file)
        error is XtreamException && error.reason != XtreamException.Reason.SERVER ->
            context.getString(R.string.tv_error_address)
        else -> XtreamClient.describeError(context, error)
    }

    @Synchronized
    fun forget(context: Context, id: String) {
        memory.remove(id)
        getFile(context, id).delete()
    }

    // The addresses in here can contain credentials, so this must stay out of backups
    private fun getFile(context: Context, id: String) =
        File(File(context.noBackupFilesDir, "tv_lists"), id)

    @Synchronized
    private fun save(context: Context, list: TvList, entry: Entry) {
        // it may have been removed in the meantime
        if (TvListStore.load(context).none { it.id == list.id })
            return
        memory[list.id] = entry
        val file = getFile(context, list.id)
        val temporary = File(file.path + ".tmp")
        try {
            file.parentFile?.mkdirs()
            write(temporary, entry.playlist)
            if (temporary.renameTo(file))
                return
        } catch (e: IOException) {
            Log.w(TAG, "Failed to save channels", e)
        }
        // never leave half of a list behind
        temporary.delete()
    }

    private fun write(file: File, playlist: TvPlaylist) {
        DataOutputStream(file.outputStream().buffered()).use { out ->
            out.writeInt(FORMAT)
            out.writeLong(System.currentTimeMillis())
            out.writeInt(playlist.groups.size)
            for (group in playlist.groups) {
                out.writeUTF(group.id)
                out.writeUTF(group.name)
            }
            out.writeInt(playlist.guideAddresses.size)
            for (address in playlist.guideAddresses)
                out.writeUTF(address)
            out.writeInt(playlist.channels.size)
            for (channel in playlist.channels) {
                with (channel) {
                    for (text in arrayOf(key, name, logo, group, guideId, url, userAgent, referrer))
                        out.writeUTF(text)
                    out.writeUTF(archive?.mode?.name.orEmpty())
                    if (archive != null) {
                        out.writeInt(archive.days)
                        out.writeUTF(archive.source)
                        out.writeLong(archive.correction)
                    }
                }
            }
        }
    }

    private fun read(file: File): Entry? = DataInputStream(file.inputStream().buffered()).use { input ->
        if (input.readInt() != FORMAT)
            return null
        val time = input.readLong()
        val groups = List(input.readInt()) { TvGroup(input.readUTF(), input.readUTF()) }
        val guides = List(input.readInt()) { input.readUTF() }
        val channels = List(input.readInt()) {
            TvChannel(input.readUTF(), input.readUTF(), input.readUTF(), input.readUTF(), input.readUTF(),
                input.readUTF(), input.readUTF(), input.readUTF(), readArchive(input))
        }
        Entry(TvPlaylist(groups, channels, guides), time)
    }

    private fun readArchive(input: DataInputStream): TvArchive? {
        val mode = input.readUTF().ifEmpty { return null }
        return TvArchive(TvArchive.Mode.entries.find { it.name == mode } ?: throw IOException("unknown archive"),
            input.readInt(), input.readUTF(), input.readLong())
    }
}
