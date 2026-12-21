package com.questoptimizer.contract

enum class QuestModel { QUEST_2, QUEST_3, QUEST_3S, UNKNOWN }

data class GameProfile(
    val packageName: String,
    val appName: String,
    val width: Int,
    val height: Int,
    val refreshRate: Int,
    val cpuLevel: Int,
    val gpuLevel: Int,
    val foveationLevel: Int,
)

interface OptimizerEngine {
    suspend fun getDeviceModel(): QuestModel
    suspend fun pairWirelessAdb(port: Int, pairingCode: String): Result<Unit>
    suspend fun isAdbConnected(): Boolean
    suspend fun applyProfile(profile: GameProfile): Result<Unit>
    suspend fun resetToDefault(): Result<Unit>
}
