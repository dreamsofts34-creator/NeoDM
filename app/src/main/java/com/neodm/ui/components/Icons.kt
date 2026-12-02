package com.neodm.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.neodm.ui.theme.Neo

private fun circle(cx: Float, cy: Float, r: Float) =
    "M${cx - r} ${cy}a$r $r 0 1 0 ${r * 2} 0a$r $r 0 1 0 ${-r * 2} 0Z"

private fun rect(x: Float, y: Float, w: Float, h: Float, r: Float) =
    "M${x + r} ${y}h${w - 2 * r}a$r $r 0 0 1 $r ${r}v${h - 2 * r}a$r $r 0 0 1 ${-r} ${r}" +
        "h${-(w - 2 * r)}a$r $r 0 0 1 ${-r} ${-r}v${-(h - 2 * r)}a$r $r 0 0 1 $r ${-r}Z"

/** All preview icons (24x24 viewport, stroke style). */
enum class NeoIcon(val path: String) {
    Globe(circle(12f, 12f, 9f) + "M3 12h18M12 3a14 14 0 0 1 0 18M12 3a14 14 0 0 0 0 18"),
    Down("M12 4v11m0 0l-4-4m4 4l4-4M5 20h14"),
    Sliders("M4 7h9M17 7h3M4 17h3M11 17h9" + circle(15f, 7f, 2f) + circle(9f, 17f, 2f)),
    Pause("M9 6v12M15 6v12"),
    Play("M9 6l9 6-9 6z"),
    Plus("M12 5v14M5 12h14"),
    Check("M5 13l4 4L19 7"),
    Chevron("M9 6l6 6-6 6"),
    Shield("M12 3l8 3v6c0 5-3.5 8-8 9-4.5-1-8-4-8-9V6z"),
    Wifi("M2 9a15 15 0 0 1 20 0M5 13a10 10 0 0 1 14 0M8.5 16.5a5 5 0 0 1 7 0" + circle(12f, 20f, .8f)),
    Bolt("M13 3L5 14h6l-1 7 8-11h-6z"),
    Gauge("M4 17a8 8 0 1 1 16 0M12 13l4-4"),
    Moon("M20 14A8 8 0 0 1 9.5 4a8 8 0 1 0 10.5 10z"),
    Clock(circle(12f, 12f, 9f) + "M12 7v5l3 2"),
    Folder("M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"),
    Lock(rect(5f, 11f, 14f, 9f, 2f) + "M8 11V8a4 4 0 0 1 8 0v3"),
    Ghost("M5 20V11a7 7 0 0 1 14 0v9l-3-2-2 2-2-2-2 2-2-2z" + circle(10f, 11f, .6f) + circle(14f, 11f, .6f)),
    Leaf("M5 19c0-9 5-14 15-14 0 10-5 15-14 15M5 19l8-8"),
    Battery(rect(3f, 8f, 16f, 9f, 2f) + "M21 11v3M7 12h5"),
    Heart("M3 12h4l2-5 4 10 2-5h6"),
    Home("M4 11l8-7 8 7v9h-5v-6H9v6H4z"),
    Back("M19 12H5m6-6l-6 6 6 6"),
    Forward("M5 12h14m-6-6l6 6-6 6"),
    Star("M12 4l2.5 5 5.5.8-4 3.9.9 5.5-4.9-2.6-4.9 2.6.9-5.5-4-3.9 5.5-.8z"),
    Refresh("M20 12a8 8 0 1 1-2.4-5.7M20 4v5h-5"),
    Dots(circle(12f, 5f, 1.5f) + circle(12f, 12f, 1.5f) + circle(12f, 19f, 1.5f)),
    NewTab(rect(4f, 4f, 16f, 16f, 4f) + "M12 8v8M8 12h8"),
    History("M4 12a8 8 0 1 0 8-8 8 8 0 0 0-6 2.7M4 4v4h4M12 8v4l3 2"),
    Trash("M5 7h14M10 4h4M7 7l1 13h8l1-13M10 11v5M14 11v5"),
    Group(rect(4f, 4f, 7f, 7f, 2f) + rect(13f, 4f, 7f, 7f, 2f) + rect(4f, 13f, 7f, 7f, 2f) + "M16.5 13v7M13 16.5h7"),
    Grid(rect(4f, 4f, 7f, 7f, 1.5f) + rect(13f, 4f, 7f, 7f, 1.5f) + rect(4f, 13f, 7f, 7f, 1.5f) + rect(13f, 13f, 7f, 7f, 1.5f)),
    // Spec 013 (Phase A): the tab switcher's list-view toggle.
    List("M9 6h12M9 12h12M9 18h12" + circle(4f, 6f, 1f) + circle(4f, 12f, 1f) + circle(4f, 18f, 1f)),
    // Spec 013 (A5): the bookmarks ribbon + the find-in-page step chevrons.
    Bookmark("M7 4h10a1 1 0 0 1 1 1v16l-6-4.5L6 21V5a1 1 0 0 1 1-1z"),
    ChevronUp("M6 15l6-6 6 6"),
    ChevronDown("M6 9l6 6 6-6"),
    // Spec 013 (A5): the find-in-page magnifier.
    Search(circle(11f, 11f, 7f) + "M20 20l-4.5-4.5"),
    Monitor(rect(3f, 5f, 18f, 12f, 2f) + "M8 21h8M12 17v4"),
    Grab("M4 8V5a1 1 0 0 1 1-1h3M16 4h3a1 1 0 0 1 1 1v3M20 16v3a1 1 0 0 1-1 1h-3M8 20H5a1 1 0 0 1-1-1v-3M8 12h8"),
    Close("M6 6l12 12M18 6L6 18"),
    Share(circle(6f, 12f, 2.2f) + circle(17f, 6f, 2.2f) + circle(17f, 18f, 2.2f) + "M8 11l7-4M8 13l7 4"),
    Scan("M4 8V6a2 2 0 0 1 2-2h2M16 4h2a2 2 0 0 1 2 2v2M20 16v2a2 2 0 0 1-2 2h-2M8 20H6a2 2 0 0 1-2-2v-2" + circle(12f, 12f, 3f)),
    Clip(rect(6f, 5f, 12f, 16f, 2f) + "M9 5V4h6v1M9 11h6M9 15h4"),
    // Spec 015: the browser menu / site-info / permission icons.
    Mic(rect(9f, 3f, 6f, 11f, 3f) + "M5 11a7 7 0 0 0 14 0M12 18v3"),
    Print("M7 8V4h10v4" + rect(4f, 8f, 16f, 8f, 2f) + "M7 14h10v6H7z"),
    Copy(rect(9f, 9f, 11f, 11f, 2f) + "M5 15V5a2 2 0 0 1 2-2h10"),
    Edit("M3 17.25V21h3.75L17.81 9.94l-3.75-3.75L3 17.25zM20.71 7.04a1 1 0 0 0 0-1.41l-2.34-2.34a1 1 0 0 0-1.41 0l-1.83 1.83 3.75 3.75 1.83-1.83z"),
    ExternalLink("M14 4h6v6M20 4L10 14" + "M9 5H5a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-4"),
    Camera("M4 8h3l2-3h6l2 3h3a1 1 0 0 1 1 1v10a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V9a1 1 0 0 1 1-1z" + circle(12f, 14f, 3.5f)),
    Location("M12 21s-7-6.2-7-11a7 7 0 0 1 14 0c0 4.8-7 11-7 11z" + circle(12f, 10f, 2.5f)),
    Bell("M6 16v-5a6 6 0 0 1 12 0v5l1.5 2.5h-15zM10 21a2 2 0 0 0 4 0"),
    // Spec 017 (§2): the Debug logs row in Settings.
    Terminal(rect(3f, 4f, 18f, 16f, 2f) + "M7 9l3 3-3 3M13 15h4"),
    // Spec 019 (§4): the omnibox clipboard row (eye) and the
    // history row's fill arrow (↖) — feather-icons shapes, same
    // hand-drawn path style as the rest of this enum.
    Eye("M2 12s3.5-6.5 10-6.5S22 12 22 12s-3.5 6.5-10 6.5S2 12 2 12z" + circle(12f, 12f, 2.8f)),
    ArrowUpLeft("M9 14L4 9l5-5" + "M4 9h10.5a5.5 5.5 0 0 1 0 11H11"),
    // Spec 021 (B-11): the in-browser download progress row (feather
    // `download` shape, same hand-drawn path style as the rest).
    Download("M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4" + "M7 10l5 5 5-5" + "M12 15V3"),
    // Spec 022 (V-04): the "Not secure" warning triangle for HTTP
    // pages (feather `alert-triangle`, same hand-drawn path style) —
    // Chrome shows a warning on HTTP, a lock only on HTTPS.
    AlertTriangle("M10.29 3.86L1.82 18a2 2 0 0 0 1.71 3h16.94a2 2 0 0 0 1.71-3L13.71 3.86a2 2 0 0 0-3.42 0z" + "M12 9v4" + "M12 17h.01"),
}

@Composable
fun Ico(
    icon: NeoIcon,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
    tint: Color = Neo.colors.ink,
    description: String? = null,
) {
    val path = remember(icon) { PathParser().parsePathString(icon.path).toPath() }
    val semanticsModifier =
        if (description != null) Modifier.semantics { contentDescription = description } else Modifier
    Canvas(modifier.then(semanticsModifier).size(size)) {
        val s = this.size.minDimension / 24f
        scale(s, s, pivot = Offset.Zero) {
            drawPath(path, tint, style = Stroke(1.7f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}
