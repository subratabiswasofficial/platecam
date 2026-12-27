package com.platecam.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.platecam.PlateCam
import com.platecam.HomeCameraStatus
import com.platecam.Login
import com.platecam.Qr
import com.platecam.StreamStatus
import kotlinx.coroutines.delay
import kotlin.math.floor

@Composable
fun WorkbenchScreen(onStart: () -> Unit, go: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val st by PlateCam.status.collectAsStateWithLifecycle()
    val login by PlateCam.login.collectAsStateWithLifecycle()
    val linked by PlateCam.linked.collectAsStateWithLifecycle()
    val phone by rememberPhone()
    val away by PlateCam.away.collectAsStateWithLifecycle()
    val sendHome by PlateCam.sendHome.collectAsStateWithLifecycle()
    val offAt by PlateCam.offAt.collectAsStateWithLifecycle()
    var asked by rememberSaveable { mutableStateOf(false) }
    // Just switched on, so Workbench still has the address that only works at home.
    var newAddress by rememberSaveable { mutableStateOf(false) }
    // Once Workbench has connected, the code has done its job.
    LaunchedEffect(linked, st.watchedSince) { if (linked && st.watched) asked = false }
    LaunchedEffect(newAddress, st.awayHost) { if (newAddress && st.awayHost != null) { newAddress = false; asked = true } }

    Page("Workbench") {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val host = st.host
            when {
                !st.active -> {
                    Text("The camera is off. Start it first, so Workbench can find this phone.", style = Body, color = pal.ink)
                    Btn("Start camera", Kind.MAIN, Modifier.fillMaxWidth(), Ic.Play, onClick = onStart)
                }
                st.wifiLost -> {
                    Text("No Wi-Fi. Connect this phone to the same Wi-Fi as your iPhone.", style = Body, color = pal.bad)
                    Btn("Open Wi-Fi settings", Kind.SOLID, Modifier.fillMaxWidth()) { openSettings(ctx, Settings.ACTION_WIFI_SETTINGS) }
                }
                host == null -> Text(st.problem ?: "Getting ready…", style = Body, color = if (st.problem != null) pal.bad else pal.mute)
                else -> {
                    if (offAt > 0L) {
                        Column {
                            Text("Camera is off", style = Strong, color = pal.ink)
                            Text("Turned off from Workbench at ${clock(ctx, offAt)}", style = Small, color = pal.mute)
                        }
                        Btn("Turn on camera", Kind.MAIN, Modifier.fillMaxWidth(), Ic.Play, onClick = onStart)
                    } else if (linked) Watching(st)
                    if (linked && !asked) Btn("Show code", Kind.OUTLINE, Modifier.fillMaxWidth()) { asked = true }
                    else {
                        val afar = st.awayHost
                        if (afar != null) Connect(login, afar, st.awayPort, away = true) else Connect(login, host, st.port, away = false)
                    }
                }
            }
            Column {
                Away(away, st) { on ->
                    newAddress = on
                    if (!on) asked = false
                    PlateCam.setAway(on)
                }
                if (away) SendHome(sendHome, st)
            }
            Btn("Change login", Kind.OUTLINE, Modifier.fillMaxWidth()) { go(Screen.LOGIN) }
            if (linked && !asked && host != null) Text(
                "Only Workbench can watch and control this camera, on ${if (away) "your Wi-Fi or Tailscale" else "this Wi-Fi"}. A new login disconnects it until you scan again.",
                style = Small, color = pal.mute,
            )
        }
        NotificationsOff(phone)
    }
}

@Composable
private fun Watching(st: StreamStatus) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(st.watchedSince) { while (true) { now = System.currentTimeMillis(); delay(10_000) } }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Ic.Eye, null, Modifier.size(24.dp), tint = if (st.watched) pal.ok else pal.mute)
        Column {
            Text(if (st.watched) "Workbench is watching" else "Workbench isn’t watching", style = Strong, color = pal.ink)
            Text(
                if (st.watched) "For ${duration(now - st.watchedSince)}" else "Open 3D Printer on your iPhone to watch",
                style = Small, color = pal.mute,
            )
        }
    }
}

