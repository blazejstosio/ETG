package org.etg.migration.data.adb

import android.content.Context
import android.os.Build
import android.provider.Settings
import io.github.muntashirakon.adb.PairingConnectionCtx
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.etg.migration.data.archive.EtgJson
import org.etg.migration.data.backup.AutoBackupStore
import org.etg.migration.data.shizuku.ExecResult
import org.etg.migration.data.shizuku.shellLine
import org.etg.migration.model.ExportCategory
import org.etg.migration.model.WifiNetworkEntry
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom

enum class AdbPhase { IDLE, SEARCHING, WAITING_CODE, PAIRING, CONNECTING, READY }

enum class AdbProblem { WRONG_CODE, NOT_FOUND, PAIR_AGAIN, NOT_SYSTEM }

data class AdbState(
    val paired: Boolean = false,
    val phase: AdbPhase = AdbPhase.IDLE,
    val problem: AdbProblem? = null
) {
    val ready: Boolean get() = phase == AdbPhase.READY
}

object AdbBridge {
    private const val PAIR_TIMEOUT_MS = 20_000L
    private const val INPUT_TIMEOUT_MS = 180_000
    private const val KEY_LIFETIME_MS = 24L * 60 * 60 * 1000
    private const val CHECK_PROPERTY = "debug.etg.check"

    val isSupported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    private val _state = MutableStateFlow(AdbState())
    val state: StateFlow<AdbState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    @Volatile
    private var client: AdbClient? = null

    @Volatile
    private var clientPort = 0

    val isReady: Boolean get() = client?.alive == true

    fun load(context: Context) {
        val config = AutoBackupStore.load(context)
        val neededLater = config.enabled && ExportCategory.WIFI_NETWORKS in config.categories
        val stale = System.currentTimeMillis() - AdbKeys.usedAt(context) > KEY_LIFETIME_MS
        if (!isReady && stale && !neededLater && AdbKeys.exists(context)) AdbKeys.delete(context)
        _state.update { it.copy(paired = AdbKeys.exists(context)) }
    }

    fun developerOptionsOn(context: Context): Boolean? = globalFlag(context, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED)

    fun wirelessDebuggingOn(context: Context): Boolean? = globalFlag(context, "adb_wifi_enabled")

    private fun globalFlag(context: Context, name: String): Boolean? = when {
        runCatching { Settings.Global.getInt(context.contentResolver, name, 0) == 1 }.getOrDefault(false) -> true
        Build.VERSION.SDK_INT > Build.VERSION_CODES.BAKLAVA -> null
        else -> false
    }

    fun debuggingPorts(context: Context): Flow<Int?> = AdbDiscovery.ports(context, AdbDiscovery.CONNECT)

    fun showPhase(phase: AdbPhase, problem: AdbProblem? = null) =
        _state.update { if (isReady) it.copy(phase = AdbPhase.READY, problem = null) else it.copy(phase = phase, problem = problem) }

    fun pairingPorts(context: Context): Flow<Int?> = AdbDiscovery.ports(context, AdbDiscovery.PAIRING)

    suspend fun pair(context: Context, port: Int, code: String): Boolean {
        showPhase(AdbPhase.PAIRING)
        val attempt = scope.async {
            runCatching {
                HiddenApiBypass.addHiddenApiExemptions("Lcom/android/org/conscrypt/")
                val identity = AdbKeys.load(context) ?: AdbIdentity.create()
                PairingConnectionCtx(
                    "127.0.0.1", port, code.toByteArray(), identity.privateKey, identity.certificate, "ETG"
                ).use { it.start() }
                AdbKeys.save(context, identity)
            }.getOrDefault(false)
        }
        val paired = withTimeoutOrNull(PAIR_TIMEOUT_MS) { attempt.await() } ?: false
        _state.update { it.copy(paired = AdbKeys.exists(context)) }
        showPhase(if (paired) AdbPhase.CONNECTING else AdbPhase.IDLE, if (paired) null else AdbProblem.WRONG_CODE)
        return paired
    }

