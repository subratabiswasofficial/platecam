package com.platecam.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VpnLock
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke as DrawStroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.platecam.Endpoint
import com.platecam.FrameHub
import com.platecam.LinkKind
import com.platecam.NetUtils
import com.platecam.Orientation
import com.platecam.PlateCam
import com.platecam.Resolution
import com.platecam.StreamConfig
import com.platecam.StreamService
import com.platecam.StreamStatus
import com.platecam.ThermalTier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun PlateCamScreen(onStart: () -> Unit, onStop: () -> Unit, onDim: () -> Unit) {
    val cfg by PlateCam.config.collectAsStateWithLifecycle()
    val st by PlateCam.status.collectAsStateWithLifecycle()
    val endpoints by rememberEndpoints()

    Box(
        Modifier
            .fillMaxSize()
            .drawBehind {
                drawRect(Ink)
                drawCircle(
                    Brush.radialGradient(
                        listOf(Ember.copy(alpha = 0.20f), Color.Transparent),
                        center = Offset(size.width * 0.1f, 0f), radius = size.width * 1.1f,
                    ),
                    radius = size.width * 1.1f, center = Offset(size.width * 0.1f, 0f),
                )
                drawCircle(
                    Brush.radialGradient(
                        listOf(Mint.copy(alpha = 0.06f), Color.Transparent),
                        center = Offset(size.width, size.height), radius = size.width,
                    ),
                    radius = size.width, center = Offset(size.width, size.height),
                )
            },
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier
                .widthIn(max = 640.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Spacer(Modifier.height(6.dp))
            Header(st)
            PreviewCard(st)
            StartStopButton(st.running, onStart, onStop)
            st.error?.let { ErrorBanner(it) }
            AnimatedVisibility(st.running && st.thermal != ThermalTier.NORMAL) { ThermalBanner(st, cfg) }
            AccessCard(endpoints, if (st.running && st.port > 0) st.port else cfg.port, st.running)
            ControlsCard(st, cfg, onDim)
            SettingsCard(cfg)
            HealthCard(st)
            BatteryOptimizationCard()
            Text(
                "PlateCam · MJPEG over HTTP · no login needed",
                style = MaterialTheme.typography.bodySmall, color = TextDim,
                modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(18.dp))
        }
    }
}

// ------------------------------------------------------------------ header

@Composable
private fun Header(st: StreamStatus) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(15.dp))
                .background(Brush.linearGradient(listOf(EmberSoft, Ember, EmberDeep))),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Videocam, null, tint = Color.Black, modifier = Modifier.size(26.dp)) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("PlateCam", style = MaterialTheme.typography.headlineSmall, color = TextHi)
            Text("Print-bed live camera", style = MaterialTheme.typography.bodySmall, color = TextLo)
        }
        when {
            st.running && st.cameraActive -> StatusPill("LIVE", Rose, pulsing = true)
            st.running -> StatusPill("STANDBY", Amber, pulsing = false)
            else -> StatusPill("OFFLINE", TextLo, pulsing = false)
        }
    }
}

// ------------------------------------------------------------------ preview