/** Watching through Tailscale. PlateCam can't switch Tailscale on itself, so it says when that is needed. */
@Composable
private fun Away(on: Boolean, st: StreamStatus, onChange: (Boolean) -> Unit) = Column {
    val ctx = LocalContext.current
    val missing = on && st.host != null && st.awayHost == null
    SwitchRow(
        "Watch away from home",
        if (missing) "Tailscale is off on this phone" else "Through Tailscale, with your password",
        on, noteColor = if (missing) pal.bad else pal.mute, onChange = onChange,
    )
    if (missing) {
        val app = remember { ctx.packageManager.getLaunchIntentForPackage(TAILSCALE) }
        Btn(if (app != null) "Open Tailscale" else "Get Tailscale", Kind.OUTLINE, Modifier.fillMaxWidth()) {
            runCatching { ctx.startActivity(app ?: Intent(Intent.ACTION_VIEW, "https://play.google.com/store/apps/details?id=$TAILSCALE".toUri())) }
        }
    }
}

/** Which ESP32 cameras Workbench may see through this phone. It adds and removes them itself. */
@Composable
private fun SendHome(on: Boolean, st: StreamStatus) = Column {
    val cameras by PlateCam.homeCameras.collectAsStateWithLifecycle()
    SwitchRow("Send home cameras", "To Workbench while you’re away", on, onChange = PlateCam::setSendHome)
    when {
        !on -> Unit
        cameras.isEmpty() -> Text("None yet. In Workbench, open a home camera and turn on Watch away from home.", style = Small, color = pal.mute)
        st.homeCameras.isNotEmpty() -> Column(Modifier.fillMaxWidth().clip(Corner).background(pal.field).padding(horizontal = 12.dp)) {
            st.homeCameras.forEachIndexed { i, camera ->
                if (i > 0) Hairline()
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(camera.name, Modifier.weight(1f), style = Strong, color = pal.ink)
                    val (note, color) = when (camera.state) {
                        HomeCameraStatus.State.CHECKING -> "Checking…" to pal.mute
                        HomeCameraStatus.State.READY -> "Ready" to pal.mute
                        HomeCameraStatus.State.WATCHED -> "Workbench is watching" to pal.ok
                        HomeCameraStatus.State.LOST -> "Can’t reach it" to pal.bad
                    }
                    Text(note, style = Small, color = color, textAlign = TextAlign.End)
                }
            }
        }
    }
}

private const val TAILSCALE = "com.tailscale.ipn"

/** Everything the iPhone needs, as a code to scan and as words to type. */
@Composable
private fun ColumnScope.Connect(login: Login, host: String, port: Int, away: Boolean) {
    Text(
        "On your iPhone, open Workbench, then 3D Printer, and scan this code." +
            if (away) " It works at home and away if both phones have Tailscale on." else "",
        style = Body, color = pal.ink,
    )
    val code = remember(login, host, port) { Qr.of(login.link(host, port)) }
    if (code != null) Canvas(
        // Always dark on white: many scanners can't read the reverse.
        Modifier.align(Alignment.CenterHorizontally).size(232.dp).clip(Corner).background(Color.White).semantics { contentDescription = "Code for Workbench to scan" },
    ) {
        val cell = floor(size.width / (code.size + 8))
        val edge = (size.width - cell * code.size) / 2
        for (y in 0 until code.size) for (x in 0 until code.size) {
            if (code[x, y]) drawRect(Color.Black, Offset(edge + x * cell, edge + y * cell), Size(cell, cell))
        }
    }
    var shown by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(Corner).background(pal.field).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text("Or type it in", Modifier.padding(vertical = 4.dp).semantics { heading() }, style = Strong, color = pal.ink)
        Line("Address", "$host:$port")
        Line("Username", login.user)
        Line("Password", if (shown) login.pass else "••••••••") {
            Box(
                Modifier.heightIn(min = 48.dp).clickable(role = Role.Button) { shown = !shown }.padding(start = 12.dp),
                contentAlignment = Alignment.Center,
            ) { Text(if (shown) "Hide" else "Show", style = Strong.copy(textDecoration = TextDecoration.Underline), color = pal.ink) }
        }
    }
}

