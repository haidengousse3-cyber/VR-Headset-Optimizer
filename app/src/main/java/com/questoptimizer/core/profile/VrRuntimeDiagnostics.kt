package com.questoptimizer.core.profile

import com.questoptimizer.contract.GameProfile

internal data class RuntimeSample(
    val timestamp: Long,
    val refreshRate: Int,
    val cpuLevel: Int,
    val gpuLevel: Int,
    val foveationLevel: Int,
    val dynamicFoveation: Boolean,
) {
    fun matches(profile: GameProfile): Boolean =
        refreshRate == profile.refreshRate && cpuLevel == profile.cpuLevel &&
            gpuLevel == profile.gpuLevel && foveationLevel == profile.foveationLevel && !dynamicFoveation
}

/** Accepts only recent epoch-format VrApi statistics emitted by the identified game's PID. */
internal fun parseVrRuntimeSamples(output: String, pid: Int, now: Long): List<RuntimeSample> =
    output.lineSequence().mapNotNull { line ->
        val match = LOG_LINE.matchEntire(line) ?: return@mapNotNull null
        if (match.groupValues[2].toIntOrNull() != pid) return@mapNotNull null
        val timestamp = match.groupValues[1].toDoubleOrNull()?.times(1000)?.toLong()
            ?: return@mapNotNull null
        if (now - timestamp !in -2000L..30_000L) return@mapNotNull null
        val message = match.groupValues[3]
        val refresh = REFRESH_SAMPLE.find(message)?.groupValues?.get(1)?.toIntOrNull()
            ?: return@mapNotNull null
        val clocks = CLOCK_SAMPLE.find(message) ?: return@mapNotNull null
        val foveation = FOVEATION_SAMPLE.find(message) ?: return@mapNotNull null
        RuntimeSample(
            timestamp = timestamp,
            refreshRate = refresh,
            cpuLevel = clocks.groupValues[1].toIntOrNull() ?: return@mapNotNull null,
            gpuLevel = clocks.groupValues[2].toIntOrNull() ?: return@mapNotNull null,
            foveationLevel = foveation.groupValues[1].toIntOrNull() ?: return@mapNotNull null,
            dynamicFoveation = foveation.groupValues[2] == "D",
        )
    }.sortedBy { it.timestamp }.toList()

private val LOG_LINE = Regex("^\\s*(\\d+(?:\\.\\d+)?)\\s+(\\d+)\\s+\\d+\\s+[A-Z]\\s+VrApi\\s*:\\s*(.*)$")
private val REFRESH_SAMPLE = Regex("(?:^|,)\\s*FPS=\\d+/(\\d+)(?=,|$)")
private val CLOCK_SAMPLE = Regex("(?:^|,)\\s*CPU\\d*/GPU=(\\d+)/(\\d+)(?=,|$)")
private val FOVEATION_SAMPLE = Regex("(?:^|,)\\s*Fov=(\\d+)(D?)(?=,|$)")
