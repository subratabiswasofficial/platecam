package com.platecam.ui

import android.graphics.BitmapFactory
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.platecam.FrameHub
import com.platecam.PlateCam
import com.platecam.StreamService
import com.platecam.StreamStatus
import com.platecam.ThermalTier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private enum class Tool(val label: String) { ZOOM("Zoom"), BRIGHT("Brightness"), FOCUS("Focus") }

@Composable
fun CameraScreen(wide: Boolean, onStart: () -> Unit, onStop: () -> Unit, onDim: () -> Unit, go: (Screen) -> Unit) {
    val st by PlateCam.status.collectAsStateWithLifecycle()
    val offAt by PlateCam.offAt.collectAsStateWithLifecycle()
    when {
        !st.active -> Off(st, wide, onStart, go)
        offAt > 0L -> TurnedOff(st, offAt, wide, onStart, onStop, onDim)
        else -> Live(st, wide, onStop, onDim, go)
    }
}

// ------------------------------------------------------------------ off

@Composable
private fun Off(st: StreamStatus, wide: Boolean, onStart: () -> Unit, go: (Screen) -> Unit) {
    val phone by rememberPhone()
    val guideDone by PlateCam.guideDone.collectAsStateWithLifecycle()
    val away by PlateCam.away.collectAsStateWithLifecycle()
    val ctx = LocalContext.current

    val checks: @Composable ColumnScope.() -> Unit = {
        Text("Camera is off", Modifier.semantics { heading() }, style = Title, color = Color.White)
        Text(
            "Stand the phone where it can see the whole plate, then start.",
            Modifier.padding(top = 12.dp, bottom = 32.dp), style = Body, color = FinderMute,
        )
        if (!phone.wifi) {
            Check(Ic.Wifi, "No Wi-Fi", "Connect this phone first", warn = true) { openSettings(ctx, Settings.ACTION_WIFI_SETTINGS) }
        } else {
            Check(Ic.Wifi, "Wi-Fi connected", listOf("Weak signal", "Fair signal", "Good signal", "Strong signal")[phone.signal], warn = phone.signal == 0)
        }
        val pct = if (phone.battery >= 0) ", ${phone.battery}%" else ""
        if (phone.charging) Check(Ic.Plug, "Charging$pct", "Ready for a long print")
        else Check(Ic.Plug, "Not charging$pct", "Plug in for a long print", warn = true)
        when {
            !phone.unlimited -> Check(Ic.Clock, "May stop overnight", "Tap to let PlateCam keep running", warn = true) {
                openSettings(ctx, Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, forApp = true)
            }
            PlateCam.fussyPhone && !guideDone ->
                Check(Ic.Clock, "May close when locked", "${brand()} does this. Tap to fix", warn = true) { go(Screen.GUIDE) }
            else -> Check(Ic.Clock, "Allowed to run overnight", "Battery limits are off")
        }
    }
    val start: @Composable ColumnScope.() -> Unit = {
        st.error?.let { Text(it, style = Small, color = pal.bad) }
        Btn("Start camera", Kind.MAIN, Modifier.fillMaxWidth(), Ic.Play, onClick = onStart)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Ic.Lock, null, Modifier.size(24.dp), tint = pal.ok)
            Column {
                Text("Only Workbench can watch", style = Strong, color = pal.ink)
                Text(if (away) "On your Wi-Fi or Tailscale, with your password" else "On this Wi-Fi, with your password", style = Small, color = pal.mute)
            }
        }
    }

    OffPage(wide, checks, start)
}

/** Workbench turned the camera off. PlateCam still runs, so either phone can turn it on again. */
@Composable
private fun TurnedOff(st: StreamStatus, offAt: Long, wide: Boolean, onStart: () -> Unit, onStop: () -> Unit, onDim: () -> Unit) {
    val ctx = LocalContext.current
    var asking by rememberSaveable { mutableStateOf(false) }
    OffPage(wide, checks = {
        Text("Camera is off", Modifier.semantics { heading() }, style = Title, color = Color.White)
        Text(
            "Turned off from Workbench at ${clock(ctx, offAt)}. Turn it on here, or from your iPhone.",
            Modifier.padding(top = 12.dp, bottom = 32.dp), style = Body, color = FinderMute,
        )
        if (st.wifiLost) Check(Ic.Wifi, "No Wi-Fi", "Workbench can’t reach this phone", warn = true) { openSettings(ctx, Settings.ACTION_WIFI_SETTINGS) }
        else Check(Ic.Wifi, "Ready for Workbench", if (st.awayHost != null) "On Wi-Fi and Tailscale" else "On this Wi-Fi")
    }, start = {
        if (asking) {
            Text("Stop PlateCam?", Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }, style = Large, color = pal.ink)
            Text(
                "Workbench can’t turn the camera on after that" + (if (st.homeCameras.isNotEmpty()) ", or show your home cameras when you’re away" else "") + ". Only this phone can start it again.",
                style = Body, color = pal.ink,
            )
            Btn("Keep it ready", Kind.SOLID, Modifier.fillMaxWidth()) { asking = false }
            Btn("Stop anyway", Kind.OUTLINE, Modifier.fillMaxWidth(), Ic.Stop, onClick = onStop)
        } else {
            Btn("Turn on camera", Kind.MAIN, Modifier.fillMaxWidth(), Ic.Play, onClick = onStart)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Btn("Dim screen", Kind.SOLID, Modifier.weight(1f), Ic.Moon, onClick = onDim)
                Btn("Stop", Kind.OUTLINE, icon = Ic.Stop) { asking = true }
            }
        }
    })
}