@Composable
private fun rememberLiveFrame(running: Boolean): State<ImageBitmap?> {
    val frame = remember { mutableStateOf<ImageBitmap?>(null) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(running) {
        if (!running) { frame.value = null; return@LaunchedEffect }
        // Only pull frames while the app is actually visible: no wasted decoding.
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            FrameHub.previewStarted()
            try {
                var seq = -1L
                while (isActive) {
                    val f = FrameHub.latest
                    if (f != null && f.seq != seq) {
                        seq = f.seq
                        val bmp = withContext(Dispatchers.Default) {
                            val opts = BitmapFactory.Options().apply {
                                inSampleSize = if (f.width > 1280) 2 else 1
                            }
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

@Composable
private fun PreviewCard(st: StreamStatus) {
    val frame by rememberLiveFrame(st.running)
    val shape = RoundedCornerShape(26.dp)
    val aspect = if (st.width > 0 && st.height > 0) (st.width.toFloat() / st.height).coerceIn(0.8f, 1.9f) else 16f / 9f
    val scope = rememberCoroutineScope()
    var ring by remember { mutableStateOf<Offset?>(null) }
    val ringAnim = remember { Animatable(1f) }

    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(aspect)
            .clip(shape)
            .background(Color.Black)
            .border(1.dp, Stroke, shape),
    ) {
        val img = frame
        if (img != null) {
            Image(
                bitmap = img,
                contentDescription = "Live camera",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(img.width, img.height) {
                        detectTapGestures(
                            onTap = { p ->
                                // Map the tap into the letterboxed image area.
                                val bw = size.width.toFloat(); val bh = size.height.toFloat()
                                val ia = img.width.toFloat() / img.height
                                val (cw, ch) = if (bw / bh > ia) bh * ia to bh else bw to bw / ia
                                val ox = (bw - cw) / 2; val oy = (bh - ch) / 2
                                val nx = (p.x - ox) / cw; val ny = (p.y - oy) / ch
                                if (nx in 0f..1f && ny in 0f..1f) {
                                    StreamService.instance?.focusAt(nx, ny)
                                    ring = p
                                    scope.launch { ringAnim.snapTo(0f); ringAnim.animateTo(1f, tween(750)) }
                                }
                            },
                            onLongPress = { StreamService.instance?.focusAuto() },
                        )
                    },
            )
        } else {
            IdlePlaceholder(st)
        }

        CornerBrackets(Modifier.fillMaxSize().padding(10.dp), if (st.running && st.cameraActive) Ember else Stroke)

        ring?.let { p ->
            val t = ringAnim.value
            if (t < 1f) {
                Canvas(Modifier.fillMaxSize()) {
                    val r = 42.dp.toPx() * (1.4f - 0.4f * t)
                    val a = if (t < 0.7f) 1f else (1f - t) / 0.3f
                    drawCircle(Ember.copy(alpha = a), r, p, style = DrawStroke(2.dp.toPx()))
                    drawCircle(Ember.copy(alpha = a), 3.dp.toPx(), p)
                }
            }
        }

        if (st.running) {
            OverlayChip(Modifier.align(Alignment.TopStart).padding(14.dp)) {
                PulseDot(if (st.cameraActive) Rose else Amber, pulsing = st.cameraActive)
                Text(if (st.cameraActive) "LIVE" else "ASLEEP", style = MaterialTheme.typography.labelSmall, color = TextHi)
            }
            OverlayChip(Modifier.align(Alignment.TopEnd).padding(14.dp)) {
                Icon(Icons.Rounded.Visibility, null, tint = TextHi, modifier = Modifier.size(14.dp))
                Text("${st.clients}", style = MaterialTheme.typography.labelMedium, color = TextHi, fontFamily = Mono)
            }
            if (st.width > 0) {
                OverlayChip(Modifier.align(Alignment.BottomStart).padding(14.dp)) {
                    Text(
                        "%.1f fps · %d×%d".format(st.fps, st.width, st.height),
                        style = MaterialTheme.typography.labelMedium, color = TextHi, fontFamily = Mono,
                    )
                }
            }
            if (st.focusLocked) {
                OverlayChip(Modifier.align(Alignment.BottomEnd).padding(14.dp)) {
                    Text("AF-L", style = MaterialTheme.typography.labelMedium, color = Ember, fontFamily = Mono)
                }
            }
        }
    }
    if (st.running && frame != null) {
        Text(
            "Tap to focus and lock · long-press to return to auto focus",
            style = MaterialTheme.typography.bodySmall, color = TextDim,
            modifier = Modifier.fillMaxWidth().padding(top = 0.dp), textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun IdlePlaceholder(st: StreamStatus) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val step = 28.dp.toPx()
            var x = step
            while (x < size.width) { drawLine(Color.White.copy(alpha = 0.035f), Offset(x, 0f), Offset(x, size.height)); x += step }
            var y = step
            while (y < size.height) { drawLine(Color.White.copy(alpha = 0.035f), Offset(0f, y), Offset(size.width, y)); y += step }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(64.dp).clip(CircleShape).background(Surface2),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (st.running) Icons.Rounded.Bedtime else Icons.Rounded.Videocam,
                    null, tint = if (st.running) Amber else TextLo, modifier = Modifier.size(30.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                when {
                    st.running && !st.cameraActive -> "Camera asleep, wakes when someone watches"
                    st.running -> "Starting camera…"
                    else -> "Camera is off"
                },
                style = MaterialTheme.typography.titleMedium, color = TextHi,
            )
            Text(
                if (st.running) "Viewers wake it in about a second" else "Tap Start to begin streaming",
                style = MaterialTheme.typography.bodySmall, color = TextLo,
            )
        }
    }
}

@Composable
private fun CornerBrackets(modifier: Modifier, color: Color) {
    val c by animateColorAsState(color, label = "brackets")
    Canvas(modifier) {
        val l = 22.dp.toPx(); val w = 2.5.dp.toPx(); val r = size
        fun corner(o: Offset, dx: Float, dy: Float) {
            drawLine(c, o, Offset(o.x + dx * l, o.y), w, StrokeCap.Round)
            drawLine(c, o, Offset(o.x, o.y + dy * l), w, StrokeCap.Round)
        }
        corner(Offset(0f, 0f), 1f, 1f)
        corner(Offset(r.width, 0f), -1f, 1f)
        corner(Offset(0f, r.height), 1f, -1f)
        corner(Offset(r.width, r.height), -1f, -1f)
    }
}

// ------------------------------------------------------------------ start / stop

@Composable
private fun StartStopButton(running: Boolean, onStart: () -> Unit, onStop: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    val bg = if (running) Brush.linearGradient(listOf(Surface2, Surface2)) else Brush.linearGradient(listOf(EmberSoft, Ember, EmberDeep))
    val border by animateColorAsState(if (running) Rose.copy(alpha = 0.6f) else Color.Transparent, label = "b")
    Row(
        Modifier
            .fillMaxWidth()
            .height(62.dp)
            .clip(shape)
            .background(bg)
            .border(1.5.dp, border, shape)
            .clickable { if (running) onStop() else onStart() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(
            if (running) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, null,
            tint = if (running) Rose else Color.Black, modifier = Modifier.size(26.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            if (running) "Stop streaming" else "Start streaming",
            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
            color = if (running) Rose else Color.Black,
        )
    }
}

@Composable
private fun ErrorBanner(msg: String) {
    Banner(Icons.Rounded.Warning, Rose, "Something needs attention", msg)
}

@Composable
private fun ThermalBanner(st: StreamStatus, cfg: StreamConfig) {
    val color = when (st.thermal) { ThermalTier.WARM -> Amber; else -> Rose }
    val body = if (cfg.thermalGuard)
        "Phone is ${st.thermal.label.lowercase()} (%.1f °C). Throttled to %d fps · %s · Q%d to protect the battery. Full quality returns once it cools."
            .format(st.tempC, st.effectiveFps, st.effectiveResolution, st.effectiveQuality)
    else "Phone is ${st.thermal.label.lowercase()} (%.1f °C). Thermal protection is off.".format(st.tempC)
    Banner(Icons.Rounded.Thermostat, color, "Thermal protection", body)
}

@Composable
private fun Banner(icon: ImageVector, color: Color, title: String, body: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(color.copy(alpha = 0.10f))
            .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
            .padding(14.dp),
    ) {
        Icon(icon, null, tint = color, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium, color = color)
            Text(body, style = MaterialTheme.typography.bodySmall, color = TextHi)
        }
    }
}

// ------------------------------------------------------------------ access

@Composable
private fun rememberEndpoints(): State<List<Endpoint>> {
    val s = remember { mutableStateOf(NetUtils.endpoints()) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(Unit) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                s.value = withContext(Dispatchers.IO) { NetUtils.endpoints() }
                delay(4_000)
            }
        }
    }
    return s
}

@Composable
private fun AccessCard(endpoints: List<Endpoint>, port: Int, running: Boolean) {
    val ctx = LocalContext.current
    val ts = endpoints.filter { it.kind == LinkKind.TAILSCALE }
    val lan = endpoints.filter { it.kind == LinkKind.LAN }
    GlassCard(title = "Watch from any device") {
        if (ts.isEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Surface2)
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconBadge(Icons.Rounded.VpnLock, TextLo)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Tailscale not connected", style = MaterialTheme.typography.titleMedium, color = TextHi)
                    Text("Open the Tailscale app and connect to watch from anywhere.", style = MaterialTheme.typography.bodySmall, color = TextLo)
                }
            }
        }
        ts.forEach { EndpointRow(Icons.Rounded.VpnLock, "Tailscale · anywhere", it.url(port), Mint, running, ctx) }
        lan.forEach { EndpointRow(Icons.Rounded.Wifi, "Wi-Fi · same network", it.url(port), Sky, running, ctx) }
        if (lan.isEmpty() && ts.isEmpty()) {
            Text("No network found. Connect the phone to Wi-Fi.", style = MaterialTheme.typography.bodyMedium, color = Amber)
        }
        Text(
            "Stream /stream  ·  Snapshot /snapshot.jpg\nOctoPrint, Mainsail, Fluidd: /?action=stream and /?action=snapshot",
            style = MaterialTheme.typography.bodySmall, color = TextDim,
        )
    }
}

@Composable
private fun IconBadge(icon: ImageVector, color: Color) {
    Box(
        Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(color.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = color, modifier = Modifier.size(20.dp)) }
}

@Composable
private fun EndpointRow(icon: ImageVector, label: String, url: String, color: Color, running: Boolean, ctx: Context) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Surface2)
            .border(1.dp, color.copy(alpha = if (running) 0.35f else 0.1f), RoundedCornerShape(16.dp))
            .clickable { copy(ctx, url) }
            .padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBadge(icon, color)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = color)
            Text(
                url.removePrefix("http://"), style = MaterialTheme.typography.titleMedium, color = TextHi,
                fontFamily = Mono, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = { copy(ctx, url) }, modifier = Modifier.size(40.dp)) { Icon(Icons.Rounded.ContentCopy, "Copy", tint = TextLo) }
        IconButton(onClick = {
            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        }, enabled = running, modifier = Modifier.size(40.dp)) {
            Icon(Icons.AutoMirrored.Rounded.OpenInNew, "Open", tint = if (running) TextLo else TextDim)
        }
    }
}

