package com.platecam.ui

import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.platecam.Orientation
import com.platecam.PlateCam
import com.platecam.Resolution
import com.platecam.StreamConfig
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(go: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val cfg by PlateCam.config.collectAsStateWithLifecycle()
    val st by PlateCam.status.collectAsStateWithLifecycle()
    val guideDone by PlateCam.guideDone.collectAsStateWithLifecycle()
    val phone by rememberPhone()

    Page("Settings") {
        Hairline()
        Heading("Picture")
        Text("You can also change these from Workbench.", style = Small, color = pal.mute)
        Choice("Resolution", "${cfg.resolution.width} × ${cfg.resolution.height}", Resolution.entries, cfg.resolution, { it.label }) { r ->
            PlateCam.update { it.copy(resolution = r) }
        }
        Choice("Frame rate", "${cfg.fps} per second", StreamConfig.RATES, cfg.fps, { "$it" }) { f -> PlateCam.update { it.copy(fps = f) } }
        Choice(
            "Rotation", if (cfg.orientation == Orientation.AUTO) "Follows the phone" else "Always ${cfg.orientation.label}",
            Orientation.entries, cfg.orientation, { it.label },
        ) { o -> PlateCam.update { it.copy(orientation = o) } }

        var q by remember { mutableFloatStateOf(cfg.quality.toFloat()) }
        LaunchedEffect(cfg.quality) { q = cfg.quality.toFloat() }
        Column(Modifier.padding(vertical = 12.dp)) {
            Row {
                Text("Picture quality", Modifier.weight(1f), style = Body, color = pal.ink)
                Text("${q.roundToInt()}", style = Strong, color = pal.ink)
            }
            Slider(
                q, { q = it }, Modifier.semantics { contentDescription = "Picture quality" },
                onValueChangeFinished = { PlateCam.update { it.copy(quality = q.roundToInt()) } },
                valueRange = 30f..95f,
                thumb = { Box(Modifier.size(20.dp).clip(CircleShape).background(pal.ink)) },
                track = {
                    Box(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(pal.hair)) {
                        Box(Modifier.fillMaxWidth((q - 30f) / 65f).height(8.dp).background(pal.ink))
                    }
                },
            )
        }
        SwitchRow("Date and time", "Printed on every picture", cfg.timestamp) { v -> PlateCam.update { it.copy(timestamp = v) } }

        Hairline()
        Heading("Leaving it on")
        SwitchRow("Keep the screen on", "Goes dark after a minute instead of locking", cfg.keepAwake) { v -> PlateCam.update { it.copy(keepAwake = v) } }
        SwitchRow("Slow down when hot", "Fewer pictures until the phone cools", cfg.thermalGuard) { v -> PlateCam.update { it.copy(thermalGuard = v) } }
        SwitchRow("Sleep when Workbench isn’t watching", "Wakes in about a second", cfg.standby) { v -> PlateCam.update { it.copy(standby = v) } }
        Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val warn = !phone.unlimited || PlateCam.fussyPhone && !guideDone
            Column(Modifier.weight(1f)) {
                Text("Run in the background", style = Body, color = pal.ink)
                Text(
                    when {
                        !phone.unlimited -> "Android may stop PlateCam overnight"
                        warn -> "${brand()} may close PlateCam when locked"
                        else -> "Battery limits are off"
                    },
                    style = Small, color = if (warn) pal.bad else pal.mute,
                )
            }
            when {
                !phone.unlimited -> Btn("Allow", Kind.OUTLINE) { openSettings(ctx, Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, forApp = true) }
                PlateCam.fussyPhone -> Btn(if (warn) "Fix" else "Steps", Kind.OUTLINE) { go(Screen.GUIDE) }
            }
        }
        NotificationsOff(phone)

        Hairline()
        Heading("This phone")
        val temp = phone.tempC.roundToInt()
        FactRow {
            Fact(if (phone.tempC > 0) "$temp°" else "–", if (st.active) st.thermal.label else "Battery temperature")
            Fact(if (phone.battery >= 0) "${phone.battery}%" else "–", if (phone.charging) "Charging" else "Not charging")
        }
        FactRow {
            Fact(if (st.active) duration(System.currentTimeMillis() - st.startedAt) else "Off", "Running")
            Fact(if (st.kbps >= 100) "%.1f Mb/s".format(st.kbps / 1000) else "${st.kbps.roundToInt()} kb/s", "Sending")
        }
        if (st.active && st.width > 0) FactRow {
            Fact("%.0f".format(st.fps), "Pictures per second")
            Fact("${st.width} × ${st.height}", "Picture size")
        }
        if (phone.charging && phone.battery >= 80) Text(
            "If this phone stays plugged in, turn on its charge limit (about 80%). The battery lasts much longer.",
            Modifier.padding(top = 8.dp), style = Small, color = pal.mute,
        )
    }
}

// ------------------------------------------------------------------ keeping it alive

/** The steps only the owner can take: Android gives apps no way to read or change these settings. */
@Composable
fun GuideScreen(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val phone by rememberPhone()
    Page("Keep it running") {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(
                (if (PlateCam.fussyPhone) "${brand()} closes apps some minutes after the screen locks, even while they stream."
                else "Some phones close apps after the screen locks, even while they stream.") + " PlateCam can’t switch that off itself.",
                style = Body, color = pal.mute,
            )
            Step("1", "Leave PlateCam open", "Don’t press the power button. PlateCam turns the screen black by itself and stays in front, so it isn’t closed.")
            Step(
                "2", "Allow it in the background",
                if (PlateCam.oplusPhone) "In App info, open Battery usage. Turn on “Allow background activity” and “Allow auto launch”."
                else "In App info, open Battery and choose the setting without limits.",
            )
            Btn("Open App info", Kind.SOLID, Modifier.fillMaxWidth()) { openSettings(ctx, Settings.ACTION_APPLICATION_DETAILS_SETTINGS, forApp = true) }
            if (!phone.unlimited) Btn("Turn off battery limits", Kind.SOLID, Modifier.fillMaxWidth()) {
                openSettings(ctx, Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, forApp = true)
            }
            Step("3", "Lock it in recent apps", "Open recent apps, tap the menu on the PlateCam card and choose Lock. Don’t swipe PlateCam away.")
            Btn("I’ve done this", Kind.MAIN, Modifier.fillMaxWidth()) { PlateCam.setGuideDone(); onDone() }
            Text("If it still gets closed, PlateCam sends you an alert within 10 minutes.", style = Small, color = pal.mute)
        }
    }
}

@Composable
private fun Step(number: String, title: String, text: String) = Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Text(number, Modifier.width(20.dp), style = Large, color = pal.ink)
    Column {
        Text(title, style = Strong, color = pal.ink)
        Text(text, style = Small, color = pal.mute)
    }
}
