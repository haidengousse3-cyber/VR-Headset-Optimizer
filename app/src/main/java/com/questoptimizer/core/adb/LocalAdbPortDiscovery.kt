package com.questoptimizer.core.adb

import android.annotation.SuppressLint
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.ext.SdkExtensions
import java.io.IOException
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/** Discover a wireless-debugging connection port whose advertised address belongs to this headset. */
internal class LocalAdbPortDiscovery(context: Context) {
    private val manager = context.getSystemService(NsdManager::class.java)
    private val wifiManager = context.getSystemService(WifiManager::class.java)

    @Suppress("DEPRECATION") // resolveService is available on every supported Android version.
    @SuppressLint("NewApi") // supportsModernNsd includes Android 13's extension 7.
    suspend fun discover(timeoutMillis: Long): Int {
        val nsd = manager ?: throw IOException("Network service discovery is unavailable")
        val discovery = DiscoverySession(nsd)
        // Android 12 needs this lock even in the foreground. The service may also need it
        // while the user is in a game on later OS versions, so keep it only for discovery.
        val multicastLock = wifiManager?.createMulticastLock("questoptimizer-adb-discovery")
            ?.apply { setReferenceCounted(false) }
        try {
            multicastLock?.acquire()
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery)
            return withTimeoutOrNull(timeoutMillis) {
                for (service in discovery.services) {
                    // Android 12 can resolve only one service at a time. Remote peers can be
                    // encountered before the local headset, so process each result sequentially.
                    val info = resolve(nsd, service) ?: continue
                    val addresses = if (supportsModernNsd()) {
                        info.hostAddresses
                    } else {
                        listOfNotNull(info.host)
                    }
                    if (info.port in 1..65535 && addresses.any(::isLocalAddress)) {
                        return@withTimeoutOrNull info.port
                    }
                }
                null
            } ?: throw IOException("No local wireless ADB connection port was discovered")
        } finally {
            try {
                discovery.stop()
            } finally {
                if (multicastLock?.isHeld == true) multicastLock.release()
            }
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("NewApi") // stopServiceResolution is guarded by the same extension check.
    private suspend fun resolve(nsd: NsdManager, service: NsdServiceInfo): NsdServiceInfo? {
        val resolved = CompletableDeferred<NsdServiceInfo?>()
        val listener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                resolved.complete(null)
            }

            override fun onServiceResolved(info: NsdServiceInfo) {
                resolved.complete(info)
            }
        }
        nsd.resolveService(service, listener)
        return try {
            resolved.await()
        } finally {
            if (!resolved.isCompleted && supportsModernNsd()) {
                try {
                    nsd.stopServiceResolution(listener)
                } catch (_: IllegalArgumentException) {
                    // Resolution may have completed just before cancellation.
                }
            }
        }
    }

    private fun supportsModernNsd(): Boolean = Build.VERSION.SDK_INT >= 34 ||
        (Build.VERSION.SDK_INT == 33 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.TIRAMISU) >= 7)

    private fun isLocalAddress(address: InetAddress): Boolean {
        if (address.isLoopbackAddress) return true
        return try {
            NetworkInterface.getByInetAddress(address) != null
        } catch (_: SocketException) {
            false
        }
    }

    private class DiscoverySession(private val manager: NsdManager) : NsdManager.DiscoveryListener {
        val services = Channel<NsdServiceInfo>(capacity = 64)
        private val lock = Any()
        private var started = false
        private var stopRequested = false
        private var stopIssued = false

        override fun onDiscoveryStarted(serviceType: String) {
            synchronized(lock) {
                started = true
                // Cancellation can precede Android's async registration callback.
                if (stopRequested) stopIfStarted()
            }
        }

        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            services.close(IOException("ADB service discovery failed (NSD error $errorCode)"))
            synchronized(lock) {
                // Android asks callers to unregister a failed discovery listener as well.
                started = true
                stopIfStarted()
            }
        }

        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            services.trySend(serviceInfo)
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit

        override fun onDiscoveryStopped(serviceType: String) {
            services.close()
        }

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
            services.close()
        }

        fun stop() {
            services.close()
            synchronized(lock) {
                stopRequested = true
                stopIfStarted()
            }
        }

        private fun stopIfStarted() {
            if (!started || stopIssued) return
            stopIssued = true
            try {
                manager.stopServiceDiscovery(this)
            } catch (_: IllegalArgumentException) {
                // The platform may have already released the discovery registration.
            }
        }
    }

    private companion object {
        const val SERVICE_TYPE = "_adb-tls-connect._tcp"
    }
}
