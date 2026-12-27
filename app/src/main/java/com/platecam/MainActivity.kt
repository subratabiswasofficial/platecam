package com.platecam

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.platecam.ui.AppRoot
import com.platecam.ui.DimScreen
import com.platecam.ui.PlateCamTheme
import com.platecam.ui.Screen
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {

    private var dim by mutableStateOf(false)
    private var lastTouch = 0L

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (granted(Manifest.permission.CAMERA)) StreamService.start(this)
        else Toast.makeText(this, "PlateCam needs the camera permission to stream", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            PlateCamTheme {
                var screen by rememberSaveable { mutableStateOf(Screen.CAMERA) }
                val on by PlateCam.on.collectAsStateWithLifecycle()
                val cfg by PlateCam.config.collectAsStateWithLifecycle()
                val night = isSystemInDarkTheme()
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).run {
                        isAppearanceLightStatusBars = !night && !dim && screen != Screen.CAMERA
                        isAppearanceLightNavigationBars = !night && !dim
                    }
                }
                // Some phones close even a streaming app minutes after the screen locks. An app that
                // is still in front is left alone, so go dark instead of letting the phone lock itself.
                val awake = on && cfg.keepAwake
                LaunchedEffect(awake, dim) { keepScreenOn(awake || dim) }
                LaunchedEffect(awake, screen) {
                    lastTouch = SystemClock.elapsedRealtime()
                    while (awake && screen != Screen.LOGIN) {
                        delay(2_000)
                        if (!dim && hasWindowFocus() && SystemClock.elapsedRealtime() - lastTouch > DIM_AFTER_MS) applyDim(true)
                    }
                }
                if (dim) {
                    BackHandler { applyDim(false) }
                    DimScreen(onWake = { applyDim(false) })
                } else {
                    AppRoot(
                        screen, go = { screen = it },
                        onStart = ::requestStart,
                        onStop = { StreamService.stop(this) },
                        onDim = { applyDim(true) },
                        onShare = { share ->
                            PlateCam.setShare(enabled = share)
                            if (share && !on) requestStart()
                        },
                    )
                }
            }
        }
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    override fun onUserInteraction() {
        super.onUserInteraction()
        lastTouch = SystemClock.elapsedRealtime()
    }

    override fun onResume() {
        super.onResume()
        lastTouch = SystemClock.elapsedRealtime()
        // The camera was left on, but a reboot, update or kill ended it: pick it up again.
        if (PlateCam.on.value && StreamService.instance == null && granted(Manifest.permission.CAMERA)) StreamService.start(this)
    }

    private fun requestStart() {
        val needed = buildList {
            if (!granted(Manifest.permission.CAMERA)) add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isEmpty()) StreamService.start(this) else permissions.launch(needed.toTypedArray())
    }

    private fun keepScreenOn(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** Near-black, minimum-brightness screen: no glare on the print, no OLED burn-in. */
    private fun applyDim(on: Boolean) {
        dim = on
        lastTouch = SystemClock.elapsedRealtime()
        window.attributes = window.attributes.apply {
            screenBrightness = if (on) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        val ctl = WindowCompat.getInsetsController(window, window.decorView)
        if (on) {
            ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctl.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            ctl.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private companion object {
        const val DIM_AFTER_MS = 60_000L
    }
}
