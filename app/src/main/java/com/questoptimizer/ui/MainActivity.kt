package com.questoptimizer.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModelProvider
import com.questoptimizer.contract.GameProfile

class MainActivity : ComponentActivity() {
    private val controller by lazy { ViewModelProvider(this)[OptimizerController::class.java] }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        val action = controller.pendingPermissionAction
        controller.pendingPermissionAction = null
        action?.invoke()
    }

    private val actions by lazy {
        object : OptimizerActions by controller {
            override fun startAutomatic() = withNotificationPermission(controller::startAutomatic)
            override fun launchOptimized(profile: GameProfile) = withNotificationPermission { controller.launchOptimized(profile) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val state by controller.state.collectAsState()
            QuestOptimizerApp(state, actions)
        }
    }

    override fun onStart() {
        super.onStart()
        controller.setVisible(true)
    }

    override fun onStop() {
        controller.setVisible(false)
        super.onStop()
    }

    private fun withNotificationPermission(action: () -> Unit) {
        if (controller.state.value.demoMode || Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        ) {
            action()
            return
        }
        if (controller.pendingPermissionAction != null) return
        controller.pendingPermissionAction = action
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}