private fun copy(ctx: Context, text: String) {
    ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("PlateCam URL", text))
    Toast.makeText(ctx, "Copied $text", Toast.LENGTH_SHORT).show()
}

// ------------------------------------------------------------------ controls

@Composable
private fun ControlsCard(st: StreamStatus, cfg: StreamConfig, onDim: () -> Unit) {
    val live = st.running && st.cameraActive
    val svc = StreamService.instance
    GlassCard(title = "Camera") {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            QuickToggle(
                if (st.torch) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff, "Light", st.torch,
                enabled = live && st.hasFlash, onClick = { svc?.setTorch(!st.torch) }, modifier = Modifier.weight(1f),
            )
            QuickToggle(
                Icons.Rounded.Cameraswitch, if (cfg.front) "Front" else "Back", false,
                enabled = true, onClick = { PlateCam.update { it.copy(front = !it.front) } }, modifier = Modifier.weight(1f),
            )
            QuickToggle(
                Icons.Rounded.CenterFocusStrong, if (st.focusLocked) "AF lock" else "Auto AF", st.focusLocked,
                enabled = live, onClick = { if (st.focusLocked) svc?.focusAuto() else svc?.focusAt(0.5f, 0.5f) },
                modifier = Modifier.weight(1f),
            )
            QuickToggle(
                Icons.Rounded.DarkMode, "Dim", false, enabled = st.running, onClick = onDim,
                modifier = Modifier.weight(1f), activeColor = Sky,
            )
        }

        var zoom by remember { mutableFloatStateOf(st.linearZoom) }
        LaunchedEffect(st.linearZoom) { zoom = st.linearZoom }
        val ratio = st.minZoom + (st.maxZoom - st.minZoom) * zoom
        LabeledRow("Zoom", "%.1f×".format(ratio)) {
            Slider(
                value = zoom, onValueChange = { zoom = it; svc?.setLinearZoom(it) },
                enabled = live && st.maxZoom > st.minZoom, colors = sliderColors(),
            )
        }

        if (st.exposureMax > st.exposureMin) {
            var ev by remember { mutableFloatStateOf(st.exposure.toFloat()) }
            LaunchedEffect(st.exposure) { ev = st.exposure.toFloat() }
            LabeledRow("Exposure", (if (ev > 0) "+" else "") + ev.toInt()) {
                Slider(
                    value = ev,
                    onValueChange = { ev = it; svc?.setExposure(it.toInt()) },
                    valueRange = st.exposureMin.toFloat()..st.exposureMax.toFloat(),
                    steps = (st.exposureMax - st.exposureMin - 1).coerceAtLeast(0),
                    enabled = live, colors = sliderColors(),
                )
            }
        }
    }
}

