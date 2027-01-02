package org.etg.migration.data.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import java.net.NetworkInterface

internal object AdbDiscovery {
    const val PAIRING = "_adb-tls-pairing._tcp"
    const val CONNECT = "_adb-tls-connect._tcp"
    private const val RESOLVE_ATTEMPTS = 5

    @Suppress("DEPRECATION")
    fun ports(context: Context, type: String): Flow<Int?> = callbackFlow {
        val nsd = context.getSystemService(NsdManager::class.java)
        if (nsd == null) {
            close()
            return@callbackFlow
        }

        fun resolve(service: NsdServiceInfo, attempt: Int) {
            val listener = object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                    if (attempt < RESOLVE_ATTEMPTS) launch {
                        delay(400)
                        resolve(service, attempt + 1)
                    }
                }

                override fun onServiceResolved(info: NsdServiceInfo) {
                    if (info.port > 0 && isThisPhone(info)) trySend(info.port)
                }
            }
            runCatching { nsd.resolveService(service, listener) }
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) = resolve(info, 1)
            override fun onServiceLost(info: NsdServiceInfo) {
                trySend(null)
            }

            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                close()
            }
        }
        runCatching { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener) }.onFailure { close() }
        awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
    }

    @Suppress("DEPRECATION")
    private fun isThisPhone(info: NsdServiceInfo): Boolean {
        val host = info.host ?: return false
        return host.isLoopbackAddress || runCatching { NetworkInterface.getByInetAddress(host) != null }.getOrDefault(false)
    }
}
