package com.platecam.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** Line icons on a 24 grid, all drawn with the same 1.8 stroke. */
object Ic {
    val Camera = icon("M3 8h3l2-3h8l2 3h3v11H3z", ring(12f, 13f, 3.6f))
    val Eye = icon("M2 12s3.6-6.5 10-6.5S22 12 22 12s-3.6 6.5-10 6.5S2 12 2 12z", ring(12f, 12f, 2.8f))
    val Sliders = icon("M4 7h9M17 7h3M4 17h3M11 17h9", ring(15f, 7f, 2f), ring(9f, 17f, 2f))
    val Zoom = icon(ring(10.5f, 10.5f, 6.5f), "M15.5 15.5L21 21M7.8 10.5h5.4M10.5 7.8v5.4")
    val Bright = icon(
        ring(12f, 12f, 4f),
        "M12 2.5v2.5M12 19v2.5M2.5 12H5M19 12h2.5M5.3 5.3l1.8 1.8M16.9 16.9l1.8 1.8M18.7 5.3l-1.8 1.8M7.1 16.9l-1.8 1.8",
    )
    val Focus = icon("M4 8.5V4h4.5M15.5 4H20v4.5M20 15.5V20h-4.5M8.5 20H4v-4.5", ring(12f, 12f, 2.6f))
    val Lamp = icon("M8 3h8l-1.2 7.5H18L10.5 21l1.3-7.5H7z")
    val Flip = icon("M4 9a8.5 8.5 0 0 1 15-2M20 15a8.5 8.5 0 0 1-15 2M19 3v4h-4M5 21v-4h4")
    val Moon = icon("M20 14.5A8.5 8.5 0 0 1 9.5 4 8.5 8.5 0 1 0 20 14.5z")
    val Stop = icon("M7 6h10a1 1 0 0 1 1 1v10a1 1 0 0 1-1 1H7a1 1 0 0 1-1-1V7a1 1 0 0 1 1-1z")
    val Play = icon("M7 4.5v15l12-7.5z")
    val Wifi = icon("M2.5 9a14 14 0 0 1 19 0M6 13a9 9 0 0 1 12 0M9.3 16.6a4 4 0 0 1 5.4 0", "M12 20v.1")
    val Plug = icon("M9 3v5M15 3v5M6.5 8h11v3.5a5.5 5.5 0 0 1-11 0zM12 17v4")
    val Clock = icon(ring(12f, 12f, 9f), "M12 7v5l3.5 2")
    val Lock = icon("M6.5 10.5h11a1.5 1.5 0 0 1 1.5 1.5v7a1.5 1.5 0 0 1-1.5 1.5h-11A1.5 1.5 0 0 1 5 19v-7a1.5 1.5 0 0 1 1.5-1.5z", "M8 10.5V7.5a4 4 0 0 1 8 0v3")
    val Phone = icon("M8.5 2.5h7A1.5 1.5 0 0 1 17 4v16a1.5 1.5 0 0 1-1.5 1.5h-7A1.5 1.5 0 0 1 7 20V4a1.5 1.5 0 0 1 1.5-1.5z", "M11 18.5h2")
    val Warn = icon("M12 3.5L22 20.5H2z", "M12 10v5M12 17.8v.2")
    val Power = icon("M12 4v8M7 7.2a7.5 7.5 0 1 0 10 0")
    val Minus = icon("M5 12h14")
    val Plus = icon("M5 12h14M12 5v14")

    private fun ring(x: Float, y: Float, r: Float) = "M${x - r} ${y}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0z"

    private fun icon(vararg paths: String): ImageVector =
        ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
            paths.forEach {
                addPath(
                    addPathNodes(it), stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f,
                    strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()
}
