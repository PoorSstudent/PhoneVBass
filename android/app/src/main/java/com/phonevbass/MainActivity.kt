package com.phonevbass

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.phonevbass.audio.AudioEngineController
import com.phonevbass.ui.CalibrationSheet
import com.phonevbass.ui.Eq15Screen
import com.phonevbass.ui.HomeScreen
import com.phonevbass.ui.PhoneVBassTheme
import com.phonevbass.ui.SettingsScreen

private enum class AppRoute {
    HOME,
    SETTINGS,
    EQ15,
}

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        AudioEngineController.init(applicationContext)

        setContent {
            PhoneVBassTheme {
                PhoneVBassApp(activity = this)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        AudioEngineController.setUiVisible(true)
    }

    override fun onResume() {
        super.onResume()
        AudioEngineController.refreshDiagnostics(applicationContext)
    }

    override fun onStop() {
        AudioEngineController.setUiVisible(false)
        super.onStop()
    }
}

@Composable
private fun PhoneVBassApp(activity: ComponentActivity) {
    val config by AudioEngineController.config.collectAsState()
    val uiState by AudioEngineController.uiState.collectAsState()

    var route by remember { mutableStateOf(AppRoute.HOME) }
    var focusSetup by remember { mutableStateOf(false) }
    var calibrationOpen by remember { mutableStateOf(false) }

    val mediaProjectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            AudioEngineController.startCapture(activity.applicationContext, result.resultCode, data)
        }
    }

    val launchMediaProjection = {
        val mgr = activity.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjectionLauncher.launch(mgr.createScreenCaptureIntent())
    }

    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    val fallbackPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val recordGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(
                activity,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
        if (recordGranted) {
            launchMediaProjection()
        } else {
            val msg = if (config.englishUi) {
                "Audio capture permission (RECORD_AUDIO) is required for fallback capture mode"
            } else {
                "兼容内录模式需要授予录音权限（仅用于全局内录处理）"
            }
            Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
        }
    }

    val notificationOnlyLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        val action = pendingAction
        pendingAction = null
        action?.invoke()
    }

    val startFallbackCapture = {
        val missing = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(
                activity,
                Manifest.permission.RECORD_AUDIO,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            missing.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                activity,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (missing.isNotEmpty()) {
            fallbackPermissionLauncher.launch(missing.toTypedArray())
        } else {
            launchMediaProjection()
        }
    }

    val requestStartCapture = {
        if (AudioEngineController.canStartExclusiveLoopback()) {
            val startExclusive = {
                AudioEngineController.startExclusiveLoopback(activity.applicationContext) {
                    // Fallback transparently only if the ROM rejects AudioPolicy loopback.
                    startFallbackCapture()
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    activity,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                pendingAction = startExclusive
                notificationOnlyLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                startExclusive()
            }
        } else {
            startFallbackCapture()
        }
    }

    BackHandler(enabled = route != AppRoute.HOME) {
        route = when (route) {
            AppRoute.EQ15 -> AppRoute.SETTINGS
            AppRoute.SETTINGS -> AppRoute.HOME
            AppRoute.HOME -> AppRoute.HOME
        }
    }

    Crossfade(
        targetState = route,
        animationSpec = tween(160),
        label = "screenNav",
    ) { current ->
        when (current) {
            AppRoute.HOME -> HomeScreen(
                config = config,
                uiState = uiState,
                onToggleCapture = { wantOn ->
                    if (wantOn) {
                        requestStartCapture()
                    } else {
                        AudioEngineController.stopCapture(activity.applicationContext)
                    }
                },
                onUpdateConfig = { transform -> AudioEngineController.updateConfig(transform) },
                onOpenCalibration = { calibrationOpen = true },
                onOpenSettings = { jumpToSetup ->
                    focusSetup = jumpToSetup
                    route = AppRoute.SETTINGS
                },
            )

            AppRoute.SETTINGS -> SettingsScreen(
                config = config,
                uiState = uiState,
                focusSetupSection = focusSetup,
                onUpdateConfig = { transform -> AudioEngineController.updateConfig(transform) },
                onResetAll = { AudioEngineController.resetDefaults() },
                onOpenEq15 = { route = AppRoute.EQ15 },
                onBack = {
                    focusSetup = false
                    route = AppRoute.HOME
                },
            )

            AppRoute.EQ15 -> Eq15Screen(
                config = config,
                onUpdateConfig = { transform -> AudioEngineController.updateConfig(transform) },
                onBack = { route = AppRoute.SETTINGS },
            )
        }
    }

    if (calibrationOpen) {
        CalibrationSheet(
            initialCutoffHz = config.cutoffHz,
            englishUi = config.englishUi,
            onApply = { cutoffHz, boxF0Hz ->
                AudioEngineController.updateConfig {
                    it.copy(cutoffHz = cutoffHz, boxF0Hz = boxF0Hz)
                }
                calibrationOpen = false
            },
            onDismiss = { calibrationOpen = false },
        )
    }
}
