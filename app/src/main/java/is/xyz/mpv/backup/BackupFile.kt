package `is`.xyz.mpv.backup

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Environment
import `is`.xyz.mpv.R
import `is`.xyz.mpv.Utils
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Backups in the Download folder. They are PNG images that show what they are, the contents are in an
 * additional chunk.
 *
 * It has to be an image because of Android 11 and later: once the app was reinstalled the file counts
 * as somebody else's, and apps can get access only to media of others. The access to all files can't
 * be granted on many TVs.
 */
object BackupFile {
    class WrongPasswordException : IOException("wrong password")

    /** @param location name of the storage it's on */
    class Found(val file: File, val location: String)

    private const val NAME = "MpvTv-kopia"
    private const val EXTENSION = "png"
    private const val MAX_SIZE = 64 * 1024 * 1024

    // The case of the letters means: not needed to show the image, private, can be copied by editors
    private const val CHUNK = "mpVt"
    private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
    private const val IEND_SIZE = 12

    private const val PLAIN = 1
    private const val ENCRYPTED = 2
    private const val CIPHER = "AES/GCM/NoPadding"
    private const val SALT_SIZE = 16
    private const val IV_SIZE = 12
    private const val ITERATIONS = 200_000

    private val downloads
        get() = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    /** @param password empty to not encrypt it */
    fun write(context: Context, text: String, password: String): File {
        val now = Date()
        val data = toImage(context, now, pack(text, password))
        downloads.mkdirs()
        val name = NAME + SimpleDateFormat("-yyyy-MM-dd-HHmm", Locale.US).format(now)
        val file = generateSequence(1) { it + 1 }
            .map { File(downloads, if (it == 1) "$name.$EXTENSION" else "$name-$it.$EXTENSION") }
            .first { !it.exists() }
        try {
            file.writeBytes(data)
            if (!file.readBytes().contentEquals(data))
                throw IOException("the file is damaged")
        } catch (e: IOException) {
            file.delete()
            throw e
        }
        return file
    }

    /** Backups in the Download folder and on USB drives, the newest one first */
    fun find(context: Context): List<Found> {
        val directories = linkedMapOf(downloads to context.getString(R.string.backup_location_download))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            for (volume in Utils.getStorageVolumes(context)) {
                if (downloads.startsWith(volume.path))
                    continue
                directories[volume.path] = volume.description
                directories[File(volume.path, Environment.DIRECTORY_DOWNLOADS)] = volume.description
            }
        }
        return directories.flatMap { (directory, location) ->
            directory.listFiles().orEmpty().filter {
                it.name.startsWith(NAME, true) && it.extension.equals(EXTENSION, true) && it.isFile
            }.map { Found(it, location) }
        }.sortedByDescending { it.file.name }
    }

    /** @return contents for [unpack] */
    fun read(file: File): ByteArray {
        if (file.length() > MAX_SIZE)
            throw IOException("too big")
        return fromImage(file.readBytes())
    }

    fun isEncrypted(data: ByteArray) = data[0].toInt() == ENCRYPTED

    fun unpack(data: ByteArray, password: String): String {
        val body = data.copyOfRange(1, data.size)
        val compressed = when (data[0].toInt()) {
            PLAIN -> body
            ENCRYPTED -> {
                if (body.size < SALT_SIZE + IV_SIZE)
                    throw IOException("not a backup")
                if (password.isEmpty())
                    throw WrongPasswordException()
                try {
                    val cipher = createCipher(Cipher.DECRYPT_MODE, password,
                        body.copyOf(SALT_SIZE), body.copyOfRange(SALT_SIZE, SALT_SIZE + IV_SIZE))
                    cipher.doFinal(body, SALT_SIZE + IV_SIZE, body.size - SALT_SIZE - IV_SIZE)
                } catch (_: GeneralSecurityException) {
                    throw WrongPasswordException()
                }
            }
            else -> throw IOException("unknown format")
        }
        return GZIPInputStream(compressed.inputStream()).use { String(it.readBytes()) }
    }

    private fun pack(text: String, password: String): ByteArray {
        val compressed = ByteArrayOutputStream()
        GZIPOutputStream(compressed).use { it.write(text.toByteArray()) }
        if (password.isEmpty())
            return byteArrayOf(PLAIN.toByte()) + compressed.toByteArray()
        val random = SecureRandom()
        val salt = ByteArray(SALT_SIZE).also { random.nextBytes(it) }
        val iv = ByteArray(IV_SIZE).also { random.nextBytes(it) }
        val cipher = createCipher(Cipher.ENCRYPT_MODE, password, salt, iv)
        return byteArrayOf(ENCRYPTED.toByte()) + salt + iv + cipher.doFinal(compressed.toByteArray())
    }

    private fun createCipher(mode: Int, password: String, salt: ByteArray, iv: ByteArray): Cipher {
        // with SHA-256 it's only available since Android 8
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
            .generateSecret(PBEKeySpec(password.toCharArray(), salt, ITERATIONS, 256)).encoded
        return Cipher.getInstance(CIPHER).apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        }
    }

    private fun toImage(context: Context, date: Date, data: ByteArray): ByteArray {
        val image = ByteArrayOutputStream().also {
            draw(context, date).compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        val content = CHUNK.toByteArray() + data
        val crc = CRC32().apply { update(content) }.value.toInt()
        // the last chunk marks the end of the image
        val end = image.size - IEND_SIZE
        return image.copyOf(end) + toBytes(data.size) + content + toBytes(crc) +
                image.copyOfRange(end, image.size)
    }

    private fun toBytes(value: Int) = ByteArray(4) { (value ushr (24 - 8 * it)).toByte() }

    private fun fromImage(image: ByteArray): ByteArray {
        val input = DataInputStream(image.inputStream())
        try {
            val signature = ByteArray(PNG_SIGNATURE.size).also { input.readFully(it) }
            if (!signature.contentEquals(PNG_SIGNATURE))
                throw IOException("not an image")
            while (true) {
                val size = input.readInt()
                if (size < 0 || size > input.available())
                    throw IOException("the file is damaged")
                val content = ByteArray(4 + size).also { input.readFully(it) }
                val crc = input.readInt()
                if (String(content, 0, 4, Charsets.US_ASCII) != CHUNK)
                    continue
                if (size == 0 || CRC32().apply { update(content) }.value.toInt() != crc)
                    throw IOException("the file is damaged")
                return content.copyOfRange(4, content.size)
            }
        } catch (e: EOFException) {
            throw IOException("not a backup", e)
        }
    }

    private fun draw(context: Context, date: Date): Bitmap {
        val bitmap = Bitmap.createBitmap(960, 540, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(24, 16, 28))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
        }
        fun line(text: String, size: Float, y: Float) {
            paint.textSize = size
            canvas.drawText(text, 480f, y, paint)
        }
        line(context.getString(R.string.backup_image_title), 56f, 220f)
        line(SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(date), 40f, 290f)
        line(context.getString(R.string.backup_image_note), 26f, 370f)
        return bitmap
    }
}
