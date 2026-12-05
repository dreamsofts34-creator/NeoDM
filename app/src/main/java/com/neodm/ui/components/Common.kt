package com.neodm.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neodm.ui.theme.Neo
import com.neodm.ui.theme.NeoFonts

/** Monospace text style (Geist Mono). */
fun mono(size: Float, color: Color, weight: FontWeight = FontWeight.Medium) =
    TextStyle(fontFamily = NeoFonts.Mono, fontSize = size.sp, color = color, fontWeight = weight)

/** Click without ripple (for scrims / overlays). */
@Composable
fun Modifier.plainClick(onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    return this.clickable(interactionSource = source, indication = null, onClick = onClick)
}

@Composable
fun IconBtn(
    icon: NeoIcon,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = Neo.colors.ink,
    // Sim run 5 S07: the page-variant omnibox shrinks the lock /
    // shield to 32 dp so the text field keeps room on 320 dp
    // widths (see OmniboxBar). Default 44 dp everywhere else.
    size: Dp = 44.dp,
) {
    Box(
        modifier.size(size).clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Ico(icon, tint = tint, description = description) }
}

/** Small tab-count box. */
@Composable
fun TabCount(count: Int) {
    Box(
        Modifier.size(26.dp).border(1.7.dp, Neo.colors.ink, RoundedCornerShape(8.dp)),
        contentAlignment = Alignment.Center,
    ) { Text("$count", style = mono(12f, Neo.colors.ink, FontWeight.Bold)) }
}

@Composable
fun NeoSwitch(
    checked: Boolean,
    modifier: Modifier = Modifier,
    small: Boolean = false,
    onPanel: Boolean = false,
    /** Disabled: the track reads muted and the parent must not route clicks to it. */
    enabled: Boolean = true,
) {
    val width = if (small) 38.dp else 46.dp
    val height = if (small) 22.dp else 28.dp
    val knob = if (small) 16.dp else 22.dp
    val off = if (onPanel) Neo.colors.onPanel.copy(alpha = .22f) else Neo.colors.line
    val track by animateColorAsState(
        if (!enabled) Neo.colors.mute.copy(alpha = .35f)
        else if (checked) Neo.colors.pri else off,
        label = "track",
    )
    val x by animateDpAsState(if (checked) width - knob - 3.dp else 3.dp, label = "knob")
    Box(modifier.size(width, height).clip(CircleShape).background(track)) {
        Box(
            Modifier.offset(x = x, y = 3.dp).size(knob)
                .shadow(2.dp, CircleShape).background(Color.White, CircleShape),
        )
    }
}

/** Bordered card holding settings rows. */
@Composable
fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier.fillMaxWidth().clip(shape).background(Neo.colors.card)
            .border(1.dp, Neo.colors.line, shape).padding(horizontal = 16.dp),
        content = content,
    )
}

@Composable
fun Divider1(modifier: Modifier = Modifier, color: Color = Neo.colors.line) {
    Box(modifier.fillMaxWidth().height(1.dp).background(color))
}

@Composable
fun SettingRow(
    title: String,
    icon: NeoIcon? = null,
    subtitle: String? = null,
    divider: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
) {
    Column {
        Row(
            Modifier.fillMaxWidth()
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (icon != null) Ico(icon, size = 21.dp, tint = Neo.colors.mute)
            Column(Modifier.weight(1f)) {
                // Long values (e.g. the download-folder path) ellipsize
                // instead of wrapping the row open.
                Text(title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle != null) {
                    Text(
                        subtitle, color = Neo.colors.mute, fontSize = 12.5.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            trailing()
        }
        if (divider) Divider1()
    }
}

@Composable
fun ValueChevron(value: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (value != null) {
            Text(
                value, style = mono(12.5f, Neo.colors.mute),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Ico(NeoIcon.Chevron, size = 18.dp, tint = Neo.colors.mute)
    }
}

@Composable
fun <T> Segmented(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Row(Modifier.clip(RoundedCornerShape(12.dp)).background(Neo.colors.bg).padding(3.dp)) {
        options.forEach { option ->
            val on = option == selected
            Box(
                Modifier.clip(RoundedCornerShape(9.dp))
                    .background(if (on) Neo.colors.ink else Color.Transparent)
                    .clickable { onSelect(option) }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            ) {
                Text(
                    label(option), fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    color = if (on) Neo.colors.bg else Neo.colors.mute,
                )
            }
        }
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(
        text, style = mono(12f, Neo.colors.mute, FontWeight.SemiBold),
        modifier = Modifier.padding(start = 2.dp, top = 24.dp, bottom = 8.dp),
    )
}

@Composable
fun PrimaryButton(
    text: String, icon: NeoIcon, onClick: () -> Unit,
    modifier: Modifier = Modifier, height: Dp = 52.dp,
) {
    Row(
        modifier.height(height).clip(RoundedCornerShape(16.dp)).background(Neo.colors.pri)
            .clickable(onClick = onClick).padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Ico(icon, size = 18.dp, tint = Color.White)
        Text(text, color = Color.White, fontWeight = FontWeight.Bold)
    }
}

/** Video thumbnail placeholder (diagonal stripes + play button). */
@Composable
fun VideoThumb(duration: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(170.dp).background(Color(0xFF1C1714))) {
        Canvas(Modifier.matchParentSize()) {
            val step = 17.dp.toPx()
            var x = -size.height
            while (x < size.width) {
                drawLine(
                    Color.White.copy(alpha = .04f),
                    Offset(x, size.height), Offset(x + size.height, 0f), strokeWidth = 2.dp.toPx(),
                )
                x += step
            }
        }
        Box(
            Modifier.align(Alignment.Center).size(60.dp)
                .background(Color.Black.copy(alpha = .55f), CircleShape),
            contentAlignment = Alignment.Center,
        ) { Ico(NeoIcon.Play, tint = Color.White) }
        Text(
            duration, style = mono(11.5f, Color.White, FontWeight.SemiBold),
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 10.dp)
                .background(Color.Black.copy(alpha = .6f), RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}
