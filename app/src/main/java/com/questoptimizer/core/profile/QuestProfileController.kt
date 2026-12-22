package com.questoptimizer.core.profile

import android.content.Context
import android.os.PowerManager
import android.util.AtomicFile
import com.questoptimizer.contract.GameProfile
import com.questoptimizer.contract.QuestModel
import com.questoptimizer.core.adb.AdbShellResult
import com.questoptimizer.core.foreground.ForegroundAppWatcher
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Configures documented Horizon OS graphics overrides. Calls must be serialized by the engine.
 * These properties are system-wide, so only a verified foreground game may receive a profile.
 *
 * CPU/GPU debug pins bypass thermal clock restrictions and are development-only; this controller
 * checks the game's observed levels and leaves them under OS management. Resolution overrides
 * may require the game to restart before its eye buffers use the configured dimensions.
 */
internal class QuestProfileController(
    context: Context,
    private val shell: suspend (String) -> AdbShellResult,
) {
    private val powerManager = context.getSystemService(PowerManager::class.java)
    private val watcher = ForegroundAppWatcher { command -> Result.success(shell(command)) }
    private val snapshotFile = AtomicFile(File(context.noBackupFilesDir, "quest-profile-baseline.json"))

    suspend fun applyProfile(model: QuestModel, profile: GameProfile) {
        validateProfile(model, profile)
        checkThermalStatus()
        requireForeground(profile.packageName)
        val pid = gamePid(profile.packageName)
        val samples = runtimeSamples(pid)
        validateRuntime(samples, profile)

        val boot = currentBootCount()
        val previous = readOverrides()
        val desired = linkedMapOf(
            WIDTH to profile.width.toString(),
            HEIGHT to profile.height.toString(),
            REFRESH_RATE to profile.refreshRate.toString(),
            FOVEATION_LEVEL to profile.foveationLevel.toString(),
        )
        val existingSnapshot = loadSnapshot(boot)
        val changes = desired.filter { (property, value) -> previous.getValue(property) != value }
        if (changes.isEmpty()) {
            check(samples.last().matches(profile)) { "The existing overrides do not match the game's current runtime settings." }
            return
        }

        // Persist the first pre-change state before any writes; retain it across profile changes.
        val createdSnapshot = existingSnapshot == null
        if (createdSnapshot) saveSnapshot(Baseline(boot, previous))

        val attempted = mutableListOf<String>()
        try {
            checkThermalStatus()
            requireForeground(profile.packageName)
            check(gamePid(profile.packageName) == pid) { "The game restarted during profile validation." }
            for ((property, value) in changes) {
                attempted.add(property)
                writeOverride(property, value)
            }
            // Confirm live refresh and foveation independently of system-property readback.
            verifyRuntimeAfterChange(profile, pid)
            requireForeground(profile.packageName)
            checkThermalStatus()
        } catch (failure: Exception) {
            val rollbackFailure = withContext(NonCancellable) {
                try {
                    if (currentBootCount() == boot) {
                        restoreOverrides(previous, attempted.asReversed())
                        if (createdSnapshot) deleteSnapshot()
                    } else {
                        deleteSnapshot()
                    }
                    null
                } catch (rollbackFailure: Exception) {
                    // The original snapshot remains available for reset after a transport failure.
                    rollbackFailure
                }
            }
            if (rollbackFailure != null) {
                failure.addSuppressed(rollbackFailure)
                if (failure !is CancellationException) {
                    throw IOException("Profile application failed and restoration is incomplete. Reconnect and reset the overrides.", failure)
                }
            }
            throw failure
        }
    }

    suspend fun resetToDefault() {
        // No snapshot means this controller has no recorded overrides to restore.
        val stored = readSnapshot() ?: return
        if (stored.bootCount != currentBootCount()) {
            // Meta debug overrides do not persist over restarts. Never replay a prior boot.
            deleteSnapshot()
            return
        }
        // If a restore is interrupted, leave the journal and retry the remaining work later.
        withContext(NonCancellable) {
            restoreOverrides(stored.values, PROPERTIES.asReversed())
            deleteSnapshot()
        }
    }

    private fun validateProfile(model: QuestModel, profile: GameProfile) {
        val maxDimension = when (model) {
            QuestModel.QUEST_2 -> 2560
            QuestModel.QUEST_3, QuestModel.QUEST_3S -> 3072
            QuestModel.UNKNOWN -> throw IllegalArgumentException("This headset model is not supported.")
        }
        require(PACKAGE_NAME.matches(profile.packageName)) { "Invalid game package name." }
        require(profile.width in 1024..maxDimension && profile.height in 1024..maxDimension) {
            "Texture width and height must each be between 1024 and $maxDimension pixels."
        }
        require(profile.refreshRate in setOf(72, 90, 120)) { "Refresh rate must be 72, 90, or 120 Hz." }
        require(profile.cpuLevel in 0..5 && profile.gpuLevel in 0..5) {
            "CPU and GPU levels must be between 0 and 5."
        }
        require(profile.foveationLevel in 0..4) { "Foveation level must be between 0 and 4." }
    }

    private fun checkThermalStatus() {
        check(powerManager != null && powerManager.currentThermalStatus < PowerManager.THERMAL_STATUS_MODERATE) {
            "The headset is too warm or thermal status is unavailable; wait for it to cool."
        }
    }

    private suspend fun requireForeground(packageName: String) {
        check(watcher.currentForegroundPackage().getOrThrow() == packageName) {
            "Open the selected VR game before applying its profile."
        }
    }

    private suspend fun gamePid(packageName: String): Int {
        return checked("pidof $packageName").trim().toIntOrNull()?.takeIf { it > 0 }
            ?: throw IOException("Could not identify a single running game process.")
    }

    private suspend fun runtimeSamples(pid: Int): List<RuntimeSample> {
        val output = checked("logcat -d -t 400 -v epoch --pid=$pid -s VrApi:I")
        return parseVrRuntimeSamples(output, pid, System.currentTimeMillis())
    }

    private fun validateRuntime(samples: List<RuntimeSample>, profile: GameProfile) {
        val latest = samples.lastOrNull()
        check(latest != null && System.currentTimeMillis() - latest.timestamp <= 5000L) {
            "Current VR runtime diagnostics are unavailable for this game."
        }
        check(samples.any { it.refreshRate == profile.refreshRate }) {
            "The requested refresh rate has not been observed for this game on the current firmware."
        }
        check(latest.cpuLevel == profile.cpuLevel && latest.gpuLevel == profile.gpuLevel) {
            "The game is currently using CPU level ${latest.cpuLevel} and GPU level ${latest.gpuLevel}. " +
                "Fixed clock overrides are intended for developer profiling and bypass thermal limits."
        }
        check(!latest.dynamicFoveation) {
            "This game uses dynamic foveation; a fixed foveation override cannot be verified safely."
        }
    }

    private suspend fun verifyRuntimeAfterChange(profile: GameProfile, pid: Int) {
        val changedAt = System.currentTimeMillis()
        repeat(4) {
            delay(1000)
            checkThermalStatus()
            val latest = runtimeSamples(pid).lastOrNull()
            if (latest != null && latest.timestamp >= changedAt && latest.matches(profile)) return
        }
        throw IOException("The game did not report the requested refresh rate, clock levels and fixed foveation.")
    }

    private suspend fun currentBootCount(): Int =
        checked("settings get global boot_count").trim().toIntOrNull()?.takeIf { it >= 0 }
            ?: throw IOException("Cannot verify the current headset boot for safe profile restoration.")

    private suspend fun readOverrides(): Map<String, String> =
        PROPERTIES.associateWith { property -> readOverride(property) }

    private suspend fun readOverride(property: String): String =
        checked("getprop $property").removeSuffix("\n").removeSuffix("\r").also(::validateSavedValue)

    private suspend fun writeOverride(property: String, value: String) {
        validateSavedValue(value)
        checked("setprop $property '${value.replace("'", "'\"'\"'")}'")
        check(readOverride(property) == value) { "The headset rejected the $property override." }
    }

    private suspend fun restoreOverrides(values: Map<String, String>, properties: List<String>) {
        var firstFailure: Exception? = null
        for (property in properties) {
            try {
                val original = values.getValue(property)
                if (readOverride(property) != original) writeOverride(property, original)
            } catch (failure: Exception) {
                if (firstFailure == null) firstFailure = failure
                else firstFailure.addSuppressed(failure)
            }
        }
        firstFailure?.let { throw it }
    }

    private suspend fun checked(command: String): String {
        val result = shell(command)
        if (!result.isSuccessful) {
            throw IOException("Headset rejected ${command.substringBefore(' ')} (exit ${result.exitCode}).")
        }
        return result.stdout
    }

    private fun loadSnapshot(boot: Int): Baseline? {
        val stored = readSnapshot() ?: return null
        if (stored.bootCount == boot) return stored
        deleteSnapshot()
        return null
    }

    private fun readSnapshot(): Baseline? {
        val document = try {
            JSONObject(snapshotFile.readFully().toString(Charsets.UTF_8))
        } catch (missing: FileNotFoundException) {
            if (snapshotFile.baseFile.exists()) throw missing
            return null
        }
        val values = document.getJSONObject("values")
        return Baseline(
            document.getInt("bootCount"),
            PROPERTIES.associateWith { property -> values.getString(property).also(::validateSavedValue) },
        )
    }

    private fun saveSnapshot(snapshot: Baseline) {
        val document = JSONObject().put("bootCount", snapshot.bootCount).put("values", JSONObject(snapshot.values))
        val output = snapshotFile.startWrite()
        try {
            output.write(document.toString().toByteArray(Charsets.UTF_8))
            snapshotFile.finishWrite(output)
        } catch (failure: Exception) {
            snapshotFile.failWrite(output)
            throw failure
        }
        check(readSnapshot() == snapshot) { "The pre-change profile baseline could not be saved durably." }
    }

    private fun deleteSnapshot() {
        snapshotFile.delete()
        check(!snapshotFile.baseFile.exists()) { "Unable to remove the saved profile baseline." }
    }

    private fun validateSavedValue(value: String) {
        require(value.length <= 128 && value.none { it.isISOControl() }) { "Invalid system-property value." }
    }

    private data class Baseline(val bootCount: Int, val values: Map<String, String>)
    private companion object {
        const val WIDTH = "debug.oculus.textureWidth"
        const val HEIGHT = "debug.oculus.textureHeight"
        const val REFRESH_RATE = "debug.oculus.refreshRate"
        const val FOVEATION_LEVEL = "debug.oculus.foveation.level"
        val PROPERTIES = listOf(WIDTH, HEIGHT, REFRESH_RATE, FOVEATION_LEVEL)
        val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+")
    }
}
