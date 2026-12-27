package com.platecam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.roundToInt

val Corner = RoundedCornerShape(6.dp)

enum class Kind { MAIN, SOLID, OUTLINE }

@Composable
fun Btn(text: String, kind: Kind, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val p = pal
    val bg = when (kind) { Kind.MAIN -> Accent; Kind.SOLID -> p.solid; Kind.OUTLINE -> Color.Transparent }
    val fg = when (kind) { Kind.MAIN -> OnAccent; Kind.SOLID -> p.onSolid; Kind.OUTLINE -> p.ink }
    Row(
        modifier
            .alpha(if (enabled) 1f else 0.45f)
            .heightIn(min = 52.dp)
            .clip(Corner)
            .background(bg)
            .border(1.5.dp, if (kind == Kind.OUTLINE) p.line else bg, Corner)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(22.dp), tint = fg)
        Text(text, style = Strong, color = fg, textAlign = TextAlign.Center)
    }
}

@Composable
fun IconBtn(icon: ImageVector, label: String, modifier: Modifier = Modifier.size(48.dp), enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier
            .alpha(if (enabled) 1f else 0.45f)
            .clip(Corner)
            .border(1.5.dp, pal.line, Corner)
            .clickable(enabled = enabled, onClickLabel = label, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(22.dp), tint = pal.ink) }
}

/** A scrolling page with its title. Text stays readable on tablets and sideways. */
@Composable
fun Page(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Box(modifier.fillMaxSize().statusBarsPadding().imePadding().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp)) {
            Text(title, Modifier.padding(top = 12.dp, bottom = 12.dp).semantics { heading() }, style = Title, color = pal.ink)
            content()
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
fun Hairline(color: Color = pal.hair) = Box(Modifier.fillMaxWidth().height(1.dp).background(color))

@Composable
fun Heading(text: String) =
    Text(text, Modifier.padding(top = 20.dp, bottom = 4.dp).semantics { heading() }, style = Strong, color = pal.ink)

@Composable
fun SwitchRow(
    title: String, note: String, checked: Boolean, strong: Boolean = false, noteColor: Color = pal.mute, onChange: (Boolean) -> Unit,
) {
    val p = pal
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .toggleable(checked, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = if (strong) Strong else Body, color = p.ink)
            Text(note, style = Small, color = noteColor)
        }
        Box(
            Modifier
                .size(52.dp, 30.dp)
                .clip(CircleShape)
                .background(if (checked) p.solid else p.bg)
                .border(2.dp, if (checked) p.solid else p.line, CircleShape)
                .padding(horizontal = 5.dp),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
        ) { Box(Modifier.size(20.dp).clip(CircleShape).background(if (checked) p.onSolid else p.line)) }
    }
}

@Composable
fun <T> Choice(title: String?, note: String, options: List<T>, selected: T?, label: (T) -> String, onSelect: (T) -> Unit) {
    val p = pal
    Column(Modifier.padding(vertical = if (title != null) 12.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (title != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, Modifier.weight(1f).alignByBaseline(), style = Body, color = p.ink)
                Text(note, Modifier.alignByBaseline(), style = Small, color = p.mute)
            }
        }
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Min).clip(Corner).border(1.5.dp, p.line, Corner).selectableGroup(),
        ) {
            options.forEach { o ->
                val sel = o == selected
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .fillMaxHeight()
                        .background(if (sel) p.solid else Color.Transparent)
                        .selectable(sel, role = Role.RadioButton) { onSelect(o) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label(o), style = if (sel) Strong else Body, color = if (sel) p.onSolid else p.ink, maxLines = 1, overflow = TextOverflow.Clip, softWrap = false)
                }
            }
        }
    }
}

/** A black tag that sits on the picture. */
@Composable
fun Chip(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) = Row(
    modifier.heightIn(min = 32.dp).clip(RoundedCornerShape(4.dp)).background(Finder).padding(horizontal = 12.dp, vertical = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    content = content,
)

/** A numbered scale to drag along or tap on. [anchor] is a value that always carries a number. */
@Composable
fun Ruler(
    name: String, value: Float, min: Float, max: Float, anchor: Float, whole: Boolean, enabled: Boolean,
    number: (Float) -> String, onChange: (Float) -> Unit, modifier: Modifier = Modifier,
) {
    val p = pal
    val measurer = rememberTextMeasurer()
    val change by rememberUpdatedState(onChange)
    val range = (max - min).coerceAtLeast(0.01f)
    val major = listOf(1, 2, 3, 4, 5, 6, 8, 10, 12, 16, 20, 25, 50).firstOrNull { range / it <= 7f } ?: 100
    // Whole-number scales only get marks that stand for a whole number.
    val small = major.toFloat() / if (whole) (5 downTo 1).first { major % it == 0 } else 5
    Canvas(
        modifier
            .fillMaxWidth()
            .height(48.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .semantics {
                contentDescription = name
                stateDescription = number(value)
                progressBarRangeInfo = ProgressBarRangeInfo(value.coerceIn(min, max), min..max)
                setProgress { v -> if (enabled) change(v.coerceIn(min, max)); enabled }
            }
            .pointerInput(min, max, enabled) {
                if (!enabled) return@pointerInput
                val pad = 14.dp.toPx()
                fun at(x: Float) = min + ((x - pad) / (size.width - 2 * pad)).coerceIn(0f, 1f) * (max - min)
                awaitEachGesture {
                    val down = awaitFirstDown()
                    change(at(down.position.x))
                    horizontalDrag(down.id) { change(at(it.position.x)); it.consume() }
                }
            },
    ) {
        val pad = 14.dp.toPx()
        fun x(v: Float) = pad + (v - min) / range * (size.width - 2 * pad)
        var i = ceil((min - anchor) / small - 0.001f).toInt()
        while (anchor + i * small <= max + 0.001f) {
            val v = anchor + i * small
            val isMajor = kotlin.math.abs(i * small / major - (i * small / major).roundToInt()) < 0.01f
            drawLine(
                if (isMajor) p.ink else p.line,
                Offset(x(v), if (isMajor) 6.dp.toPx() else 13.dp.toPx()), Offset(x(v), 26.dp.toPx()),
                if (isMajor) 2.dp.toPx() else 1.4.dp.toPx(),
            )
            if (isMajor) {
                val t = measurer.measure(number(v), Tiny.copy(color = p.mute))
                val left = (x(v) - t.size.width / 2f).coerceIn(0f, (size.width - t.size.width).coerceAtLeast(0f))
                drawText(t, topLeft = Offset(left, 30.dp.toPx()))
            }
            i++
        }
        val at = x(value.coerceIn(min, max))
        drawLine(Accent, Offset(at, 0f), Offset(at, 28.dp.toPx()), 5.dp.toPx())
    }
}

@Composable
fun RowScope.Fact(value: String, note: String) = Column(Modifier.weight(1f)) {
    Text(value, style = Large, color = pal.ink)
    Text(note, style = Small, color = pal.mute)
}

@Composable
fun FactRow(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), content = content)
