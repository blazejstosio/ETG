package org.etg.migration.data.adb

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

class AdbNotPairedException(cause: Throwable) : IOException("The phone does not accept the ETG key", cause)

class ShellOutput(val exitCode: Int, val stdout: String, val stderr: String)

internal class ShellPackets(private val limit: Int = 32 * 1024 * 1024) {
    private val pending = ByteArrayOutputStream()
    private val stdout = ByteArrayOutputStream()
    private val stderr = ByteArrayOutputStream()

    var exitCode: Int? = null
        private set

    fun feed(data: ByteArray) {
        pending.write(data)
        val bytes = pending.toByteArray()
        var at = 0
        while (bytes.size - at >= HEADER) {
            val length = ByteBuffer.wrap(bytes, at + 1, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (length < 0 || length > limit) throw IOException("Broken shell packet")
            if (bytes.size - at - HEADER < length) break
            when (bytes[at].toInt()) {
                STDOUT -> append(stdout, bytes, at + HEADER, length)
                STDERR -> append(stderr, bytes, at + HEADER, length)
                EXIT -> exitCode = if (length > 0) bytes[at + HEADER].toInt() and 0xFF else -1
            }
            at += HEADER + length
        }
        pending.reset()
        pending.write(bytes, at, bytes.size - at)
    }

    fun result() = ShellOutput(exitCode ?: -1, stdout.toString("UTF-8"), stderr.toString("UTF-8"))

    private fun append(target: ByteArrayOutputStream, bytes: ByteArray, offset: Int, length: Int) {
        if (target.size() + length > limit) throw IOException("The command returned too much data")
        target.write(bytes, offset, length)
    }

    companion object {
        const val HEADER = 5
        const val STDIN = 0
        const val STDOUT = 1
        const val STDERR = 2
        const val EXIT = 3
        const val CLOSE_STDIN = 4

        fun packet(id: Int, payload: ByteArray, length: Int): ByteArray =
            ByteBuffer.allocate(HEADER + length).order(ByteOrder.LITTLE_ENDIAN)
                .put(id.toByte()).putInt(length).put(payload, 0, length).array()
    }
}

internal class AdbMessage(val command: Int, val arg0: Int, val arg1: Int, val data: ByteArray) {
    fun writeTo(output: OutputStream) {
        val packet = ByteBuffer.allocate(HEADER + data.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(command).putInt(arg0).putInt(arg1).putInt(data.size)
            .putInt(data.sumOf { it.toInt() and 0xFF }).putInt(command.inv())
            .put(data).array()
        output.write(packet)
        output.flush()
    }

    companion object {
        const val HEADER = 24
        const val VERSION = 0x01000001
        const val TLS_VERSION = 0x01000000
        const val MAX_DATA = 256 * 1024
        const val CNXN = 0x4e584e43
        const val STLS = 0x534c5453
        const val OPEN = 0x4e45504f
        const val OKAY = 0x59414b4f
        const val WRTE = 0x45545257
        const val CLSE = 0x45534c43

        fun readFrom(input: DataInputStream): AdbMessage {
            val header = ByteArray(HEADER)
            input.readFully(header)
            val fields = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val command = fields.int
            val arg0 = fields.int
            val arg1 = fields.int
            val length = fields.int
            fields.int
            if (fields.int != command.inv() || length !in 0..MAX_DATA) throw IOException("Broken ADB message")
            return AdbMessage(command, arg0, arg1, ByteArray(length).also { input.readFully(it) })
        }
    }
}

internal class AdbClient private constructor(private val socket: Socket, private val maxData: Int) : Closeable {
    private val input = DataInputStream(socket.getInputStream())
    private val output = socket.getOutputStream()
    private var lastId = 0

    @Volatile
    var alive = true
        private set

    @Synchronized
    fun run(command: String, stdin: InputStream? = null, timeoutMs: Int = 30_000): ShellOutput {
        if (!alive) throw IOException("Not connected")
        try {
            socket.soTimeout = timeoutMs
            return exchange(command, stdin)
        } catch (e: IOException) {
            close()
            throw e
        }
    }

    private fun exchange(command: String, stdin: InputStream?): ShellOutput {
        val id = ++lastId
        send(AdbMessage.OPEN, id, 0, "shell,v2,raw:$command\u0000".toByteArray())
        val shell = ShellPackets()
        val buffer = ByteArray(maxData - ShellPackets.HEADER)
        var remote = 0
        var stdinOpen = true
        while (true) {
            val message = AdbMessage.readFrom(input)
            if (message.arg1 != id) continue
            when (message.command) {
                AdbMessage.OKAY -> {
                    remote = message.arg0
                    if (stdinOpen) {
                        val count = stdin?.read(buffer) ?: -1
                        stdinOpen = count >= 0
                        val type = if (stdinOpen) ShellPackets.STDIN else ShellPackets.CLOSE_STDIN
                        send(AdbMessage.WRTE, id, remote, ShellPackets.packet(type, buffer, count.coerceAtLeast(0)))
                    }
                }
                AdbMessage.WRTE -> {
                    shell.feed(message.data)
                    send(AdbMessage.OKAY, id, remote)
                    if (shell.exitCode != null) {
                        send(AdbMessage.CLSE, id, remote)
                        return shell.result()
                    }
                }
                AdbMessage.CLSE -> {
                    if (remote == 0) throw IOException("The phone rejected the command")
                    send(AdbMessage.CLSE, id, remote)
                    return shell.result()
                }
            }
        }
    }

    private fun send(command: Int, arg0: Int, arg1: Int, data: ByteArray = ByteArray(0)) =
        AdbMessage(command, arg0, arg1, data).writeTo(output)

    override fun close() {
        alive = false
        runCatching { socket.close() }
    }

    companion object {
        fun connect(port: Int, ssl: SSLContext, timeoutMs: Int = 5_000): AdbClient {
            val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
            val plain = Socket()
            try {
                plain.connect(InetSocketAddress(loopback, port), timeoutMs)
                plain.tcpNoDelay = true
                plain.soTimeout = timeoutMs
                val banner = "host::features=shell_v2,cmd".toByteArray()
                AdbMessage(AdbMessage.CNXN, AdbMessage.VERSION, AdbMessage.MAX_DATA, banner).writeTo(plain.getOutputStream())
                if (AdbMessage.readFrom(DataInputStream(plain.getInputStream())).command != AdbMessage.STLS) {
                    throw IOException("This port does not use TLS")
                }
                AdbMessage(AdbMessage.STLS, AdbMessage.TLS_VERSION, 0, ByteArray(0)).writeTo(plain.getOutputStream())
                return secure(plain, port, ssl)
            } catch (e: Exception) {
                runCatching { plain.close() }
                throw e as? IOException ?: IOException(e)
            }
        }

        private fun secure(plain: Socket, port: Int, ssl: SSLContext): AdbClient = try {
            val tls = ssl.socketFactory.createSocket(plain, "127.0.0.1", port, true) as SSLSocket
            tls.useClientMode = true
            tls.startHandshake()
            val hello = AdbMessage.readFrom(DataInputStream(tls.inputStream))
            if (hello.command != AdbMessage.CNXN) throw IOException("Unexpected answer from the phone")
            AdbClient(tls, hello.arg1.coerceIn(4 * 1024, AdbMessage.MAX_DATA))
        } catch (e: SocketTimeoutException) {
            throw e
        } catch (e: IOException) {
            throw AdbNotPairedException(e)
        }
    }
}