@Composable
private fun sliderColors() = SliderDefaults.colors(
    thumbColor = Ember,
    activeTrackColor = Ember,
    inactiveTrackColor = Surface2,
    activeTickColor = Color.Transparent,
    inactiveTickColor = Color.Transparent,
)

// ------------------------------------------------------------------ settings

@Composable
private fun SettingsCard(cfg: StreamConfig) {
    GlassCard(title = "Stream quality") {
        LabeledRow("Resolution", "${cfg.resolution.width}×${cfg.resolution.height}") {
            Segmented(Resolution.entries, cfg.resolution, { it.label }, { r -> PlateCam.update { it.copy(resolution = r) } })
        }
        LabeledRow("Frame rate", "${cfg.fps} fps") {
            Segmented(listOf(5, 10, 15, 24, 30), cfg.fps, { "$it" }, { f -> PlateCam.update { it.copy(fps = f) } })
        }
        var q by remember { mutableFloatStateOf(cfg.quality.toFloat()) }
        LaunchedEffect(cfg.quality) { q = cfg.quality.toFloat() }
        LabeledRow("JPEG quality", "${q.toInt()}") {
            Slider(
                value = q, onValueChange = { q = it },
                onValueChangeFinished = { PlateCam.update { it.copy(quality = q.toInt()) } },
                valueRange = 30f..95f, colors = sliderColors(),
            )
        }
        LabeledRow("Orientation", cfg.orientation.label) {
            Segmented(Orientation.entries, cfg.orientation, { it.label }, { o -> PlateCam.update { it.copy(orientation = o) } })
        }
        SwitchRow("Timestamp", "Burn date and time into every frame", cfg.timestamp) { v -> PlateCam.update { it.copy(timestamp = v) } }
        SwitchRow(
            "Thermal protection",
            "Lower fps and quality when the phone gets hot. Recommended while charging.",
            cfg.thermalGuard,
        ) { v -> PlateCam.update { it.copy(thermalGuard = v) } }
        SwitchRow(
            "Camera standby",
            "Turn the sensor off after 45 s with no viewers. Wakes in about 1 s.",
            cfg.standby,
        ) { v -> PlateCam.update { it.copy(standby = v) } }
        PortField(cfg.port)
    }
}

