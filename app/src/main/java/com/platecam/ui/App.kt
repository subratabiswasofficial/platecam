package com.platecam.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.platecam.PlateCam
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.roundToInt

enum class Screen(val tab: Int) { CAMERA(0), VIEWERS(1), LOGIN(1), SETTINGS(2), GUIDE(2) }

@Composable
fun AppRoot(
    screen: Screen, go: (Screen) -> Unit,
    onStart: () -> Unit, onStop: () -> Unit, onDim: () -> Unit, onShare: (Boolean) -> Unit,
) {
    val size = LocalWindowInfo.current.containerSize
    val wide = size.width > size.height
    val status by PlateCam.status.collectAsStateWithLifecycle()
    BackHandler(screen != Screen.CAMERA) {
        go(when (screen) { Screen.LOGIN -> Screen.VIEWERS; Screen.GUIDE -> Screen.SETTINGS; else -> Screen.CAMERA })
    }
    Column(Modifier.fillMaxSize().background(pal.bg)) {
        // Sideways, the live picture gets the full height and carries its own links to the other tabs.
        val tabs = !(wide && screen == Screen.CAMERA && status.active)
        Box(Modifier.weight(1f).fillMaxWidth().then(if (tabs) Modifier.consumeWindowInsets(WindowInsets.navigationBars) else Modifier)) {
            when (screen) {
                Screen.CAMERA -> CameraScreen(wide, onStart, onStop, onDim, go)
                Screen.VIEWERS -> ViewersScreen(onStart, onShare, go)
                Screen.LOGIN -> LoginScreen(
                    onSave = { user, pass ->
                        val first = !PlateCam.share.value.hasLogin
                        PlateCam.setShare(user = user, pass = pass)
                        if (first) onShare(true)
                        go(Screen.VIEWERS)
                    },
                    onCancel = { go(Screen.VIEWERS) },
                )
                Screen.SETTINGS -> SettingsScreen(go)
                Screen.GUIDE -> GuideScreen(onDone = { go(Screen.CAMERA) })
            }
            // The clock and battery are white on this page; keep them on black across its light side panel.
            if (wide && screen == Screen.CAMERA) {
                Box(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars).background(Finder))
            }
        }
        if (tabs) Tabs(screen, go)
    }
}

@Composable
private fun Tabs(screen: Screen, go: (Screen) -> Unit) = Column(Modifier.background(pal.bg).navigationBarsPadding()) {
    Hairline()
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).selectableGroup()) {
        listOf(Triple(Screen.CAMERA, "Camera", Ic.Camera), Triple(Screen.VIEWERS, "Viewers", Ic.Eye), Triple(Screen.SETTINGS, "Settings", Ic.Sliders))
            .forEach { (to, label, icon) -> Tab(label, icon, screen.tab == to.tab, Modifier.weight(1f)) { go(to) } }
    }
}

@Composable
private fun Tab(label: String, icon: ImageVector, chosen: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val fg = if (chosen) pal.ink else pal.mute
    Column(
        modifier.heightIn(min = 64.dp).selectable(chosen, role = Role.Tab, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth().height(3.dp).background(if (chosen) pal.ink else Color.Transparent))
        Column(
            Modifier.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(icon, null, Modifier.size(22.dp), tint = fg)
            Text(label, style = if (chosen) Tiny.copy(fontWeight = Strong.fontWeight) else Tiny, color = fg)
        }
    }
}

/** A black screen that still says how things are. The words drift so nothing burns into the panel. */
@Composable
fun DimScreen(onWake: () -> Unit) {
    val st by PlateCam.status.collectAsStateWithLifecycle()
    var shift by remember { mutableStateOf(IntOffset.Zero) }
    LaunchedEffect(Unit) {
        while (isActive) {
            delay(30_000)
            shift = IntOffset((0..40).random(), (-120..120).random())
        }
    }
    val grey = Color(0xFF9AA3A0)
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .semantics { onClick("Wake") { onWake(); true } }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { onWake() }) },
        contentAlignment = Alignment.CenterStart,
    ) {
        Column(Modifier.offset(shift.x.dp, shift.y.dp).padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val trouble = st.active && (st.error != null || st.shareProblem != null)
            Text(when { !st.active -> "Off"; trouble -> "Trouble"; st.cameraActive -> "Live"; else -> "Asleep" }, style = Giant, color = if (trouble) FinderWarn else grey)
            val plain = Large.copy(fontWeight = Body.fontWeight)
            Text(
                when {
                    trouble -> "Workbench or the camera needs help"
                    st.active && !st.cameraActive -> "Wakes when someone watches"
                    else -> "${st.watching} watching"
                },
                style = plain, color = grey,
            )
            if (st.active) Text("${st.tempC.roundToInt()}°, ${if (st.charging) "charging" else "not charging"}", style = plain, color = grey)
            Text("Double-tap to wake", Modifier.padding(top = 32.dp), style = Body, color = grey)
        }
    }
}
