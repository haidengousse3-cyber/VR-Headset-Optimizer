package com.questoptimizer.core.foreground

import com.questoptimizer.core.adb.AdbShellResult
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull

/** Identifies the focused Android activity; compositor-only VR surfaces require on-device validation. */
class ForegroundAppWatcher(private val shell: suspend (String) -> Result<AdbShellResult>) {
    /** Returns a package, null for a known non-game foreground, or failure if it cannot be verified. */
    suspend fun currentForegroundPackage(): Result<String?> = try {
        withTimeoutOrNull(20_000) { Result.success(detectForegroundPackage()) }
            ?: Result.failure(IOException("Foreground activity query timed out"))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Result.failure(failure)
    }

    /** Cold, sequential polling. Every reading includes its own success or failure status. */
    fun observe(pollIntervalMillis: Long = 2_000): Flow<Result<String?>> {
        require(pollIntervalMillis in 500..60_000) { "Foreground polling interval must be 500–60000 ms" }
        return flow {
            while (true) {
                emit(currentForegroundPackage())
                delay(pollIntervalMillis)
            }
        }
    }

    private suspend fun detectForegroundPackage(): String? {
        val top = shell("dumpsys activity top-resumed").getOrThrow()
        val activity = if (top.isSuccessful && !isDumpError(top.stdout) && !isDumpError(top.stderr)) {
            parseTopResumedActivity(top.stdout)
        } else {
            ForegroundRecord.Unknown
        }
        val resolvedActivity = if (activity == ForegroundRecord.Unknown) {
            // Older or OEM-specific activity dumps may expose only the aggregate top-resumed record.
            parseActivitySummary(query("dumpsys activity activities"))
        } else {
            activity
        }
        val candidate = when (resolvedActivity) {
            ForegroundRecord.None -> return null
            ForegroundRecord.Unknown -> throw IOException("Could not identify the top resumed activity")
            is ForegroundRecord.Package -> resolvedActivity.name
        }
        if (isExcludedPackage(candidate)) return null

        val focused = parseDefaultDisplayFocus(query("dumpsys window displays"))
        return when (focused) {
            ForegroundRecord.None -> null
            ForegroundRecord.Unknown -> throw IOException("Could not identify the focused window")
            is ForegroundRecord.Package -> when {
                isExcludedPackage(focused.name) -> null
                focused.name == candidate -> candidate
                else -> throw IOException("Foreground activity and window focus disagree")
            }
        }
    }

    private suspend fun query(command: String): String {
        val result = shell(command).getOrThrow()
        if (!result.isSuccessful || isDumpError(result.stdout) || isDumpError(result.stderr)) {
            throw IOException("Android foreground information is unavailable for $command")
        }
        return result.stdout
    }
}

internal sealed interface ForegroundRecord {
    data class Package(val name: String) : ForegroundRecord
    data object None : ForegroundRecord
    data object Unknown : ForegroundRecord
}

// AOSP ActivityTaskManager dumps only getTopResumedActivity() for this command; when that
// record is null the output consists solely of the section header. ActivityRecord.dump()
// exposes the package independently of process name, intent, or previous activity.
internal fun parseTopResumedActivity(output: String): ForegroundRecord {
    if (isDumpError(output)) return ForegroundRecord.Unknown
    val lines = output.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
    if (lines.firstOrNull() != "ACTIVITY MANAGER TOP-RESUMED (dumpsys activity top-resumed)") {
        return ForegroundRecord.Unknown
    }
    if (lines.size == 1) return ForegroundRecord.None
    if (lines.any { HOME_ACTIVITY_TYPE.containsMatchIn(it) }) return ForegroundRecord.None
    val packages = lines.mapNotNull { PACKAGE_FIELD.find(it)?.groupValues?.get(1) }.distinct()
    if (packages.size != 1) return ForegroundRecord.Unknown
    return recordForPackage(packages.single())
}

// Use the explicit aggregate ResumedActivity printed by ActivityTaskManager rather than a
// task's mResumedActivity, history, last paused activity, or arbitrary component in a dump.
internal fun parseActivitySummary(output: String): ForegroundRecord {
    if (isDumpError(output)) return ForegroundRecord.Unknown
    val lines = output.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
    if (lines.firstOrNull() != "ACTIVITY MANAGER ACTIVITIES (dumpsys activity activities)") {
        return ForegroundRecord.Unknown
    }
    if (lines.size == 2 && lines[1] == "(nothing)") return ForegroundRecord.None
    val records = lines.mapNotNull { AGGREGATE_RESUMED.matchEntire(it)?.groupValues?.get(1) }
    return if (records.size == 1) parseActivityRecord(records.single()) else ForegroundRecord.Unknown
}

