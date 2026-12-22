package com.questoptimizer.core.adb

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.questoptimizer.contract.GameProfile
import com.questoptimizer.contract.OptimizerEngine
import com.questoptimizer.contract.QuestModel
import com.questoptimizer.core.device.QuestModelDetector
import com.questoptimizer.core.profile.QuestProfileController
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import java.io.IOException
import java.io.InputStream
import java.security.PrivateKey
import java.security.cert.Certificate
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Application-scoped implementation of the local ADB transport. */
class WirelessAdbEngine private constructor(context: Context) : OptimizerEngine {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences("local_wireless_adb", Context.MODE_PRIVATE)
    private val operationLock = Mutex()
    private val managerDelegate = lazy { LocalAdbConnectionManager(AdbIdentityStore(appContext).loadOrCreate()) }
    private val manager by managerDelegate
    private val portDiscovery = LocalAdbPortDiscovery(appContext)
    private val profileController = QuestProfileController(appContext) { command ->
        executeConnectedShell(command)
    }
    private var nextReconnectAt = 0L
    private var lastVerifiedAt = -1L

    override suspend fun getDeviceModel(): QuestModel = QuestModelDetector.detect()

    override suspend fun pairWirelessAdb(port: Int, pairingCode: String): Result<Unit> = serialized {
        requireValidPort(port)
        require(pairingCode.length == 6 && pairingCode.all { it in '0'..'9' }) {
            "Enter the six-digit wireless debugging pairing code."
        }
        try {
            pairWithDeadline(port, pairingCode)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw IOException("Wireless ADB pairing failed. Check the pairing port and code and try again.", failure)
        }
        check(preferences.edit().putBoolean(KEY_PAIRED, true).commit()) { "Could not save ADB pairing state" }
        nextReconnectAt = 0L
        Log.i(TAG, "Wireless ADB pairing completed")

        try {
            ensureConnected()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw IOException(
                "Pairing succeeded, but the connection port could not be reached. Check wireless debugging and retry the connection.",
                failure,
            )
        }
    }

    override suspend fun isAdbConnected(): Boolean = serialized {
        if (!preferences.getBoolean(KEY_PAIRED, false)) return@serialized false
        if (managerDelegate.isInitialized() && manager.isConnected) {
            if (lastVerifiedAt >= 0L && SystemClock.elapsedRealtime() - lastVerifiedAt < CONNECTION_HEARTBEAT_MILLIS) {
                return@serialized true
            }
            try {
                verifyConnection()
                return@serialized true
            } catch (cancelled: CancellationException) {
                disconnectAfterFailure()
                throw cancelled
            } catch (_: Exception) {
                disconnectAfterFailure()
            }
        }
        val now = SystemClock.elapsedRealtime()
        if (now < nextReconnectAt) return@serialized false
        try {
            ensureConnected()
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            nextReconnectAt = SystemClock.elapsedRealtime() + RECONNECT_INTERVAL_MILLIS
            Log.d(TAG, "ADB reconnect unavailable (${failure.javaClass.simpleName})")
            false
        }
    }.getOrDefault(false)

    /** Connect using the port on the main Wireless debugging screen, distinct from the pairing port. */
    suspend fun connectWirelessAdb(port: Int): Result<Unit> = serialized {
        requireValidPort(port)
        requirePaired()
        disconnectAfterFailure()
        connectToPort(port)
    }

    /** Release the active socket while retaining the saved pairing identity. */
    suspend fun disconnect(): Result<Unit> = serialized {
        if (managerDelegate.isInitialized()) runInterruptible { manager.disconnect() }
        lastVerifiedAt = -1L
        nextReconnectAt = SystemClock.elapsedRealtime() + RECONNECT_INTERVAL_MILLIS
    }

    /** Executes a trusted, non-interactive core command and reports its actual remote exit status. */
    suspend fun executeShell(command: String, timeoutMillis: Long = 10_000): Result<AdbShellResult> = serialized {
        executeConnectedShell(command, timeoutMillis)
    }

    private suspend fun executeConnectedShell(command: String, timeoutMillis: Long = 10_000): AdbShellResult {
        require(command.isNotBlank() && command.length <= 8192 && '\u0000' !in command) { "Invalid ADB shell command" }
        require(timeoutMillis in 1..120_000) { "Invalid ADB shell timeout" }
        ensureConnected()
        return try {
            runShell(command, timeoutMillis).also { lastVerifiedAt = SystemClock.elapsedRealtime() }
        } catch (failure: Exception) {
            // A command may already have run. Drop the broken transport and leave retries to the caller.
            disconnectAfterFailure()
            throw failure
        }
    }

    override suspend fun applyProfile(profile: GameProfile): Result<Unit> = serialized {
        profileController.applyProfile(QuestModelDetector.detect(), profile)
    }

    override suspend fun resetToDefault(): Result<Unit> = serialized {
        profileController.resetToDefault()
    }

    private suspend fun pairWithDeadline(port: Int, pairingCode: String) = supervisorScope {
        PairingSocketRelay(port).use { relay ->
            val pairing = async(Dispatchers.IO) { manager.pair(LOOPBACK, relay.port, pairingCode) }
            val paired = withTimeoutOrNull(PAIR_TIMEOUT_MILLIS) { pairing.await() }
                ?: throw IOException("Wireless ADB pairing timed out")
            if (!paired) throw IOException("The ADB daemon rejected pairing")
        }
    }

