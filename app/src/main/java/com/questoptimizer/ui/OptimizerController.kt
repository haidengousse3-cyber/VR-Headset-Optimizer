package com.questoptimizer.ui

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import com.questoptimizer.contract.GameProfile
import com.questoptimizer.contract.OptimizerEngine
import com.questoptimizer.contract.QuestModel
import com.questoptimizer.core.adb.WirelessAdbEngine
import com.questoptimizer.core.device.QuestModelDetector
import com.questoptimizer.core.mock.FakeOptimizerEngine
import com.questoptimizer.core.service.AutoOptimizerCoordinator
import com.questoptimizer.core.service.AutoOptimizerPhase
import com.questoptimizer.core.service.AutoOptimizerService
import com.questoptimizer.core.service.AutoOptimizerState
import com.questoptimizer.data.InstalledApp
import com.questoptimizer.data.InstalledAppScanner
import com.questoptimizer.data.ProfileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Survives Activity recreation; the background service owns real automatic optimization. */
class OptimizerController(application: Application) : AndroidViewModel(application), OptimizerActions {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val detectedModel = QuestModelDetector.detect()
    private val demoMode = detectedModel == QuestModel.UNKNOWN &&
        (application.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    private val wirelessEngine by lazy { WirelessAdbEngine.getInstance(application) }
    private val engine: OptimizerEngine = if (demoMode) {
        FakeOptimizerEngine(QuestModel.QUEST_3, initiallyConnected = true)
    } else {
        wirelessEngine
    }
    private val repository by lazy { ProfileRepository.getInstance(application) }
    private val scanner by lazy { InstalledAppScanner(application) }
    private val demoProfiles = MutableStateFlow(DEMO_PROFILES)
    private val demoForeground = MutableStateFlow<String?>(null)
    private val demoCoordinator by lazy {
        AutoOptimizerCoordinator(
            engine = engine,
            foregroundPackage = { Result.success(demoForeground.value) },
            profileLookup = { name -> demoProfiles.value.firstOrNull { it.packageName == name } },
        )
    }
    private val automationState: StateFlow<AutoOptimizerState> = if (demoMode) demoCoordinator.state else AutoOptimizerService.state(application)
    private val mutableState: MutableStateFlow<OptimizerUiState> = MutableStateFlow(
        OptimizerUiState(
            deviceModel = if (demoMode) QuestModel.QUEST_3 else detectedModel,
            connected = demoMode,
            connectionChecking = !demoMode,
            apps = if (demoMode) DEMO_APPS else emptyList(),
            profiles = if (demoMode) DEMO_PROFILES else emptyList(),
            appsLoading = !demoMode,
            automation = automationState.value,
            demoMode = demoMode,
        ),
    )
    val state: StateFlow<OptimizerUiState> = mutableState.asStateFlow()

    private var visible = false
    private var pollJob: Job? = null
    private var refreshJob: Job? = null
    private var demoJob: Job? = null
    private var loaded = demoMode

    internal var pendingPermissionAction: (() -> Unit)? = null

    init {
        scope.launch {
            automationState.collect { automation ->
                mutableState.update { it.copy(automation = automation) }
            }
        }
    }

    fun setVisible(value: Boolean) {
        visible = value
        if (!value) {
            pollJob?.cancel()
            pollJob = null
            return
        }
        if (!loaded) refresh()
        if (demoMode) return
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            while (true) {
                if (!mutableState.value.busy) {
                    try {
                        checkConnection()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        mutableState.update { it.copy(connected = false) }
                    }
                }
                delay(CONNECTION_INTERVAL_MILLIS)
            }
        }
    }

    override fun refresh() {
        if (refreshJob?.isActive == true) return
        mutableState.update { it.copy(appsLoading = true) }
        refreshJob = scope.launch {
            try {
                val apps = if (demoMode) DEMO_APPS else scanner.scan()
                val profiles = if (demoMode) demoProfiles.value else repository.loadAll()
                mutableState.update { it.copy(apps = apps, profiles = profiles) }
                loaded = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                showError(failure, "Could not refresh the library")
            } finally {
                mutableState.update { it.copy(appsLoading = false) }
            }
        }
    }