@Composable
private fun OffPage(wide: Boolean, checks: @Composable ColumnScope.() -> Unit, start: @Composable ColumnScope.() -> Unit) {
    if (wide) {
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxHeight().background(Finder)) {
                Column(Modifier.verticalScroll(rememberScrollState()).statusBarsPadding().padding(16.dp), content = checks)
            }
            Column(
                Modifier.width(300.dp).fillMaxHeight().verticalScroll(rememberScrollState()).statusBarsPadding().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically), content = start,
            )
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth().background(Finder), contentAlignment = Alignment.BottomStart) {
                Column(Modifier.verticalScroll(rememberScrollState()).statusBarsPadding().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp), content = checks)
            }
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = start)
        }
    }
}

fun brand(): String = when {
    !PlateCam.fussyPhone -> "This phone"
    Build.MANUFACTURER.equals("oneplus", true) -> "OnePlus"
    else -> Build.MANUFACTURER.replaceFirstChar(Char::uppercase)
}

@Composable
private fun Check(icon: ImageVector, title: String, note: String, warn: Boolean = false, onClick: (() -> Unit)? = null) {
    val fg = if (warn) FinderWarn else Color.White
    Hairline(FinderLine)
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(icon, null, Modifier.size(24.dp), tint = fg)
        Column(Modifier.weight(1f)) {
            Text(title, style = Strong, color = fg)
            Text(note, style = Small, color = if (warn) FinderWarn else FinderMute)
        }
    }
}

// ------------------------------------------------------------------ live

@Composable
private fun Live(st: StreamStatus, wide: Boolean, onStop: () -> Unit, onDim: () -> Unit, go: (Screen) -> Unit) {
    val frame by rememberLiveFrame()
    var tool by rememberSaveable { mutableStateOf(Tool.ZOOM) }
    var asking by remember { mutableStateOf(false) }
    val problem = rememberProblem(st, go)
    val broken = st.error != null || st.problem != null
    val stop = { if (st.watched) asking = true else onStop() }

    val panel: (@Composable ColumnScope.() -> Unit)? = when {
        asking -> { { StopCheck(st, onKeep = { asking = false }, onStop = { asking = false; onStop() }) } }
        problem != null -> { { ProblemPanel(problem, stop) } }
        else -> null
    }
    val panelBg = if (!asking && problem != null) pal.badBg else pal.bg

    if (wide) {
        Row(Modifier.fillMaxSize().background(pal.bg)) {
            Box(Modifier.weight(1f).fillMaxHeight().background(Finder).statusBarsPadding().windowInsetsPadding(WindowInsets.displayCutout), contentAlignment = Alignment.Center) {
                Finder(st, frame, broken)
            }
            Column(
                Modifier
                    .width(if (panel != null) 300.dp else 176.dp)
                    .fillMaxHeight()
                    .background(panelBg)
                    .verticalScroll(rememberScrollState())
                    .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) { if (panel != null) panel() else SidePanel(st, tool, { tool = it }, stop, onDim, go) }
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.weight(1f).fillMaxWidth().background(Finder).statusBarsPadding()) {
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) { Finder(st, frame, broken) }
                Rail(st, tool.takeIf { panel == null }) { tool = it; asking = false }
            }
            if (panel != null) {
                Column(
                    Modifier.fillMaxWidth().background(panelBg).heightIn(min = 190.dp).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp), content = panel,
                )
            } else {
                ToolPanel(st, tool)
                Row(Modifier.padding(16.dp, 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Btn("Dim screen", Kind.SOLID, Modifier.weight(1f), Ic.Moon, onClick = onDim)
                    Btn("Stop", Kind.OUTLINE, icon = Ic.Stop, onClick = stop)
                }
            }
        }
    }
}

