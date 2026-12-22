package com.questoptimizer.core.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.questoptimizer.contract.GameProfile
import com.questoptimizer.core.adb.WirelessAdbEngine
import com.questoptimizer.core.foreground.ForegroundAppWatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * User-initiated foreground service for continuous local game monitoring.
 *
 * Manifest integration requires an unexported service with foregroundServiceType="specialUse" and
 * android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE explaining the monitoring use case, plus
 * FOREGROUND_SERVICE and FOREGROUND_SERVICE_SPECIAL_USE permissions. Request POST_NOTIFICATIONS
 * for notification visibility on Android 13+. Start from a visible activity in response to the user.
 *
 * The caller supplies an application-scoped profile repository callback. START_NOT_STICKY avoids
 * restarting with a missing repository after process death. A later user-initiated start restores
 * any pending automatic overrides before applying another profile.
 */
class AutoOptimizerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var coordinator: AutoOptimizerCoordinator
    private var worker: Job? = null
    private var stopping: Job? = null
    private var runRequested = false
    private var latestStartId = 0

    override fun onCreate() {
        super.onCreate()
        coordinator = getCoordinator(applicationContext)
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Automatic optimization", NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        promoteToForeground(intent?.action == ACTION_START)

        when (intent?.action) {
            ACTION_START -> {
                runRequested = profileLookup != null
                if (runRequested) {
                    if (stopping?.isActive != true) startWorker()
                } else {
                    stopWorker()
                }
            }
            else -> {
                runRequested = false
                stopWorker()
            }
        }
        return START_NOT_STICKY
    }

    private fun promoteToForeground(monitoring: Boolean) {
        val stopIntent = Intent(this, AutoOptimizerService::class.java).setAction(ACTION_STOP)
        val stopAction = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle("Quest Optimizer")
            .setContentText(if (monitoring) "Automatic optimization is monitoring the headset" else "Restoring automatic settings")
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop and restore", stopAction).build())
            .build()
        val foregroundType = if (Build.VERSION.SDK_INT >= 34) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        startForeground(NOTIFICATION_ID, notification, foregroundType)
    }

    private fun startWorker() {
        if (worker?.isActive == true) return
        worker = scope.launch {
            coordinator.run()
            // A normal return means the coordinator could not start monitoring. Cancellation is
            // handled by stopWorker() and Android teardown, including the final restore attempt.
            if (stopping?.isActive != true) {
                runRequested = false
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(latestStartId)
            }
        }
    }

    private fun stopWorker() {
        if (stopping?.isActive == true) return
        stopping = scope.launch {
            val activeWorker = worker
            worker = null
            if (activeWorker?.isActive == true) {
                activeWorker.cancelAndJoin()
            } else {
                // Handles an explicit Stop request when the previous process died with an override.
                coordinator.restorePending()
            }
            if (runRequested) {
                startWorker()
            } else {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(latestStartId)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        // The coordinator restores on orderly cancellation. Its durable record also covers cases
        // where Android terminates the process before asynchronous cleanup gets a chance to finish.
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "quest_automatic_optimizer"
        private const val NOTIFICATION_ID = 1201
        private const val ACTION_START = "com.questoptimizer.core.service.START_AUTOMATIC_OPTIMIZATION"
        private const val ACTION_STOP = "com.questoptimizer.core.service.STOP_AUTOMATIC_OPTIMIZATION"

        @Volatile
        private var profileLookup: (suspend (String) -> GameProfile?)? = null

        @Volatile
        private var sharedCoordinator: AutoOptimizerCoordinator? = null

        /** The callback must be backed by an application-scoped repository, not an Activity. */
        fun start(context: Context, profileLookup: suspend (String) -> GameProfile?) {
            this.profileLookup = profileLookup
            val app = context.applicationContext
            app.startForegroundService(Intent(app, AutoOptimizerService::class.java).setAction(ACTION_START))
        }

        /** Requests a graceful stop. Wait for a non-running, restored state before manual writes. */
        fun requestStop(context: Context) {
            val app = context.applicationContext
            app.startForegroundService(Intent(app, AutoOptimizerService::class.java).setAction(ACTION_STOP))
        }

        fun state(context: Context): StateFlow<AutoOptimizerState> = getCoordinator(context.applicationContext).state

        private fun getCoordinator(context: Context): AutoOptimizerCoordinator = sharedCoordinator ?: synchronized(this) {
            sharedCoordinator ?: run {
                val engine = WirelessAdbEngine.getInstance(context)
                val watcher = ForegroundAppWatcher { command -> engine.executeShell(command) }
                AutoOptimizerCoordinator(
                    engine = engine,
                    foregroundPackage = watcher::currentForegroundPackage,
                    profileLookup = { packageName ->
                        val lookup = checkNotNull(profileLookup) { "Automatic profile repository is not configured" }
                        lookup(packageName)
                    },
                    recoveryStore = PreferenceRecoveryStore(
                        context.getSharedPreferences("automatic_optimizer", Context.MODE_PRIVATE),
                    ),
                ).also { sharedCoordinator = it }
            }
        }
    }
}

private class PreferenceRecoveryStore(private val preferences: SharedPreferences) : AutoOptimizerRecoveryStore {
    override fun isRestorationPending(): Boolean = preferences.getBoolean(KEY_PENDING_RESTORE, false)

    override fun setRestorationPending(pending: Boolean) {
        check(preferences.edit().putBoolean(KEY_PENDING_RESTORE, pending).commit()) {
            "Could not save automatic profile restoration state"
        }
    }

    private companion object {
        const val KEY_PENDING_RESTORE = "restore_pending"
    }
}