    override fun refreshConnection() = runAction {
        checkConnection()
        showMessage(if (state.value.connected) "Wireless ADB is connected." else "Wireless ADB is disconnected.")
    }

    override fun pair(port: Int, code: String) = runAction {
        requireSupportedDevice()
        engine.pairWirelessAdb(port, code).getOrThrow()
        checkConnection()
        check(mutableState.value.connected) { "Pairing completed. Enter the connection port to connect." }
        showMessage("Wireless ADB connected.")
    }

    override fun connect(port: Int) = runAction {
        requireSupportedDevice()
        require(port in 1..65535) { "Enter a valid connection port." }
        if (demoMode) engine.pairWirelessAdb(port, "000000").getOrThrow()
        else wirelessEngine.connectWirelessAdb(port).getOrThrow()
        checkConnection()
        check(mutableState.value.connected) { "ADB could not connect. Check wireless debugging." }
        showMessage("Wireless ADB connected.")
    }

    override fun openWirelessSettings() = runAction {
        if (demoMode) {
            showMessage("Demo mode is already connected. On a Quest, open Developer options and enable wireless debugging.")
        } else {
            val app = getApplication<Application>()
            try {
                app.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (failure: android.content.ActivityNotFoundException) {
                app.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (failure: SecurityException) {
                app.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    override fun saveProfile(profile: GameProfile) = runAction {
        save(profile)
        showMessage("Saved ${profile.appName}'s profile.")
    }

    override fun deleteProfile(packageName: String) = runAction {
        if (demoMode) demoProfiles.update { profiles -> profiles.filterNot { it.packageName == packageName } }
        else repository.delete(packageName)
        updateProfiles()
        showMessage("Profile deleted.")
    }

    override fun launchApp(packageName: String) = runAction {
        launch(packageName)
    }

    override fun launchOptimized(profile: GameProfile) = runAction {
        requireSupportedDevice()
        requireConnection()
        save(profile)
        val wasRunning = automationState.value.isRunning
        startMonitoring()
        try {
            launch(profile.packageName)
            if (!demoMode) showMessage("Profile saved. Automatic optimization will verify the game after launch.")
        } catch (failure: Exception) {
            if (!wasRunning) try {
                if (demoMode) demoJob?.cancelAndJoin()
                else AutoOptimizerService.requestStop(getApplication<Application>())
            } catch (stopFailure: Exception) {
                failure.addSuppressed(stopFailure)
            }
            throw failure
        }
    }

    override fun startAutomatic() = runAction {
        requireSupportedDevice()
        requireConnection()
        startMonitoring()
        showMessage("Automatic optimization started.")
    }

    override fun stopAutomatic() = runAction {
        stopMonitoring()
        showMessage("Automatic optimization stopped and settings restored.")
    }

    override fun reset() = runAction {
        if (automationState.value.isRunning || automationState.value.restorationPending) stopMonitoring()
        engine.resetToDefault().getOrThrow()
        showMessage("Default settings restored.")
    }

    override fun clearMessage() = mutableState.update { it.copy(error = null, message = null) }

    private suspend fun checkConnection() {
        mutableState.update { it.copy(connectionChecking = true) }
        try {
            val connected = if (!demoMode && detectedModel == QuestModel.UNKNOWN) false else engine.isAdbConnected()
            mutableState.update { it.copy(connected = connected) }
        } finally {
            mutableState.update { it.copy(connectionChecking = false) }
        }
    }

    private fun requireSupportedDevice() {
        check(demoMode || detectedModel != QuestModel.UNKNOWN) { "Optimization requires a supported Quest headset." }
    }

    private suspend fun requireConnection() {
        checkConnection()
        check(mutableState.value.connected) { "Connect wireless ADB before optimizing games." }
    }

    private suspend fun save(profile: GameProfile) {
        val maxDimension = if (state.value.deviceModel == QuestModel.QUEST_3 || state.value.deviceModel == QuestModel.QUEST_3S) 3072 else 2560
        require(profile.width in 1024..maxDimension && profile.height in 1024..maxDimension) { "Texture dimensions must be between 1024 and $maxDimension pixels." }
        require(profile.refreshRate in setOf(72, 90, 120) && profile.cpuLevel in 0..5 && profile.gpuLevel in 0..5 && profile.foveationLevel in 0..4) {
            "The profile contains unsupported performance settings."
        }
        if (demoMode) demoProfiles.update { profiles -> profiles.filterNot { it.packageName == profile.packageName } + profile }
        else repository.save(profile)
        updateProfiles()
    }

    private suspend fun updateProfiles() {
        val profiles = if (demoMode) demoProfiles.value else repository.loadAll()
        mutableState.update { it.copy(profiles = profiles) }
    }

    private fun launch(packageName: String) {
        if (demoMode) {
            val app = DEMO_APPS.firstOrNull { it.packageName == packageName }
                ?: error("The demo application is not available.")
            demoForeground.value = packageName
            showMessage("Demo: launched ${app.appName}.")
        } else {
            scanner.launch(packageName).getOrThrow()
        }
    }

    private suspend fun startMonitoring() {
        if (demoMode) {
            if (demoJob?.isActive != true) demoJob = scope.launch { demoCoordinator.run() }
        } else {
            check(visible) { "Open Quest Optimizer before starting automatic optimization." }
            val app = getApplication<Application>()
            val profiles = repository
            AutoOptimizerService.start(app, profiles::getProfile)
        }
        val started = withTimeoutOrNull(10_000) { automationState.first { it.isRunning } }
        check(started != null) { automationState.value.error ?: "Automatic optimization could not start. Try again." }
    }

    private suspend fun stopMonitoring() {
        if (demoMode) {
            demoJob?.cancelAndJoin()
            demoJob = null
            demoCoordinator.restorePending().getOrThrow()
            return
        }
        val current = automationState.value
        if (!current.isRunning && !current.restorationPending) return
        AutoOptimizerService.requestStop(getApplication<Application>())
        val completed = withTimeoutOrNull(60_000) {
            automationState.first { !it.isRunning && !it.restorationPending && it.phase != AutoOptimizerPhase.RESTORING }
        }
        check(completed != null) { automationState.value.error ?: "Restoration is still pending. Reconnect and retry." }
    }

    private fun runAction(operation: suspend () -> Unit) {
        if (state.value.busy) return
        mutableState.update { it.copy(busy = true, error = null, message = null) }
        scope.launch {
            try {
                operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                showError(failure)
            } finally {
                mutableState.update { it.copy(busy = false) }
            }
        }
    }

    private fun showMessage(message: String) = mutableState.update { it.copy(message = message, error = null) }

    private fun showError(failure: Exception, fallback: String = "Operation failed") =
        mutableState.update { it.copy(error = failure.message?.takeIf(String::isNotBlank) ?: fallback, message = null) }

    override fun onCleared() {
        pendingPermissionAction = null
        scope.cancel()
        super.onCleared()
    }

    private companion object {
        const val CONNECTION_INTERVAL_MILLIS = 8_000L
        val DEMO_APPS = listOf(
            InstalledApp("demo.neon.arena", "Neon Arena", isVrApp = true),
            InstalledApp("demo.orbit.racer", "Orbit Racer", isVrApp = true),
            InstalledApp("demo.ridge.explorer", "Ridge Explorer", isVrApp = true),
            InstalledApp("demo.zen.garden", "Zen Garden", isVrApp = true),
        )
        val DEMO_PROFILES = listOf(
            GameProfile("demo.neon.arena", "Neon Arena", 2048, 2048, 90, 3, 3, 2),
            GameProfile("demo.ridge.explorer", "Ridge Explorer", 1856, 2048, 72, 2, 3, 1),
        )
    }
}