@Composable
private fun rememberLiveFrame(): State<ImageBitmap?> {
    val frame = remember { mutableStateOf<ImageBitmap?>(null) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(Unit) {
        // Only pull frames while the picture is actually on screen: no wasted decoding.
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            FrameHub.previewStarted()
            try {
                var seq = -1L
                while (isActive) {
                    val f = FrameHub.latest
                    if (f != null && f.seq != seq) {
                        seq = f.seq
                        val bmp = withContext(Dispatchers.Default) {
                            val opts = BitmapFactory.Options().apply { inSampleSize = if (maxOf(f.width, f.height) > 1280) 2 else 1 }
                            BitmapFactory.decodeByteArray(f.jpeg, 0, f.jpeg.size, opts)
                        }
                        if (bmp != null) frame.value = bmp.asImageBitmap()
                    }
                    delay(80)
                }
            } finally {
                FrameHub.previewStopped()
            }
        }
    }
    return frame
}

/** The whole picture, never cropped: what you see is what Workbench gets. */
@Composable
private fun BoxScope.Finder(st: StreamStatus, img: ImageBitmap?, problem: Boolean) {
    val scope = rememberCoroutineScope()
    var ring by remember { mutableStateOf<Offset?>(null) }
    val grow = remember { Animatable(1f) }
    Box(if (img != null) Modifier.aspectRatio(img.width.toFloat() / img.height) else Modifier.fillMaxSize()) {
        if (img != null) {
            Image(
                img, "Live picture. Tap to focus there, hold for auto focus.",
                Modifier.fillMaxSize().pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { p ->
                            StreamService.instance?.focusAt(p.x / size.width, p.y / size.height)
                            ring = p
                            scope.launch { grow.snapTo(0f); grow.animateTo(1f, tween(750)) }
                        },
                        onLongPress = { StreamService.instance?.focusAuto() },
                    )
                },
                contentScale = ContentScale.Fit,
            )
        } else {
            Text("Starting camera…", Modifier.align(Alignment.Center), style = Body, color = FinderMute)
        }
        ring?.let { p ->
            if (grow.value < 1f) Canvas(Modifier.fillMaxSize()) {
                drawCircle(Color.White.copy(alpha = 1f - grow.value * grow.value), 42.dp.toPx() * (1.4f - 0.4f * grow.value), p, style = Stroke(2.dp.toPx()))
            }
        }
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Chip {
                if (problem) Icon(Ic.Warn, null, Modifier.size(18.dp), tint = Color.White)
                else Box(Modifier.size(10.dp).clip(CircleShape).background(if (st.cameraActive) LiveDot else FinderMute))
                Text(
                    when { st.wifiLost -> "No Wi-Fi"; problem -> "No picture"; st.cameraActive -> "Live"; else -> "Asleep" },
                    style = Small.copy(fontWeight = Strong.fontWeight), color = Color.White,
                )
            }
            if (!problem && st.watched) Chip {
                Icon(Ic.Eye, null, Modifier.size(18.dp), tint = Color.White)
                Text("Workbench", style = Small.copy(fontWeight = Strong.fontWeight), color = Color.White)
            }
        }
        if (st.thermal != ThermalTier.NORMAL) {
            Chip(Modifier.align(Alignment.TopStart).padding(start = 12.dp, end = 12.dp, top = 52.dp)) {
                Text(
                    "Phone is ${st.thermal.label.lowercase()}, ${st.tempC.roundToInt()}°" +
                        if (PlateCam.config.value.thermalGuard) ". Slowed to ${st.effectiveFps} a second" else "",
                    style = Small, color = FinderWarn,
                )
            }
        }
    }
}

// ------------------------------------------------------------------ tools

private fun nextFocus(st: StreamStatus) { StreamService.instance?.run { if (st.focusLocked) focusAuto() else focusAt(0.5f, 0.5f) } }
private fun flip() = PlateCam.update { it.copy(front = !it.front) }

