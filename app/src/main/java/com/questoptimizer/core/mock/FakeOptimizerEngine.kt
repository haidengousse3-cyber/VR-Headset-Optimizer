package com.questoptimizer.core.mock

import android.util.Log
import com.questoptimizer.contract.GameProfile
import com.questoptimizer.contract.OptimizerEngine
import com.questoptimizer.contract.QuestModel
import com.questoptimizer.core.device.QuestModelDetector
import kotlinx.coroutines.delay

class FakeOptimizerEngine(
    private val model: QuestModel = QuestModelDetector.detect(),
    initiallyConnected: Boolean = false,
) : OptimizerEngine {
    @Volatile
    private var connected = initiallyConnected

    override suspend fun getDeviceModel(): QuestModel {
        delay(150)
        Log.d(TAG, "Detected mock device model: $model")
        return model
    }

    override suspend fun pairWirelessAdb(port: Int, pairingCode: String): Result<Unit> {
        delay(900)
        if (port !in 1..65535 || !pairingCode.matches(Regex("[0-9]{6}"))) {
            Log.w(TAG, "Mock pairing failed: invalid pairing parameters")
            return Result.failure(IllegalArgumentException("Enter a valid port and six-digit pairing code"))
        }
        connected = true
        Log.i(TAG, "Mock pairing succeeded on port $port")
        return Result.success(Unit)
    }

    override suspend fun isAdbConnected(): Boolean {
        delay(100)
        Log.d(TAG, "Mock ADB connection: $connected")
        return connected
    }

    override suspend fun applyProfile(profile: GameProfile): Result<Unit> {
        delay(450)
        if (!connected) {
            Log.w(TAG, "Mock profile application failed: ADB disconnected")
            return Result.failure(IllegalStateException("ADB is disconnected"))
        }
        Log.i(TAG, "Mock profile applied: ${profile.packageName}, ${profile.width}x${profile.height}, ${profile.refreshRate} Hz, CPU ${profile.cpuLevel}, GPU ${profile.gpuLevel}, foveation ${profile.foveationLevel}")
        return Result.success(Unit)
    }

    override suspend fun resetToDefault(): Result<Unit> {
        delay(300)
        if (!connected) {
            Log.w(TAG, "Mock reset failed: ADB disconnected")
            return Result.failure(IllegalStateException("ADB is disconnected"))
        }
        Log.i(TAG, "Mock settings restored to defaults")
        return Result.success(Unit)
    }

    private companion object {
        const val TAG = "FakeOptimizerEngine"
    }
}
