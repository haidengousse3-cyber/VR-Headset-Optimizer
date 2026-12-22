package com.questoptimizer.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.Drawable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class InstalledApp(
    val packageName: String,
    val appName: String,
    val icon: Bitmap? = null,
    val isVrApp: Boolean = false,
)

/** Discovers visible apps with a normal or immersive launcher activity. */
class InstalledAppScanner(context: Context) {
    private val appContext = context.applicationContext
    private val packageManager = appContext.packageManager

    suspend fun scan(): List<InstalledApp> = withContext(Dispatchers.IO) {
        val candidates = linkedMapOf<String, LaunchTarget>()
        for (category in LAUNCH_CATEGORIES) {
            for (target in queryTargets(category)) {
                val packageName = target.info.activityInfo.packageName
                candidates.putIfAbsent(packageName, target)
            }
        }

        candidates.values.map { target ->
            val packageName = target.info.activityInfo.packageName
            val appInfo = target.info.activityInfo.applicationInfo
            val label = runCatching { appInfo.loadLabel(packageManager).toString() }
                .getOrNull()?.takeIf { it.isNotBlank() } ?: packageName
            val icon = runCatching { appInfo.loadIcon(packageManager).toBitmap() }.getOrNull()
            InstalledApp(packageName, label, icon, target.category == VR_CATEGORY)
        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.appName })
    }

    /** Resolve the activity again so that removed or disabled applications fail cleanly. */
    fun launch(packageName: String): Result<Unit> = runCatching {
        require(packageName.isNotBlank()) { "An app package is required." }
        val target = LAUNCH_CATEGORIES.firstNotNullOfOrNull { category ->
            queryTargets(category, packageName).firstOrNull()
        } ?: error("This app no longer has an available launch activity.")

        val info = target.info.activityInfo
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(target.category)
            .setClassName(info.packageName, info.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        appContext.startActivity(intent)
    }

    @Suppress("DEPRECATION") // This API is available on all supported Horizon OS versions.
    private fun queryTargets(category: String, packageName: String? = null): List<LaunchTarget> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(category).setPackage(packageName)
        return packageManager.queryIntentActivities(intent, 0)
            .filter { result ->
                val info = result.activityInfo
                info.exported && info.enabled && info.applicationInfo.enabled &&
                    info.packageName != appContext.packageName && info.packageName !in EXCLUDED_PACKAGES
            }
            .map { LaunchTarget(it, category) }
    }

    private fun Drawable.toBitmap(): Bitmap {
        val bitmap = Bitmap.createBitmap(ICON_SIZE, ICON_SIZE, Bitmap.Config.ARGB_8888)
        val oldBounds = Rect(bounds)
        try {
            setBounds(0, 0, ICON_SIZE, ICON_SIZE)
            draw(Canvas(bitmap))
        } finally {
            bounds = oldBounds
        }
        return bitmap
    }

    private data class LaunchTarget(val info: ResolveInfo, val category: String)

    private companion object {
        const val VR_CATEGORY = "com.oculus.intent.category.VR"
        const val ICON_SIZE = 96

        // Prefer an immersive activity when the same package advertises multiple entry points.
        val LAUNCH_CATEGORIES = listOf(VR_CATEGORY, Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_INFO)
        val EXCLUDED_PACKAGES = setOf(
            "com.android.launcher",
            "com.android.launcher3",
            "com.android.systemui",
            "com.oculus.vrshell",
            "com.oculus.systemux",
            "com.oculus.shellenv",
            "com.oculus.home",
        )
    }
}
