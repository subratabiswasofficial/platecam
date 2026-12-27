package com.platecam.ui

import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.platecam.PlateCam
import com.platecam.ShareConfig
import kotlinx.coroutines.delay

@Composable
fun ViewersScreen(onStart: () -> Unit, onShare: (Boolean) -> Unit, go: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val st by PlateCam.status.collectAsStateWithLifecycle()
    val sc by PlateCam.share.collectAsStateWithLifecycle()
    val cfg by PlateCam.config.collectAsStateWithLifecycle()
    val openLink by PlateCam.openLink.collectAsStateWithLifecycle()
    val phone by rememberPhone()

    Page("Viewers") {
        SwitchRow("Share to Workbench", "With a password, on this Wi-Fi", sc.enabled, strong = true) { on ->
            when {
                !on -> onShare(false)
                sc.hasLogin -> onShare(true)
                else -> go(Screen.LOGIN)
            }
        }
        if (sc.enabled) Column(Modifier.padding(top = 4.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val host = st.shareHost
            Column(Modifier.fillMaxWidth().clip(Corner).background(pal.field).padding(12.dp)) {
                when {
                    host != null -> {
                        Text("http://${sc.user}:••••••••@", style = Body, color = pal.mute)
                        Text("$host:${st.sharePort}/stream", style = Strong, color = pal.ink)
                    }
                    !st.active -> Text("The camera is off, so Workbench sees nothing. Start it to get the address.", style = Body, color = pal.ink)
                    else -> Text("Not sharing right now. ${st.shareProblem ?: "Waiting for Wi-Fi."}", style = Body, color = pal.bad)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (st.active) Btn("Copy address", Kind.MAIN, Modifier.weight(1f), enabled = host != null) {
                    copySecret(ctx, "http://${sc.user}:${sc.pass}@$host:${st.sharePort}/stream")
                } else Btn("Start camera", Kind.MAIN, Modifier.weight(1f), onClick = onStart)
                Btn("Change login", Kind.OUTLINE, Modifier.weight(1f)) { go(Screen.LOGIN) }
            }
        }

        Hairline()
        Column(Modifier.padding(top = 8.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SwitchRow(
                "Open link",
                if (openLink) "No password. Anyone on your Wi-Fi or Tailscale can watch." else "No password. For browsers, Tailscale and OctoPrint.",
                openLink, strong = true, noteColor = if (openLink) pal.bad else pal.mute,
            ) { PlateCam.setOpenLink(it) }
            if (openLink) {
                val port = if (st.port > 0) st.port else cfg.port
                val lan = phone.lan.firstOrNull()?.address
                if (!st.active) Text("These work once the camera is on.", style = Small, color = pal.mute)
                phone.lan.forEach { LinkRow("Wi-Fi", "${it.address}:$port", st.running) }
                phone.tailscale.forEach { LinkRow("Tailscale", "${it.address}:$port", st.running) }
                if (lan == null) LinkRow("Wi-Fi", null, false)
                if (phone.tailscale.isEmpty()) LinkRow("Tailscale", null, false)
                (lan ?: phone.tailscale.firstOrNull()?.address)?.let {
                    LinkRow("OctoPrint, Mainsail, Fluidd", "$it:$port/?action=stream", st.running)
                }
                Text("Add /stream for the video alone, or /snapshot.jpg for one picture.", style = Small, color = pal.mute)
            }
        }

        Hairline()
        Column(Modifier.padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Watching now", style = Strong, color = pal.ink)
            if (st.viewers.isEmpty()) Text(if (st.active) "Nobody." else "Nobody. The camera is off.", style = Body, color = pal.mute)
            var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(st.viewers) { while (true) { now = System.currentTimeMillis(); delay(10_000) } }
            st.viewers.forEach { v ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(v.address, Modifier.weight(1f), style = Body, color = pal.ink)
                    Text("${if (v.workbench) "Workbench" else "Open link"}, ${duration(now - v.since)}", style = Body, color = pal.mute)
                }
            }
            if (st.viewers.isNotEmpty()) Text(
                "Don’t know a device? " + when {
                    sc.enabled && openLink -> "Change the login and turn off the open link."
                    openLink -> "Turn off the open link."
                    else -> "Change the login."
                },
                style = Small, color = pal.mute,
            )
        }
        NotificationsOff(phone)
    }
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

@Composable
private fun LinkRow(label: String, address: String?, live: Boolean) {
    val ctx = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(
            Modifier.weight(1f).then(
                if (live && address != null) Modifier.clickable(onClickLabel = "Open in browser") { openLinkInBrowser(ctx, "http://$address") } else Modifier
            )
        ) {
            Text(label, style = Small, color = pal.mute)
            Text(address ?: "Not connected", style = if (address != null) Strong else Body, color = if (address != null) pal.ink else pal.mute)
        }
        if (address != null) IconBtn(Ic.Copy, "Copy $label address") { copy(ctx, "http://$address") }
    }
}

// ------------------------------------------------------------------ login

@Composable
fun LoginScreen(onSave: (user: String, pass: String) -> Unit, onCancel: () -> Unit) {
    val sc by PlateCam.share.collectAsStateWithLifecycle()
    val user = rememberTextFieldState(sc.user)
    val pass = rememberTextFieldState(sc.pass)
    var shown by rememberSaveable { mutableStateOf(false) }
    val valid = ShareConfig.isValid(user.text.toString()) && ShareConfig.isValid(pass.text.toString())
    val focus = LocalFocusManager.current

    Page("Workbench login") {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Workbench uses this to open the camera. Letters and numbers only.", style = Body, color = pal.mute)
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
            Text(
                if (sc.hasLogin) "Saving disconnects everyone watching with the old login. Copy the new address to Workbench afterwards."
                else "Saving turns sharing on. Then copy the address to Workbench.",
                style = Small, color = pal.mute,
            )
            Btn("Save login", Kind.MAIN, Modifier.fillMaxWidth(), enabled = valid) {
                focus.clearFocus()
                onSave(user.text.toString(), pass.text.toString())
            }
            Btn("Cancel", Kind.OUTLINE, Modifier.fillMaxWidth(), onClick = { focus.clearFocus(); onCancel() })
        }
    }
}

private val LoginChars = InputTransformation {
    val clean = asCharSequence().filter(ShareConfig::allowed).take(ShareConfig.MAX)
    if (clean.length != length) replace(0, length, clean)
}

/** A plain text field whose text lives in [state], so fast typing can't outrun the screen. */
@Composable
fun Field(
    state: TextFieldState, label: String, filter: InputTransformation, keyboard: KeyboardType, ime: ImeAction,
    modifier: Modifier = Modifier.fillMaxWidth(), onDone: KeyboardActionHandler? = null,
) = Box(modifier.heightIn(min = 52.dp).border(1.5.dp, pal.line, Corner).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
    BasicTextField(
        state, Modifier.fillMaxWidth().semantics { contentDescription = label },
        inputTransformation = filter,
        textStyle = Body.copy(fontFamily = Mono, color = pal.ink),
        // The password keyboard has no autocorrect and learns nothing for suggestions.
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ime),
        onKeyboardAction = onDone,
        lineLimits = TextFieldLineLimits.SingleLine,
        cursorBrush = SolidColor(pal.ink),
    )
}
