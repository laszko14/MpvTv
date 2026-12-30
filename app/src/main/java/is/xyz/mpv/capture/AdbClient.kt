package `is`.xyz.mpv.capture

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAKeyGenParameterSpec
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import kotlin.concurrent.thread

/**
 * Runs commands on this device through its own debugging service (adbd), which is allowed to do more
 * than an app. Only the few parts of the protocol that are needed for that, see
 * https://android.googlesource.com/platform/packages/modules/adb/+/refs/heads/main/protocol.txt
 */
class AdbClient private constructor(private val socket: Socket, private val onClosed: (AdbClient) -> Unit) :
    Closeable {
    /** Debugging is on, but the user hasn't allowed it for this app */
    class NotAllowedException : IOException("not allowed")

    private class Message(val command: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

    private class Stream(val onLine: (String) -> Unit, val onEnd: () -> Unit) {
        private val line = ByteArrayOutputStream()

        fun receive(data: ByteArray) {
            for (byte in data) {
                when (byte.toInt()) {
                    '\n'.code -> flush()
                    '\r'.code -> {}
                    else -> if (line.size() < MAX_LINE) line.write(byte.toInt())
                }
            }
        }

        fun flush() {
            if (line.size() == 0)
                return
            val text = String(line.toByteArray())
            line.reset()
            onLine(text)
        }
    }

    private val input = DataInputStream(socket.getInputStream().buffered())
    private val output = socket.getOutputStream()
    private val streams = ConcurrentHashMap<Int, Stream>()
    private val lastId = AtomicInteger()

    /**
     * Runs a command. It's stopped if the connection is closed.
     * [onEnd] is always called once, both can be called on any thread.
     */
    fun run(command: String, onLine: (String) -> Unit, onEnd: () -> Unit) {
        val id = lastId.incrementAndGet()
        streams[id] = Stream(onLine, onEnd)
        try {
            // With a terminal output isn't held back, and the command notices when the connection is gone
            send(OPEN, id, 0, "shell,pty:$command\u0000".toByteArray())
        } catch (_: IOException) {
            close()
            // the reading thread ends all commands too, unless it's done with that already
            streams.remove(id)?.onEnd?.invoke()
        }
    }

    val isClosed get() = socket.isClosed

    override fun close() {
        try {
            socket.close()
        } catch (_: IOException) {}
    }

    private fun readAll() {
        try {
            while (true) {
                val message = receive()
                val stream = streams[message.arg1]
                when (message.command) {
                    WRITE -> if (stream != null) {
                        send(OKAY, message.arg1, message.arg0)
                        stream.receive(message.data)
                    }
                    CLOSE -> if (stream != null) {
                        streams.remove(message.arg1)
                        send(CLOSE, message.arg1, message.arg0)
                        stream.flush()
                        stream.onEnd()
                    }
                }
            }
        } catch (_: IOException) {
            // closed by either side
        } finally {
            close()
            streams.keys.toList().forEach { id -> streams.remove(id)?.onEnd?.invoke() }
            onClosed(this)
        }
    }

    private fun send(command: Int, arg0: Int, arg1: Int, data: ByteArray = ByteArray(0)) {
        val buffer = ByteBuffer.allocate(HEADER_SIZE + data.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(command).putInt(arg0).putInt(arg1).putInt(data.size)
            .putInt(data.sumOf { it.toInt() and 0xff }).putInt(command.inv()).put(data)
        synchronized(output) {
            output.write(buffer.array())
            output.flush()
        }
    }

    private fun receive(): Message {
        val header = ByteArray(HEADER_SIZE).also { input.readFully(it) }
        val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val command = buffer.getInt()
        val arg0 = buffer.getInt()
        val arg1 = buffer.getInt()
        val size = buffer.getInt()
        if (buffer.getInt(HEADER_SIZE - 4) != command.inv() || size !in 0..MAX_DATA)
            throw IOException("not adb")
        return Message(command, arg0, arg1, ByteArray(size).also { input.readFully(it) })
    }

    private fun logIn(key: AdbKey, ask: Boolean) {
        socket.soTimeout = TIMEOUT
        send(CONNECT, VERSION, MAX_DATA, "host::\u0000".toByteArray())
        var message = receive()
        if (message.command == AUTH && message.arg0 == AUTH_TOKEN) {
            send(AUTH, AUTH_SIGNATURE, 0, key.sign(message.data))
            message = receive()
            if (message.command == AUTH) {
                if (!ask)
                    throw NotAllowedException()
                send(AUTH, AUTH_PUBLIC_KEY, 0, key.publicKey)
                socket.soTimeout = ASK_TIMEOUT
                try {
                    message = receive()
                } catch (_: IOException) {
                    // refused or not answered
                    throw NotAllowedException()
                }
            }
        }
        if (message.command == AUTH)
            throw NotAllowedException()
        if (message.command != CONNECT)
            throw IOException("unexpected answer")
        socket.soTimeout = 0
    }

    companion object {
        private const val PORT = 5555
        private const val TIMEOUT = 10_000
        private const val ASK_TIMEOUT = 60_000

        private const val HEADER_SIZE = 24
        private const val MAX_DATA = 256 * 1024
        private const val MAX_LINE = 4096
        private const val VERSION = 0x01000000

        // four letters each, the first one is the lowest byte
        private const val CONNECT = 0x4e584e43
        private const val AUTH = 0x48545541
        private const val OPEN = 0x4e45504f
        private const val OKAY = 0x59414b4f
        private const val CLOSE = 0x45534c43
        private const val WRITE = 0x45545257

        private const val AUTH_TOKEN = 1
        private const val AUTH_SIGNATURE = 2
        private const val AUTH_PUBLIC_KEY = 3

        /**
         * Blocks, with [ask] for as long as the system asks the user for permission.
         * @param ask if false and it isn't allowed yet it's a [NotAllowedException]
         * @param onClosed called once, on another thread, when a connection that was made is gone
         */
        fun connect(keyFile: File, ask: Boolean, onClosed: (AdbClient) -> Unit): AdbClient {
            val key = AdbKey.load(keyFile)
            val socket = Socket()
            try {
                val address = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
                socket.connect(InetSocketAddress(address, PORT), TIMEOUT)
                socket.tcpNoDelay = true
                val client = AdbClient(socket, onClosed)
                client.logIn(key, ask)
                thread(name = "adb") { client.readAll() }
                return client
            } catch (e: Throwable) {
                socket.close()
                throw e
            }
        }
    }
}

/** Identifies this app to the debugging service. Whoever has it can control the device. */
private class AdbKey(private val key: RSAPrivateKey) {
    /** What the service signs is only the SHA-1 hash, but the padding has to be complete */
    fun sign(token: ByteArray): ByteArray {
        val end = SHA1_PREFIX + token
        val block = ByteArray(SIZE) { 0xff.toByte() }
        block[0] = 0
        block[1] = 1
        block[SIZE - end.size - 1] = 0
        end.copyInto(block, SIZE - end.size)
        return with (Cipher.getInstance("RSA/ECB/NoPadding")) {
            init(Cipher.ENCRYPT_MODE, key)
            doFinal(block)
        }
    }

    /** In the format of Android: number of words, -1 / n mod 2^32, n, 2^4096 mod n, exponent */
    val publicKey: ByteArray get() {
        val n = key.modulus
        val word = BigInteger.ONE.shiftLeft(32)
        val buffer = ByteBuffer.allocate(4 + 4 + SIZE + SIZE + 4).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(SIZE / 4)
            .putInt(n.modInverse(word).negate().toInt())
            .put(littleEndian(n))
            .put(littleEndian(BigInteger.ONE.shiftLeft(SIZE * 8 * 2).mod(n)))
            .putInt(EXPONENT.toInt())
        return "${Base64.encodeToString(buffer.array(), Base64.NO_WRAP)} MpvTv\u0000".toByteArray()
    }

    private fun littleEndian(value: BigInteger): ByteArray {
        val bytes = value.toByteArray().reversedArray()
        // there can be a zero for the sign, or fewer bytes
        return bytes.copyOf(SIZE)
    }

    companion object {
        private const val SIZE = 256
        // on Android the saved key may not tell it
        private val EXPONENT = RSAKeyGenParameterSpec.F4
        private val SHA1_PREFIX = byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03,
            0x02, 0x1a, 0x05, 0x00, 0x04, 0x14)

        fun load(file: File): AdbKey {
            val encoded = if (file.isFile) {
                file.readBytes()
            } else {
                val new = KeyPairGenerator.getInstance("RSA").run {
                    initialize(RSAKeyGenParameterSpec(SIZE * 8, EXPONENT))
                    generateKeyPair().private.encoded
                }
                val temporary = File(file.path + ".new")
                temporary.writeBytes(new)
                if (!temporary.renameTo(file))
                    throw IOException("can't save the key")
                new
            }
            val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(encoded))
            return AdbKey(key as RSAPrivateKey)
        }
    }
}
