package com.platecam.ui

import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.PersistableBundle
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateFormat
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.platecam.Endpoint
import com.platecam.LinkKind
import com.platecam.NetUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.util.Date

/** What the app itself can see of the phone, also while the camera service is off. */
data class Phone(
    val endpoints: List<Endpoint> = emptyList(),
    /** 0 (weak) to 3 (strong). */
    val signal: Int = 0,
    val battery: Int = -1,
    val charging: Boolean = false,
    val tempC: Float = 0f,
    /** Exempt from Android's own battery limits. */
    val unlimited: Boolean = true,
    val notifications: Boolean = true,
) {
    val lan get() = endpoints.filter { it.kind == LinkKind.LAN }
    val tailscale get() = endpoints.filter { it.kind == LinkKind.TAILSCALE }
}

private fun readPhone(ctx: Context): Phone {
    val b = ContextCompat.registerReceiver(
        ctx.applicationContext, null, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED,
    )
    val level = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    val scale = b?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
    @Suppress("DEPRECATION")
    val rssi = runCatching {
        ctx.applicationContext.getSystemService(WifiManager::class.java).connectionInfo.rssi
    }.getOrDefault(-100)
    return Phone(
        endpoints = NetUtils.endpoints(),
        signal = when { rssi >= -60 -> 3; rssi >= -70 -> 2; rssi >= -80 -> 1; else -> 0 },
        battery = if (level >= 0 && scale > 0) level * 100 / scale else -1,
        charging = (b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0,
        tempC = (b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f,
        unlimited = ctx.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) == true,
        notifications = ctx.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() != false,
    )
}

@Composable
fun rememberPhone(): State<Phone> {
    val ctx = LocalContext.current
    val s = remember { mutableStateOf(readPhone(ctx)) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(Unit) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                s.value = withContext(Dispatchers.IO) { readPhone(ctx) }
                delay(3_000)
            }
        }
    }
    return s
}

fun openSettings(ctx: Context, action: String, forApp: Boolean = false) {
    val i = Intent(action).apply {
        if (forApp) data = Uri.parse("package:${ctx.packageName}")
        if (action == Settings.ACTION_APP_NOTIFICATION_SETTINGS) putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
    }
    runCatching { ctx.startActivity(i) }
        .onFailure { runCatching { ctx.startActivity(Intent(Settings.ACTION_SETTINGS)) } }
}

fun openLinkInBrowser(ctx: Context, url: String) {
    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

/** Copies the address with its password, keeping it out of Android's clipboard preview. */
fun copySecret(ctx: Context, url: String) {
    val clip = ClipData.newPlainText("PlateCam address for Workbench", url)
    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
    toast(ctx, "Address copied")
}

fun copy(ctx: Context, text: String) {
    ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("PlateCam address", text))
    toast(ctx, "Copied $text")
}

fun toast(ctx: Context, text: String) = Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show()

fun clock(ctx: Context, at: Long): String = DateFormat.getTimeFormat(ctx).format(Date(at))

fun duration(ms: Long): String {
    val min = ms / 60_000
    return when {
        min < 1 -> "under 1 min"
        min < 60 -> "$min min"
        else -> "${min / 60} h ${min % 60} min"
    }
}