@Composable
private fun Rail(st: StreamStatus, tool: Tool?, onTool: (Tool) -> Unit) {
    val on = st.cameraActive
    Column(
        Modifier.width(65.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(horizontal = 3.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        RailBtn(Ic.Zoom, "Zoom", tool == Tool.ZOOM) { onTool(Tool.ZOOM) }
        RailBtn(Ic.Bright, "Bright", tool == Tool.BRIGHT) { onTool(Tool.BRIGHT) }
        RailBtn(Ic.Focus, if (st.focusLocked) "Locked" else "Focus", tool == Tool.FOCUS, lit = st.focusLocked) { onTool(Tool.FOCUS) }
        RailBtn(Ic.Lamp, if (st.torch) "Lamp on" else "Lamp", false, lit = st.torch, enabled = on && st.hasFlash) {
            StreamService.instance?.setTorch(!st.torch)
        }
        RailBtn(Ic.Flip, "Flip", false, enabled = on, onClick = ::flip)
    }
}

@Composable
private fun RailBtn(icon: ImageVector, label: String, chosen: Boolean, lit: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val fg = when { chosen -> Finder; lit -> LiveDot; else -> Color.White }
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(Corner)
            .background(if (chosen) Color.White else Finder)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { selected = chosen }
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = fg)
        Text(label, style = if (chosen) Tiny.copy(fontWeight = Strong.fontWeight) else Tiny, color = fg, textAlign = TextAlign.Center, softWrap = false)
    }
}

private fun zoomText(v: Float) = if (kotlin.math.abs(v - v.roundToInt()) < 0.05f) "${v.roundToInt()}×" else "%.1f×".format(v)
private fun signed(v: Int) = if (v > 0) "+$v" else if (v < 0) "−${-v}" else "0"

@Composable
private fun valueText(st: StreamStatus, tool: Tool) = when (tool) {
    Tool.ZOOM -> "%.1f×".format(st.zoomRatio)
    Tool.BRIGHT -> signed(st.exposure)
    Tool.FOCUS -> if (st.focusLocked) "Locked" else "Auto"
}

@Composable
private fun ToolPanel(st: StreamStatus, tool: Tool) {
    val svc = StreamService.instance
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
        Text(tool.label, Modifier.weight(1f).alignByBaseline(), style = Body, color = pal.ink)
        Text(valueText(st, tool), Modifier.alignByBaseline(), style = Large, color = pal.ink)
    }
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
        when (tool) {
            Tool.ZOOM ->
                if (st.maxZoom > st.minZoom) Ruler(
                    "Zoom", st.zoomRatio, st.minZoom, st.maxZoom, anchor = 1f, whole = false, enabled = st.cameraActive,
                    number = ::zoomText, onChange = { svc?.setZoomRatio((it * 10).roundToInt() / 10f) },
                ) else Hint("This camera can’t zoom.")
            Tool.BRIGHT ->
                if (st.exposureMax > st.exposureMin) Ruler(
                    "Brightness", st.exposure.toFloat(), st.exposureMin.toFloat(), st.exposureMax.toFloat(), anchor = 0f, whole = true,
                    enabled = st.cameraActive, number = { signed(it.roundToInt()) }, onChange = { svc?.setExposure(it.roundToInt()) },
                ) else Hint("This camera can’t change brightness.")
            Tool.FOCUS ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Hint(if (st.focusLocked) "Where you tapped" else "Tap the picture to focus there", Modifier.weight(1f))
                    if (st.focusLocked) Btn("Auto focus", Kind.OUTLINE) { svc?.focusAuto() }
                }
        }
    }
}

@Composable
private fun Hint(text: String, modifier: Modifier = Modifier.fillMaxWidth()) = Text(text, modifier, style = Small, color = pal.mute)

/** The same tools in a narrow column, for a phone standing on its side. */
@Composable
private fun SidePanel(st: StreamStatus, tool: Tool, onTool: (Tool) -> Unit, onStop: () -> Unit, onDim: () -> Unit, go: (Screen) -> Unit) {
    val svc = StreamService.instance
    val on = st.cameraActive
    val shown = if (tool == Tool.FOCUS) Tool.ZOOM else tool
    fun step(d: Int) {
        if (shown == Tool.ZOOM) svc?.setZoomRatio(((st.zoomRatio + d * 0.2f) * 10).roundToInt() / 10f)
        else svc?.setExposure(st.exposure + d)
    }
    Row(Modifier.fillMaxWidth()) {
        Text(shown.label, Modifier.weight(1f).alignByBaseline(), style = Body, color = pal.ink)
        Text(valueText(st, shown), Modifier.alignByBaseline(), style = Large, color = pal.ink)
    }
    Pair {
        IconBtn(Ic.Minus, "Less ${shown.label.lowercase()}", Modifier.weight(1f).height(48.dp), on) { step(-1) }
        IconBtn(Ic.Plus, "More ${shown.label.lowercase()}", Modifier.weight(1f).height(48.dp), on) { step(1) }
    }
    Pair {
        SideBtn(if (shown == Tool.ZOOM) "Bright" else "Zoom") { onTool(if (shown == Tool.ZOOM) Tool.BRIGHT else Tool.ZOOM) }
        SideBtn(if (st.focusLocked) "Locked" else "Focus", st.focusLocked, on) { nextFocus(st) }
    }
    Pair {
        SideBtn("Lamp", st.torch, on && st.hasFlash) { svc?.setTorch(!st.torch) }
        SideBtn("Flip", enabled = on, onClick = ::flip)
    }
    // One line when both fit, two with large text.
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        SideLink("Workbench") { go(Screen.WORKBENCH) }
        SideLink("Settings") { go(Screen.SETTINGS) }
    }
    Pair {
        Btn("Dim", Kind.SOLID, Modifier.weight(1f), onClick = onDim)
        Btn("Stop", Kind.OUTLINE, Modifier.weight(1f), onClick = onStop)
    }
}