    private suspend fun ensureConnected() {
        requirePaired()
        if (manager.isConnected) return
        disconnectAfterFailure()

        val cachedPort = preferences.getInt(KEY_CONNECTION_PORT, 0)
        val propertyPort = readTlsPort()
        // The daemon can choose a new port whenever wireless debugging is toggled.
        val candidates = listOfNotNull(propertyPort, cachedPort.takeIf { it in 1..65535 }).distinct()
        for (port in candidates) {
            try {
                connectToPort(port)
                return
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Try the currently advertised local service if a saved port is stale.
            }
        }
        val discoveredPort = portDiscovery.discover(DISCOVERY_TIMEOUT_MILLIS)
        connectToPort(discoveredPort)
    }

    private suspend fun connectToPort(port: Int) {
        requireValidPort(port)
        try {
            // Never delegate connection-host selection to mDNS. Even a discovered port uses loopback.
            val connected = runInterruptible { manager.connect(LOOPBACK, port) }
            if (!connected && !manager.isConnected) throw IOException("ADB connection timed out")
            verifyConnection()
            preferences.edit().putInt(KEY_CONNECTION_PORT, port).apply()
            nextReconnectAt = 0L
            Log.i(TAG, "Connected to local ADB daemon")
        } catch (failure: Exception) {
            disconnectAfterFailure()
            throw failure
        }
    }

    private suspend fun verifyConnection() {
        val result = runShell("id -u", 3000)
        if (!result.isSuccessful || result.stdout.trim() != "2000") {
            throw IOException("The local ADB daemon did not provide the Android shell identity")
        }
        lastVerifiedAt = SystemClock.elapsedRealtime()
    }

    private suspend fun runShell(command: String, timeoutMillis: Long): AdbShellResult =
        withTimeoutOrNull(timeoutMillis) {
            runInterruptible {
                manager.openStream("shell,v2,raw:exec </dev/null; $command").use { stream ->
                    // Read directly from AdbStream. Its InputStream adapter reports EOF as soon
                    // as the peer closes, even if the final ADB packet still contains unread bytes.
                    val input = object : InputStream() {
                        override fun read(): Int {
                            val buffer = ByteArray(1)
                            val count = read(buffer, 0, 1)
                            return if (count == -1) -1 else buffer[0].toInt() and 0xff
                        }

                        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                            if (length == 0) 0 else stream.read(buffer, offset, length)
                    }
                    readShellResult(input)
                }
            }
        } ?: throw IOException("ADB shell command timed out")

    private suspend fun readTlsPort(): Int? = runInterruptible {
        // Some Horizon OS builds expose this property to apps; others require mDNS or manual entry.
        val process = try {
            ProcessBuilder("/system/bin/getprop", "service.adb.tls.port").redirectErrorStream(true).start()
        } catch (_: IOException) {
            return@runInterruptible null
        } catch (_: SecurityException) {
            return@runInterruptible null
        }
        try {
            if (!process.waitFor(1, TimeUnit.SECONDS) || process.exitValue() != 0) return@runInterruptible null
            process.inputStream.bufferedReader().use { it.readText().trim().toIntOrNull() }
                ?.takeIf { it in 1..65535 }
        } finally {
            process.destroyForcibly()
        }
    }

    private fun requirePaired() {
        check(preferences.getBoolean(KEY_PAIRED, false)) { "Pair the headset with wireless debugging first." }
    }

    private suspend fun disconnectAfterFailure() = withContext(NonCancellable + Dispatchers.IO) {
        lastVerifiedAt = -1L
        if (managerDelegate.isInitialized()) {
            try {
                manager.disconnect()
            } catch (failure: IOException) {
                Log.w(TAG, "Unable to close ADB transport (${failure.javaClass.simpleName})")
            }
        }
    }

    private fun requireValidPort(port: Int) {
        require(port in 1..65535) { "Enter a valid wireless debugging port." }
    }

    private suspend fun <T> serialized(operation: suspend () -> T): Result<T> =
        withContext(Dispatchers.IO) {
            operationLock.withLock {
                try {
                    Result.success(operation())
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Result.failure(failure)
                }
            }
        }

    companion object {
        private const val TAG = "WirelessAdbEngine"
        private const val LOOPBACK = "127.0.0.1"
        private const val KEY_PAIRED = "paired"
        private const val KEY_CONNECTION_PORT = "connection_port"
        private const val PAIR_TIMEOUT_MILLIS = 20_000L
        private const val DISCOVERY_TIMEOUT_MILLIS = 5_000L
        private const val RECONNECT_INTERVAL_MILLIS = 5000L
        private const val CONNECTION_HEARTBEAT_MILLIS = 3000L

        @Volatile
        private var instance: WirelessAdbEngine? = null

        fun getInstance(context: Context): WirelessAdbEngine = instance ?: synchronized(this) {
            instance ?: WirelessAdbEngine(context).also { instance = it }
        }
    }
}

private class LocalAdbConnectionManager(private val identity: AdbIdentity) : AbsAdbConnectionManager() {
    init {
        setHostAddress("127.0.0.1")
        setApi(Build.VERSION.SDK_INT)
        setTimeout(5, TimeUnit.SECONDS)
        setThrowOnUnauthorised(true)
    }

    override fun getPrivateKey(): PrivateKey = identity.privateKey
    override fun getCertificate(): Certificate = identity.certificate
    override fun getDeviceName(): String = "QuestOptimizer"
}