@Composable
private fun Line(label: String, value: String, more: @Composable () -> Unit = {}) =
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.padding(end = 12.dp), style = Body, color = pal.mute)
        Text(value, Modifier.weight(1f), style = Strong.copy(fontFamily = Mono), color = pal.ink, textAlign = TextAlign.End)
        more()
    }

/** Without notifications PlateCam can't say that the video stopped. */
@Composable
fun NotificationsOff(phone: Phone) {
    if (phone.notifications) return
    val ctx = LocalContext.current
    Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text("Notifications are off", style = Body, color = pal.bad)
            Text("PlateCam can’t tell you when the video stops", style = Small, color = pal.mute)
        }
        Btn("Turn on", Kind.OUTLINE) { openSettings(ctx, Settings.ACTION_APP_NOTIFICATION_SETTINGS) }
    }
}

// ------------------------------------------------------------------ login

@Composable
fun LoginScreen(onDone: () -> Unit) {
    val user = rememberTextFieldState(PlateCam.login.value.user)
    val pass = rememberTextFieldState(PlateCam.login.value.pass)
    var shown by rememberSaveable { mutableStateOf(false) }
    val valid = Login.isValid(user.text.toString()) && Login.isValid(pass.text.toString())
    val focus = LocalFocusManager.current

    Page("Workbench login") {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Letters and numbers only.", style = Body, color = pal.mute)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Username", style = Small.copy(fontWeight = Strong.fontWeight), color = pal.ink)
                Field(user, "Username", LoginChars, KeyboardType.Password, ImeAction.Next)
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Password", style = Small.copy(fontWeight = Strong.fontWeight), color = pal.ink)
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).border(1.5.dp, pal.line, Corner),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicSecureTextField(
                        pass,
                        Modifier.weight(1f).padding(horizontal = 12.dp).semantics { contentDescription = "Password" },
                        inputTransformation = LoginChars,
                        textStyle = Body.copy(fontFamily = Mono, color = pal.ink),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        onKeyboardAction = { focus.clearFocus() },
                        cursorBrush = SolidColor(pal.ink),
                        textObfuscationMode = if (shown) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
                    )
                    Box(
                        Modifier.heightIn(min = 49.dp).clickable(role = Role.Button) { shown = !shown }.padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text(if (shown) "Hide" else "Show", style = Strong, color = pal.ink) }
                }
            }
            Text("Saving disconnects Workbench. Scan the new code to connect it again.", style = Small, color = pal.mute)
            Btn("Save login", Kind.MAIN, Modifier.fillMaxWidth(), enabled = valid) {
                focus.clearFocus()
                val new = Login(user.text.toString(), pass.text.toString())
                val old = PlateCam.login.value
                if (new.user != old.user || new.pass != old.pass) PlateCam.setLogin(new)
                onDone()
            }
            Btn("Cancel", Kind.OUTLINE, Modifier.fillMaxWidth(), onClick = { focus.clearFocus(); onDone() })
        }
    }
}

private val LoginChars = InputTransformation {
    val clean = asCharSequence().filter(Login::allowed).take(Login.MAX)
    if (clean.length != length) replace(0, length, clean)
}

/** A plain text field whose text lives in [state], so fast typing can't outrun the screen. */
@Composable
private fun Field(
    state: TextFieldState, label: String, filter: InputTransformation, keyboard: KeyboardType, ime: ImeAction,
) = Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).border(1.5.dp, pal.line, Corner).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
    BasicTextField(
        state, Modifier.fillMaxWidth().semantics { contentDescription = label },
        inputTransformation = filter,
        textStyle = Body.copy(fontFamily = Mono, color = pal.ink),
        // The password keyboard has no autocorrect and learns nothing for suggestions.
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ime),
        lineLimits = TextFieldLineLimits.SingleLine,
        cursorBrush = SolidColor(pal.ink),
    )
}
