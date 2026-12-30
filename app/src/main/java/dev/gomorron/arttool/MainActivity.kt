package dev.gomorron.arttool

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.gomorron.arttool.camera.BumpWatcher
import dev.gomorron.arttool.camera.CameraRig
import dev.gomorron.arttool.camera.CameraStatus
import dev.gomorron.arttool.ui.ArtTheme
import dev.gomorron.arttool.ui.CameraAccess
import dev.gomorron.arttool.ui.CameraLayer
import dev.gomorron.arttool.ui.GuideLayer
import dev.gomorron.arttool.ui.GuideScreen
import dev.gomorron.arttool.ui.HomeScreen
import dev.gomorron.arttool.ui.OptionsScreen
import dev.gomorron.arttool.ui.SetupScreen
import dev.gomorron.arttool.ui.TraceTouchShield
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dark = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(dark, dark)
        if (savedInstanceState == null) handle(intent)
        setContent { ArtTheme { CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) { Root() } } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        if (intent.action == Intent.ACTION_SEND) {
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let {
                vm.exitTrace()
                vm.save()
                vm.import(it)
            }
        } else if (intent.getBooleanExtra(RESUME_LAST, false)) vm.resumeLast()
    }

    override fun onStop() {
        super.onStop()
        vm.save()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val up = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP
        if (vm.volumeKeysActive && (up || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (event.action == KeyEvent.ACTION_DOWN) vm.stepOpacity(up)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    @Composable
    private fun Root() {
        val screen = vm.screen
        Box(Modifier.fillMaxSize()) {
            if (vm.session != null && (screen == Screen.SETUP || screen == Screen.TRACE)) Workspace(screen == Screen.TRACE)
            else when (screen) {
                Screen.GUIDE -> GuideScreen(vm)
                Screen.OPTIONS -> OptionsScreen(vm)
                else -> HomeScreen(vm)
            }
            if (screen != Screen.TRACE) Overlays()
        }
    }

    /** Progress and short messages. Never composed in Trace Mode. */
    @Composable
    private fun Overlays() {
        val bar = remember { SnackbarHostState() }
        val notice = vm.notice
        LaunchedEffect(notice) {
            if (notice == null) return@LaunchedEffect
            val r = bar.showSnackbar(notice.text, notice.action, withDismissAction = true, duration = androidx.compose.material3.SnackbarDuration.Long)
            if (r == SnackbarResult.ActionPerformed) notice.onAction()
            if (vm.notice === notice) vm.notice = null
        }
        vm.busy?.let {
            Box(Modifier.fillMaxSize().background(Color(0xCC081A19)).clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null) {}, Alignment.Center) {
                Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Text("$it…")
                }
            }
        }
        Box(Modifier.fillMaxSize().safeDrawingPadding(), Alignment.TopCenter) { SnackbarHost(bar) }
    }

    @Composable
    private fun Workspace(tracing: Boolean) {
        val rig = remember { CameraRig(this) }
        val preview = remember {
            PreviewView(this).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                scaleType = PreviewView.ScaleType.FILL_CENTER
            }
        }
        DisposableEffect(Unit) { onDispose { rig.release() } }

        fun allowed() = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        var granted by remember { mutableStateOf(allowed()) }
        var blocked by rememberSaveable { mutableStateOf(false) }
        var retry by remember { mutableIntStateOf(0) }
        val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            granted = it
            // Android stops showing the question after repeated refusals; only settings can undo that.
            blocked = !it && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
        }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { granted = allowed() }

        CameraLayer(vm, rig, preview, retry, granted)
        if (tracing || (vm.tab != Tab.CUTOUT && vm.tab != Tab.CROP)) GuideLayer(vm, rig, if (tracing) vm.settings.trace.pulseSeconds else 0)
        if (tracing) Trace(rig)
        else SetupScreen(
            vm, rig, preview,
            CameraAccess(granted, blocked, { request.launch(Manifest.permission.CAMERA) }, {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            }) { retry++ },
        )
        WindowMode(tracing)
    }

    /** Adds nothing visible: touches are swallowed and the exits are felt, not seen. */
    @Composable
    private fun Trace(rig: CameraRig) {
        val view = LocalView.current
        fun buzz(strong: Boolean) = view.performHapticFeedback(if (strong) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.KEYBOARD_TAP)
        fun leave() {
            buzz(true)
            vm.exitTrace()
        }
        var armedAt by remember { mutableLongStateOf(-10_000L) }
        BackHandler {
            val now = SystemClock.elapsedRealtime()
            if (now - armedAt < BACK_WINDOW_MS) leave() else { armedAt = now; buzz(false) }
        }
        TraceTouchShield(vm.corner, ::leave)
        BumpWatcher(vm.settings.trace.bumpAlert) { buzz(true) }
        // A lasting camera failure is explained in setup, because nothing may be written over the tracing view.
        val status = rig.status
        LaunchedEffect(status) {
            if (status is CameraStatus.Problem) {
                delay(4000)
                vm.exitTrace("Trace Mode ended: ${status.trouble.title.lowercase()}.")
            }
        }
    }

    @Composable
    private fun WindowMode(tracing: Boolean) {
        DisposableEffect(Unit) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        }
        val bright = tracing && vm.settings.trace.fullBrightness
        DisposableEffect(tracing, bright) {
            val bars = WindowCompat.getInsetsController(window, window.decorView)
            if (tracing) {
                bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                bars.hide(WindowInsetsCompat.Type.systemBars())
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
                if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
            }
            if (bright) window.attributes = window.attributes.apply { screenBrightness = 1f }
            onDispose {
                if (tracing) {
                    bars.show(WindowInsetsCompat.Type.systemBars())
                    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
                if (bright) window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
            }
        }
    }

    companion object {
        const val RESUME_LAST = "resumeLast"
        private const val BACK_WINDOW_MS = 3000L
    }
}
