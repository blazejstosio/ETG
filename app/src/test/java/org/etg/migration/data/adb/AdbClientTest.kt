package org.etg.migration.data.adb

import org.etg.migration.data.shizuku.shellLine
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import java.security.PublicKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread
import kotlin.random.Random

class AdbClientTest {
    private class FakeAdbd(private val accepted: PublicKey, private val chunk: Int = 4 * 1024) {
        private val identity = AdbIdentity.create()
        private val server = ServerSocket(0, 1, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        val port: Int get() = server.localPort
        val commands = mutableListOf<String>()
        val stdin = ByteArrayOutputStream()

        init {
            thread(isDaemon = true) { runCatching { serve(server.accept()) } }
        }

        fun close() = server.close()

        private fun ssl(): SSLContext {
            val store = KeyStore.getInstance("PKCS12").apply {
                load(null)
                setKeyEntry("adbd", identity.privateKey, CharArray(0), arrayOf(identity.certificate))
            }
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, CharArray(0)) }
            val trust = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String?) {
                    if (chain.first().publicKey != accepted) throw CertificateException("unknown key")
                }

                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            return SSLContext.getInstance("TLSv1.3").apply { init(keys.keyManagers, arrayOf(trust), null) }
        }

        private fun serve(plain: Socket) {
            val hello = AdbMessage.readFrom(DataInputStream(plain.getInputStream()))
            check(hello.command == AdbMessage.CNXN)
            AdbMessage(AdbMessage.STLS, AdbMessage.TLS_VERSION, 0, ByteArray(0)).writeTo(plain.getOutputStream())
            check(AdbMessage.readFrom(DataInputStream(plain.getInputStream())).command == AdbMessage.STLS)
            val tls = ssl().socketFactory.createSocket(plain, null, plain.port, true) as SSLSocket
            tls.useClientMode = false
            tls.needClientAuth = true
            tls.startHandshake()
            val input = DataInputStream(tls.inputStream)
            val output = tls.outputStream
            AdbMessage(AdbMessage.CNXN, AdbMessage.VERSION, chunk, "device::".toByteArray()).writeTo(output)
            while (true) {
                val open = AdbMessage.readFrom(input)
                if (open.command != AdbMessage.OPEN) continue
                val command = String(open.data).trimEnd('\u0000')
                commands += command
                if (command.endsWith("reject")) {
                    AdbMessage(AdbMessage.CLSE, 0, open.arg0, ByteArray(0)).writeTo(output)
                    continue
                }
                AdbMessage(AdbMessage.OKAY, 77, open.arg0, ByteArray(0)).writeTo(output)
                val pending = ByteArrayOutputStream()
                var closed = false
                while (!closed) {
                    val message = AdbMessage.readFrom(input)
                    if (message.command != AdbMessage.WRTE) continue
                    check(message.data.size <= chunk)
                    val packet = ByteBuffer.wrap(message.data).order(ByteOrder.LITTLE_ENDIAN)
                    val id = packet.get().toInt()
                    val length = packet.int
                    if (id == ShellPackets.CLOSE_STDIN) closed = true else pending.write(message.data, ShellPackets.HEADER, length)
                    AdbMessage(AdbMessage.OKAY, 77, open.arg0, ByteArray(0)).writeTo(output)
                }
                stdin.write(pending.toByteArray())
                val answer = packet(ShellPackets.STDOUT, "out:$command".toByteArray()) +
                    packet(ShellPackets.STDERR, "err".toByteArray()) + packet(ShellPackets.EXIT, byteArrayOf(3))
                answer.toList().chunked(7).forEach {
                    AdbMessage(AdbMessage.WRTE, 77, open.arg0, it.toByteArray()).writeTo(output)
                }
            }
        }

        private fun packet(id: Int, data: ByteArray) = ShellPackets.packet(id, data, data.size)
    }

    private val identity = AdbIdentity.create()
    private var adbd: FakeAdbd? = null

    private fun connect(accepted: PublicKey = identity.certificate.publicKey): AdbClient {
        val server = FakeAdbd(accepted).also { adbd = it }
        return AdbClient.connect(server.port, identity.sslContext())
    }

    @After
    fun stop() {
        adbd?.close()
    }

    @Test
    fun runsManyCommandsOverOneConnection() {
        connect().use { client ->
            repeat(50) { i ->
                val out = client.run("echo $i")
                assertEquals("out:shell,v2,raw:echo $i", out.stdout)
                assertEquals("err", out.stderr)
                assertEquals(3, out.exitCode)
            }
        }
    }

    @Test
    fun sendsWholeInput() {
        val data = Random(1).nextBytes(700_001)
        connect().use { it.run("write", data.inputStream()) }
        assertArrayEquals(data, adbd!!.stdin.toByteArray())
    }

    @Test
    fun rejectedCommandFails() {
        val client = connect()
        assertThrows(IOException::class.java) { client.run("reject") }
        assertFalse(client.alive)
    }

    @Test
    fun unknownKeyMeansPairingIsNeeded() {
        assertThrows(AdbNotPairedException::class.java) { connect(AdbIdentity.create().certificate.publicKey) }
    }

    @Test
    fun closedPortIsNotAPairingProblem() {
        val port = ServerSocket(0).use { it.localPort }
        val error = assertThrows(IOException::class.java) { AdbClient.connect(port, identity.sslContext()) }
        assertFalse(error is AdbNotPairedException)
    }

    @Test
    fun identitySurvivesSaving() {
        val restored = AdbIdentity.restore(identity.privateKey.encoded, identity.certificate.encoded)
        restored.certificate.verify(identity.certificate.publicKey)
        assertEquals(identity.certificate, restored.certificate)
        assertTrue(restored.privateKey.encoded.contentEquals(identity.privateKey.encoded))
    }

    @Test
    fun shellLineKeepsArgumentsApart() {
        assertEquals("settings put system name ''", shellLine(arrayOf("settings", "put", "system", "name", "")))
        assertEquals("echo 'a b' 'it'\\''s' '\$(id)' 'ż'", shellLine(arrayOf("echo", "a b", "it's", "\$(id)", "ż")))
    }
}
