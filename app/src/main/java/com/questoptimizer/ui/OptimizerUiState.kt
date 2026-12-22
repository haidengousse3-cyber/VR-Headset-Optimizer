package com.questoptimizer.ui

import com.questoptimizer.contract.GameProfile
import com.questoptimizer.contract.QuestModel
import com.questoptimizer.core.service.AutoOptimizerState
import com.questoptimizer.data.InstalledApp

data class OptimizerUiState(
    val deviceModel: QuestModel = QuestModel.UNKNOWN,
    val connected: Boolean = false,
    val connectionChecking: Boolean = true,
    val apps: List<InstalledApp> = emptyList(),
    val profiles: List<GameProfile> = emptyList(),
    val appsLoading: Boolean = true,
    val busy: Boolean = false,
    val automation: AutoOptimizerState = AutoOptimizerState(),
    val demoMode: Boolean = false,
    val error: String? = null,
    val message: String? = null,
)

interface OptimizerActions {
    fun refresh()
    fun refreshConnection()
    fun pair(port: Int, code: String)
    fun connect(port: Int)
    fun openWirelessSettings()
    fun saveProfile(profile: GameProfile)
    fun deleteProfile(packageName: String)
    fun launchApp(packageName: String)
    fun launchOptimized(profile: GameProfile)
    fun startAutomatic()
    fun stopAutomatic()
    fun reset()
    fun clearMessage()
}