// WindowManager's DisplayContent dump identifies the focused window and app separately.
// Only the primary display is used, and a component shown on another display cannot be
// accidentally matched with the primary display's current focus.
internal fun parseDefaultDisplayFocus(output: String): ForegroundRecord {
    if (isDumpError(output)) return ForegroundRecord.Unknown
    val lines = output.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
    if (lines.firstOrNull() != "WINDOW MANAGER DISPLAY CONTENTS (dumpsys window displays)") {
        return ForegroundRecord.Unknown
    }
    if (lines.any { TOP_FOCUSED_DISPLAY.find(it)?.groupValues?.get(1)?.let { id -> id != "0" } == true }) {
        return ForegroundRecord.Unknown
    }

    val primary = lines.indexOfFirst { DISPLAY_ID.find(it)?.groupValues?.get(1) == "0" }
    if (primary < 0) return ForegroundRecord.Unknown
    val primaryLines = lines.drop(primary + 1).takeWhile { DISPLAY_ID.find(it) == null }
    val windows = primaryLines.mapNotNull { CURRENT_FOCUS.matchEntire(it)?.groupValues?.get(1) }
    val apps = primaryLines.mapNotNull { FOCUSED_APP.matchEntire(it)?.groupValues?.get(1) }
    if (windows.size != 1 || apps.size != 1) return ForegroundRecord.Unknown

    val window = parseFocusedWindow(windows.single())
    if (window == ForegroundRecord.None) return ForegroundRecord.None
    val app = parseActivityRecord(apps.single())
    return if (window is ForegroundRecord.Package && window == app) window else ForegroundRecord.Unknown
}

private fun parseActivityRecord(record: String): ForegroundRecord {
    if (record == "null") return ForegroundRecord.None
    val component = ACTIVITY_COMPONENT.matchEntire(record)?.groupValues?.get(1)
        ?: return ForegroundRecord.Unknown
    return recordForPackage(component)
}

private fun parseFocusedWindow(record: String): ForegroundRecord {
    if (record == "null") return ForegroundRecord.None
    val title = WINDOW_TITLE.matchEntire(record)?.groupValues?.get(1)
        ?: return ForegroundRecord.Unknown
    if (title in SYSTEM_OVERLAY_TITLES || isExcludedPackage(title)) return ForegroundRecord.None
    val component = WINDOW_COMPONENT.matchEntire(title)?.groupValues?.get(1)
        ?: return ForegroundRecord.Unknown
    return recordForPackage(component)
}

private fun recordForPackage(name: String): ForegroundRecord = when {
    !PACKAGE_NAME.matches(name) -> ForegroundRecord.Unknown
    isExcludedPackage(name) -> ForegroundRecord.None
    else -> ForegroundRecord.Package(name)
}

private fun isExcludedPackage(name: String): Boolean = name in SYSTEM_PACKAGES

private fun isDumpError(output: String): Boolean = DUMP_ERROR.containsMatchIn(output)

private const val PACKAGE_PATTERN = "(?:android|[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+)"
private const val CLASS_PATTERN = "[A-Za-z_.$][A-Za-z0-9_.$]*"
private val PACKAGE_NAME = Regex(PACKAGE_PATTERN)
private val PACKAGE_FIELD = Regex("^packageName=($PACKAGE_PATTERN)(?:\\s|$)")
private val ACTIVITY_COMPONENT = Regex("ActivityRecord\\{[^{}]*?\\bu\\d+\\s+($PACKAGE_PATTERN)/$CLASS_PATTERN(?:\\s+[^{}]*)?}")
private val WINDOW_TITLE = Regex("Window\\{[^{}]*?\\bu\\d+\\s+(.+)}")
private val WINDOW_COMPONENT = Regex("($PACKAGE_PATTERN)/$CLASS_PATTERN")
private val CURRENT_FOCUS = Regex("mCurrentFocus=(.+)")
private val FOCUSED_APP = Regex("mFocusedApp=(.+)")
private val AGGREGATE_RESUMED = Regex("ResumedActivity:\\s*(.+)")
private val DISPLAY_ID = Regex("^Display:\\s+mDisplayId=(\\d+)(?:\\s|$)")
private val TOP_FOCUSED_DISPLAY = Regex("^mTopFocusedDisplayId=(\\d+)(?:\\s|$)")
private val HOME_ACTIVITY_TYPE = Regex("(?:^|\\s)mActivityType=(?:home|recents)(?:\\s|[},]|$)")
private val DUMP_ERROR = Regex("(?im)^\\s*(?:Permission Denial|SecurityException|DUMP TIMEOUT|Can't find service|Error dumping service|Exception occurred while executing|Failure while dumping)")

// Exact matches avoid excluding games simply because a developer uses an Oculus/Meta prefix.
private val SYSTEM_PACKAGES = setOf(
    "android",
    "com.android.systemui",
    "com.android.settings",
    "com.android.launcher",
    "com.android.launcher3",
    "com.android.permissioncontroller",
    "com.google.android.permissioncontroller",
    "com.oculus.vrshell",
    "com.oculus.shellenv",
    "com.oculus.systemux",
    "com.oculus.home",
    "com.oculus.horizon",
    "com.oculus.guardian",
    "com.oculus.vrguardian",
    "com.questoptimizer",
)

private val SYSTEM_OVERLAY_TITLES = setOf(
    "NotificationShade",
    "StatusBar",
    "StatusBarWindow",
    "NavigationBar",
    "Keyguard",
    "InputMethod",
)