@Composable
private fun PortField(port: Int) {
    val ctx = LocalContext.current
    var text by remember(port) { mutableStateOf(port.toString()) }
    fun commit() {
        val p = text.toIntOrNull()
        if (p != null && p in 1024..65535) {
            if (p != port) PlateCam.update { it.copy(port = p) }
        } else {
            Toast.makeText(ctx, "Port must be 1024–65535", Toast.LENGTH_SHORT).show()
            text = port.toString()
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Port", style = MaterialTheme.typography.titleMedium, color = TextHi)
            Text("HTTP port on this phone", style = MaterialTheme.typography.bodySmall, color = TextLo)
        }
        OutlinedTextField(
            value = text,
            onValueChange = { v -> text = v.filter(Char::isDigit).take(5) },
            singleLine = true,
            modifier = Modifier.width(110.dp),
            textStyle = MaterialTheme.typography.titleMedium.copy(fontFamily = Mono, color = TextHi),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { commit() }),
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Ember, unfocusedBorderColor = Stroke, cursorColor = Ember,
            ),
        )
    }
}

// ------------------------------------------------------------------ health

@Composable
private fun HealthCard(st: StreamStatus) {
    val tempColor = when (st.thermal) {
        ThermalTier.NORMAL -> Mint; ThermalTier.WARM -> Amber; else -> Rose
    }
    GlassCard(title = "Device health") {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile(
                if (st.charging) Icons.Rounded.BatteryChargingFull else Icons.Rounded.BatteryStd, "Battery",
                if (st.battery >= 0) "${st.battery}%" else "—",
                if (!st.running) "Idle" else if (st.charging) "Charging" else "On battery",
                if (st.charging) Mint else Amber, Modifier.weight(1f),
            )
            StatTile(
                Icons.Rounded.Thermostat, "Temperature",
                if (st.tempC > 0) "%.1f°".format(st.tempC) else "—",
                if (st.running) st.thermal.label else "Idle", tempColor, Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile(Icons.Rounded.Timer, "Uptime", uptime(st), if (st.running) "Since start" else "Not running", Sky, Modifier.weight(1f))
            StatTile(
                Icons.Rounded.Speed, "Upload",
                if (st.kbps >= 1000) "%.1f Mb/s".format(st.kbps / 1000) else "${st.kbps.toInt()} kb/s",
                "${st.clients} viewer${if (st.clients == 1) "" else "s"}", Ember, Modifier.weight(1f),
            )
        }
        if (st.charging && st.battery >= 80) {
            Text(
                "Tip: for 24/7 use, turn on your phone's battery protection (charge limit around 80%). It greatly extends battery life.",
                style = MaterialTheme.typography.bodySmall, color = TextLo,
            )
        }
    }
}