@Composable
private fun Pair(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) =
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)

@Composable
private fun androidx.compose.foundation.layout.RowScope.SideBtn(label: String, lit: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) = Box(
    Modifier
        .weight(1f)
        .alpha(if (enabled) 1f else 0.45f)
        .heightIn(min = 48.dp)
        .clip(Corner)
        .background(if (lit) pal.solid else pal.field)
        .border(1.dp, if (lit) pal.solid else pal.field, Corner)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .semantics { selected = lit },
    contentAlignment = Alignment.Center,
) { Text(label, style = Small, color = if (lit) pal.onSolid else pal.ink) }

@Composable
private fun SideLink(label: String, onClick: () -> Unit) = Box(
    Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 2.dp), contentAlignment = Alignment.Center,
) { Text(label, style = Tiny.copy(textDecoration = TextDecoration.Underline), color = pal.ink) }

// ------------------------------------------------------------------ panels that replace the tools

@Composable
private fun ColumnScope.StopCheck(st: StreamStatus, onKeep: () -> Unit, onStop: () -> Unit) {
    Text(
        if (st.watched) "Workbench is watching" else "Workbench has stopped watching",
        Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }, style = Large, color = pal.ink,
    )
    Text(when {
        st.homeCameras.isNotEmpty() -> "Stopping ends its video, and your home cameras when you’re away. Only this phone can start it again."
        st.watched -> "Stopping ends its video. Only this phone can start the camera again."
        else -> "Only this phone can start the camera again."
    }, style = Body, color = pal.ink)
    Spacer(Modifier.height(4.dp))
    Btn("Keep streaming", Kind.SOLID, Modifier.fillMaxWidth(), onClick = onKeep)
    Btn("Stop anyway", Kind.OUTLINE, Modifier.fillMaxWidth(), Ic.Stop, onClick = onStop)
}

private class Problem(val title: String, val text: String, val action: String, val onAction: () -> Unit, val second: String = "Stop", val onSecond: (() -> Unit)? = null)

@Composable
private fun rememberProblem(st: StreamStatus, go: (Screen) -> Unit): Problem? {
    val ctx = LocalContext.current
    val killedAt by PlateCam.killedAt.collectAsStateWithLifecycle()
    val err = st.error
    val lost = st.problem
    return when {
        err != null ->
            Problem("The camera didn’t start", err, "Try again", { StreamService.instance?.retryCamera() })
        lost != null && st.wifiLost ->
            Problem(
                "Workbench lost the picture",
                "The Wi-Fi dropped at ${clock(ctx, st.problemAt)}. The video comes back by itself when it’s on again.",
                "Open Wi-Fi settings", { openSettings(ctx, Settings.ACTION_WIFI_SETTINGS) },
            )
        lost != null ->
            Problem("Workbench lost the picture", "$lost PlateCam keeps trying.", "Try again", { StreamService.instance?.retryCamera() })
        killedAt > 0L ->
            Problem(
                "${brand()} closed PlateCam",
                "It happened at ${clock(ctx, killedAt)}, while PlateCam was in the background. The camera is on again now.",
                "Stop this happening", { go(Screen.GUIDE) }, "Not now", { PlateCam.setKillSeen() },
            )
        else -> null
    }
}

@Composable
private fun ColumnScope.ProblemPanel(p: Problem, onStop: () -> Unit) {
    Text(p.title, Modifier.semantics { heading(); liveRegion = LiveRegionMode.Assertive }, style = Large, color = pal.bad)
    Text(p.text, style = Small, color = pal.ink)
    Spacer(Modifier.height(4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Btn(p.action, Kind.SOLID, Modifier.weight(1f), onClick = p.onAction)
        Btn(p.second, Kind.OUTLINE, onClick = p.onSecond ?: onStop)
    }
}
