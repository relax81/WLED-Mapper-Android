package com.wledmapper.app.data.wled

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.annotation.RequiresApi
import com.wledmapper.app.R
import com.wledmapper.app.text.uiText
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/**
 * Sucht WLED-Controller per mDNS/DNS-SD (`_wled._tcp`) über den [NsdManager].
 * Liefert bei jeder Änderung die vollständige Liste aufgelöster Geräte.
 */
class WledDiscovery(context: Context) {

    private val nsdManager: NsdManager =
        context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager

    private val callbackExecutor: Executor = Executors.newSingleThreadExecutor()

    fun discover(): Flow<List<WledDevice>> = callbackFlow {
        val found = LinkedHashMap<String, WledDevice>()
        // Vor API 34 erlaubt NsdManager nur eine Auflösung gleichzeitig.
        val resolveMutex = Mutex()

        fun publish() {
            val snapshot = synchronized(found) { found.values.sortedBy { it.name.lowercase() } }
            trySend(snapshot)
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                close(WledException(uiText(R.string.error_discovery_start, errorCode)))
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                launch {
                    val device = resolveMutex.withLock { resolve(serviceInfo) } ?: return@launch
                    synchronized(found) { found[serviceInfo.serviceName] = device }
                    publish()
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val removed = synchronized(found) { found.remove(serviceInfo.serviceName) }
                if (removed != null) publish()
            }
        }

        trySend(emptyList())
        nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        awaitClose {
            try {
                nsdManager.stopServiceDiscovery(listener)
            } catch (_: IllegalArgumentException) {
                // Listener war bereits abgemeldet.
            }
        }
    }

    private suspend fun resolve(info: NsdServiceInfo): WledDevice? = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            resolveApi34(info)
        } else {
            resolveLegacy(info)
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private suspend fun resolveApi34(info: NsdServiceInfo): WledDevice? =
        suspendCancellableCoroutine { continuation ->
            val callback = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    if (continuation.isActive) continuation.resume(null)
                }

                override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                    val address = pickAddress(serviceInfo.hostAddresses) ?: return
                    if (continuation.isActive) {
                        continuation.resume(
                            WledDevice(
                                name = serviceInfo.serviceName,
                                host = address,
                                port = serviceInfo.port.takeIf { it > 0 } ?: 80,
                            )
                        )
                    }
                    unregister(this)
                }

                override fun onServiceLost() = Unit
                override fun onServiceInfoCallbackUnregistered() = Unit
            }
            try {
                nsdManager.registerServiceInfoCallback(info, callbackExecutor, callback)
            } catch (e: IllegalArgumentException) {
                if (continuation.isActive) continuation.resume(null)
                return@suspendCancellableCoroutine
            }
            continuation.invokeOnCancellation { unregister(callback) }
        }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun unregister(callback: NsdManager.ServiceInfoCallback) {
        try {
            nsdManager.unregisterServiceInfoCallback(callback)
        } catch (_: IllegalArgumentException) {
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolveLegacy(info: NsdServiceInfo): WledDevice? =
        suspendCancellableCoroutine { continuation ->
            nsdManager.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    if (continuation.isActive) continuation.resume(null)
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val address = serviceInfo.host?.hostAddress
                    if (continuation.isActive) {
                        continuation.resume(
                            address?.let {
                                WledDevice(
                                    name = serviceInfo.serviceName,
                                    host = it,
                                    port = serviceInfo.port.takeIf { p -> p > 0 } ?: 80,
                                )
                            }
                        )
                    }
                }
            })
        }

    private fun pickAddress(addresses: List<InetAddress>): String? =
        (addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull())?.hostAddress

    companion object {
        const val SERVICE_TYPE = "_wled._tcp"
        private const val RESOLVE_TIMEOUT_MS = 6000L
    }
}