    suspend fun connect(context: Context, timeoutMs: Long = 10_000L, quiet: Boolean = false): Boolean = mutex.withLock {
        if (isReady) return true
        val ssl = withContext(Dispatchers.IO) { AdbKeys.load(context)?.sslContext() } ?: return false
        if (!quiet) showPhase(AdbPhase.CONNECTING)
        val found = withTimeoutOrNull(timeoutMs) {
            AdbDiscovery.ports(context, AdbDiscovery.CONNECT).filterNotNull().mapNotNull { port ->
                withContext(Dispatchers.IO) {
                    try {
                        val candidate = AdbClient.connect(port, ssl)
                        if (!isActive) candidate.close()
                        Result.success(port to candidate)
                    } catch (e: AdbNotPairedException) {
                        Result.failure(e)
                    } catch (_: IOException) {
                        null
                    }
                }
            }.firstOrNull()
        }
        val (port, opened) = found?.getOrNull() ?: (0 to null)
        val problem = when {
            found == null -> AdbProblem.NOT_FOUND
            opened == null -> AdbProblem.PAIR_AGAIN
            !withContext(Dispatchers.IO) { isSystemShell(opened) } -> AdbProblem.NOT_SYSTEM
            else -> null
        }
        if (problem == null) {
            client = opened
            clientPort = port
            AdbKeys.markUsed(context)
        } else {
            opened?.close()
        }
        when {
            problem == null -> showPhase(AdbPhase.READY)
            !quiet || found != null -> showPhase(AdbPhase.IDLE, problem)
        }
        problem == null
    }

    private fun isSystemShell(candidate: AdbClient): Boolean = runCatching {
        val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        candidate.run("setprop $CHECK_PROPERTY $nonce")
        val seen = ProcessBuilder("getprop", CHECK_PROPERTY).start().inputStream.bufferedReader().use { it.readText().trim() }
        candidate.run("setprop $CHECK_PROPERTY ''")
        seen == nonce
    }.getOrDefault(false)

    suspend fun refresh(context: Context) {
        if (client != null) withContext(Dispatchers.IO) { runCatching { shell("true") } }
        if (isReady) return
        if (_state.value.ready) showPhase(AdbPhase.IDLE)
        val debugging = wirelessDebuggingOn(context)
        if (_state.value.phase != AdbPhase.IDLE || debugging == false || !AdbKeys.exists(context)) return
        connect(context, if (debugging == true) 10_000L else 5_000L, quiet = debugging == null)
    }

    suspend fun release(context: Context): Boolean = withContext(Dispatchers.IO) {
        runCatching { shell("settings put global adb_wifi_enabled 0") }
        client?.close()
        client = null
        AdbKeys.delete(context)
        _state.value = AdbState()
        clientPort != 0 && becameClosed(clientPort)
    }

    private suspend fun becameClosed(port: Int): Boolean {
        val address = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port)
        repeat(10) {
            delay(300)
            if (runCatching { Socket().use { it.connect(address, 500) } }.isFailure) return true
        }
        return false
    }

    private fun shell(line: String, input: File? = null): ShellOutput {
        val current = client ?: throw IOException("Not connected")
        return try {
            input?.inputStream().use { stream ->
                if (stream == null) current.run(line) else current.run(line, stream, INPUT_TIMEOUT_MS)
            }
        } catch (e: IOException) {
            if (!current.alive) showPhase(AdbPhase.IDLE)
            throw e
        }
    }

    fun exec(line: String): String = shell(line).stdout

    fun execWithInput(cmd: Array<String>, input: File?): ExecResult {
        val out = shell(shellLine(cmd), input)
        return ExecResult(out.exitCode, (out.stdout + "\n" + out.stderr).trim())
    }

    fun readSavedWifiNetworks(context: Context): List<WifiNetworkEntry> {
        val apk = shellLine(arrayOf(context.applicationInfo.sourceDir))
        val out = shell("CLASSPATH=$apk app_process /system/bin ${WifiDump::class.java.name}")
        val json = out.stdout.lineSequence().firstOrNull { it.startsWith(WifiDump.PREFIX) }
            ?: throw IOException(out.stderr.lineSequence().firstOrNull { it.isNotBlank() } ?: "No answer")
        return EtgJson.decodeFromString(json.removePrefix(WifiDump.PREFIX))
    }
}
