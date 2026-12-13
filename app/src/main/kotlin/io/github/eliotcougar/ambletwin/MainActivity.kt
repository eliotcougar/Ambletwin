package io.github.eliotcougar.ambletwin

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.edit
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.*
import kotlinx.coroutines.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val light =
            androidx.activity.SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            )
        enableEdgeToEdge(statusBarStyle = light, navigationBarStyle = light)
        setContent {
            MaterialTheme(
                colorScheme =
                    lightColorScheme(
                        primary = Pine,
                        onPrimary = Color.White,
                        secondary = Pine,
                        primaryContainer = Mint,
                        secondaryContainer = Mint,
                        onSecondaryContainer = Ink,
                        onPrimaryContainer = Ink,
                        background = Paper,
                        surface = Color.White,
                        surfaceContainerLow = Paper,
                        onSurface = Ink,
                        onBackground = Ink,
                        onSurfaceVariant = Muted,
                        outlineVariant = Color(0xFFDDE5DF),
                        surfaceVariant = Color(0xFFEDF2ED),
                        outline = Color(0xFF74877D),
                    )
            ) {
                Ambletwin()
            }
        }
    }
}

@Composable
private fun Ambletwin(model: AppModel = viewModel()) {
    val playback by model.playback.collectAsStateWithLifecycle()
    val roads by model.progress.collectAsStateWithLifecycle()
    val holder = rememberSaveableStateHolder()
    val depth = model.depth
    val page = model.screen
    val alerts = remember { SnackbarHostState() }
    LifecycleStartEffect(model) {
        MockLocationService.refreshVisibleSession()
        FlexibleRoads.prepare(model.app, false)
        onStopOrDispose {}
    }
    BackHandler(depth > 0) { if (!model.importing) model.back() }
    LaunchedEffect(playback.error) {
        if (playback.error != 0) model.message = model.app.getString(playback.error)
    }
    LaunchedEffect(model.message) {
        model.message?.let {
            alerts.showSnackbar(it)
            model.message = null
        }
    }
    Box(Modifier.fillMaxSize().background(Paper).imePadding()) {
        holder.SaveableStateProvider(depth) {
            DisposableEffect(page) {
                onDispose { if (model.depth < depth) holder.removeState(depth) }
            }
            when (page) {
                Screen.Map -> MapScreen(model, playback, roads)
                Screen.Library -> LibraryScreen(model)
                Screen.Schedule -> ScheduleScreen(model, playback, roads)
                Screen.Backup -> BackupScreen(model, playback)
                Screen.Drives -> DriveScreen(model, roads)
                is Screen.Pin -> PinEditor(model, page)
                is Screen.Group -> GroupEditor(model, page)
                is Screen.Stop -> StopEditor(model, page, roads)
            }
        }
        SnackbarHost(alerts, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
    }
    model.manualRequest?.let { choice ->
        Confirm(
            stringResource(R.string.manual_switch_title, choice.pin.center.title(model.app)),
            stringResource(R.string.manual_switch_body),
            stringResource(R.string.manual_switch),
            { model.manualRequest = null },
        ) {
            model.select(choice)
        }
    }
    StartPlayback(model)
}

@Composable
private fun StartPlayback(model: AppModel) {
    val context = LocalContext.current
    val permissions =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (!model.importing) MockLocationService.apply(context)
        }
    var setup by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(model.startRequested) {
        if (!model.startRequested || model.importing) return@LaunchedEffect
        model.startRequested = false
        when {
            !MockLocationService.isSelected(context) -> setup = R.string.setup
            !MockLocationService.locationEnabled(context) -> setup = R.string.enable_location_title
            !model.mode(model.scheduled) -> Unit
            else -> {
                val requests = mutableListOf<String>()
                fun ask(permission: String, key: String) {
                    if (
                        !model.prefs.getBoolean(key, false) &&
                            context.checkSelfPermission(permission) !=
                                PackageManager.PERMISSION_GRANTED
                    ) {
                        model.prefs.edit { putBoolean(key, true) }
                        requests += permission
                    }
                }
                if (Build.VERSION.SDK_INT >= 33)
                    ask(Manifest.permission.POST_NOTIFICATIONS, "notification_prompt_shown")
                if (PlayServicesMock.isAvailable(context))
                    ask(
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                        "fused_location_permission_prompt_shown",
                    )
                if (requests.isEmpty()) MockLocationService.apply(context)
                else permissions.launch(requests.toTypedArray())
            }
        }
    }
    if (setup != 0) {
        val dev = setup == R.string.setup
        Confirm(
            stringResource(setup),
            stringResource(if (dev) R.string.setup_body else R.string.enable_location_body),
            stringResource(
                if (dev) R.string.open_developer_options else R.string.location_settings
            ),
            { setup = 0 },
        ) {
            setup = 0
            context.openSettings(dev)
        }
    }
}

fun android.content.Context.openSettings(dev: Boolean) {
    val intent =
        Intent(
            if (dev) Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
            else Settings.ACTION_LOCATION_SOURCE_SETTINGS
        )
    try {
        startActivity(intent)
    } catch (_: android.content.ActivityNotFoundException) {
        startActivity(Intent(Settings.ACTION_SETTINGS))
    }
}