private fun uptime(st: StreamStatus): String {
    if (!st.running || st.startedAt == 0L) return "—"
    val s = (System.currentTimeMillis() - st.startedAt) / 1000
    return "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60)
}

// ------------------------------------------------------------------ battery optimisation

@Composable
private fun BatteryOptimizationCard() {
    val ctx = LocalContext.current
    var ignoring by remember { mutableStateOf(isIgnoringOptimizations(ctx)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { ignoring = isIgnoringOptimizations(ctx) }
    if (ignoring) return
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Amber.copy(alpha = 0.10f))
            .border(1.dp, Amber.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
            .padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.BatteryChargingFull, null, tint = Amber)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("Keep running in the background", style = MaterialTheme.typography.titleMedium, color = Amber)
            Text("Let PlateCam ignore battery optimization so the system never pauses the stream.", style = MaterialTheme.typography.bodySmall, color = TextHi)
        }
        TextButton(onClick = {
            runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
                )
            }
        }) { Text("Allow", color = Amber, fontWeight = FontWeight.Bold) }
    }
}

private fun isIgnoringOptimizations(ctx: Context): Boolean =
    ctx.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) == true

// ------------------------------------------------------------------ dim overlay

@Composable
fun DimOverlay(onExit: () -> Unit) {
    val st by PlateCam.status.collectAsStateWithLifecycle()
    var shift by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(Unit) {
        // Drift the text slowly so nothing burns into an OLED panel.
        while (isActive) {
            delay(30_000)
            shift = Offset((-40..40).random().toFloat(), (-120..120).random().toFloat())
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { onExit() }) },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.offset(shift.x.dp, shift.y.dp).alpha(0.55f),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PulseDot(if (st.cameraActive) Rose.copy(alpha = 0.6f) else Amber.copy(alpha = 0.5f), pulsing = st.cameraActive)
                Spacer(Modifier.width(8.dp))
                Text(
                    if (st.cameraActive) "LIVE · ${st.clients} watching" else "STANDBY",
                    color = TextDim, style = MaterialTheme.typography.labelSmall,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text("Double-tap to wake", color = Color(0xFF2A2E37), style = MaterialTheme.typography.bodySmall)
        }
    }
}

