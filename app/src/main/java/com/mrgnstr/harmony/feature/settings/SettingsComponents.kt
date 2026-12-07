package com.mrgnstr.harmony.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mrgnstr.harmony.core.designsystem.icons.Symbol
import com.mrgnstr.harmony.core.designsystem.icons.SymbolIcon
import com.mrgnstr.harmony.core.designsystem.icons.Symbols

/** The rows of one [settingsGroup], collected so each knows whether it is first or last (its corners). */
class SettingsGroupScope {
    internal val rows = mutableListOf<@Composable () -> Unit>()
    fun row(content: @Composable () -> Unit) { rows += content }
}

private val OuterCorner = 24.dp
private val InnerCorner = 6.dp
private val RowGap = 2.dp

/**
 * A group of settings as Material 3 Expressive segmented rows (Android 16's settings): one rounded block per row, a 2 dp gap
 * between them, large corners at the ends of the group and small ones where rows meet. [title] goes over it, small and coloured.
 */
@Composable
fun SettingsGroup(title: String? = null, modifier: Modifier = Modifier, build: SettingsGroupScope.() -> Unit) {
    val rows = SettingsGroupScope().apply(build).rows
    if (rows.isEmpty()) return
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        if (title != null) {
            Text(
                title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(RowGap)) {
            rows.forEachIndexed { i, row ->
                val top = if (i == 0) OuterCorner else InnerCorner
                val bottom = if (i == rows.lastIndex) OuterCorner else InnerCorner
                Surface(
                    shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) { row() }
            }
        }
    }
}

/** A [SettingsGroup] as one item of a settings page, with the gap that separates groups. */
fun LazyListScope.settingsGroup(key: String, title: String? = null, build: SettingsGroupScope.() -> Unit) {
    item(key = key) { SettingsGroup(title, Modifier.padding(bottom = 20.dp), build) }
}

/** A short explanation under the last group, or at the top of a page. */
fun LazyListScope.settingsNote(key: String, text: String) {
    item(key = key) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 32.dp).padding(bottom = 20.dp),
        )
    }
}

/** The colours a category's icon sits on, like the coloured circles of Android's settings; taken from the theme so they follow it. */
enum class IconTone { Primary, Secondary, Tertiary, Error }

@Composable
private fun IconTone.colors(): Pair<Color, Color> = with(MaterialTheme.colorScheme) {
    when (this@colors) {
        IconTone.Primary -> primaryContainer to onPrimaryContainer
        IconTone.Secondary -> secondaryContainer to onSecondaryContainer
        IconTone.Tertiary -> tertiaryContainer to onTertiaryContainer
        IconTone.Error -> errorContainer to onErrorContainer
    }
}

/** An icon in a filled circle, at the start of a category or action row. */
@Composable
fun SettingsIcon(symbol: Symbol, tone: IconTone, modifier: Modifier = Modifier) {
    val (container, content) = tone.colors()
    Box(modifier.size(40.dp).clip(CircleShape).background(container), contentAlignment = Alignment.Center) {
        SymbolIcon(symbol, null, tint = content, size = 22.dp, fill = 1f)
    }
}

/**
 * The basic settings row: [leading], the title and a subtitle that wraps (up to three lines, unlike a list row's one), then
 * [trailing]. [dimmed] greys it out and ignores taps.
 */
@Composable
fun SettingsRow(
    title: String,
    subtitle: String?,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
    titleColor: Color = Color.Unspecified,
    dimmed: Boolean = false,
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .then(if (onClick != null && !dimmed) Modifier.clickable(onClick = onClick) else Modifier)
            .alpha(if (dimmed) 0.45f else 1f)
            .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = titleColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing()
    }
}

/** A row that opens a page of settings: icon, name and a summary of what is set. */
@Composable
fun CategoryRow(symbol: Symbol, tone: IconTone, title: String, summary: String?, onClick: () -> Unit) {
    SettingsRow(
        title = title,
        subtitle = summary,
        onClick = onClick,
        leading = { SettingsIcon(symbol, tone) },
        modifier = Modifier.heightIn(min = 72.dp),
    )
}

/** A row that opens a sheet, a dialog or a page, with a chevron when it leads to a page. */
@Composable
fun ActionSettingRow(
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    leading: (@Composable () -> Unit)? = null,
    titleColor: Color = Color.Unspecified,
    chevron: Boolean = false,
    enabled: Boolean = true,
) {
    SettingsRow(
        title = title,
        subtitle = subtitle,
        onClick = onClick,
        leading = leading,
        titleColor = titleColor,
        dimmed = !enabled,
        trailing = {
            if (chevron) SymbolIcon(Symbols.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 12.dp))
        },
    )
}

@Composable
fun <T> DropdownSettingRow(
    title: String,
    subtitle: String,
    options: List<T>,
    selected: T,
    optionLabel: (T) -> String,
    onSelect: (T) -> Unit,
    enabled: Boolean = true,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        SettingsRow(title = title, subtitle = subtitle, onClick = { open = true }, dimmed = !enabled)
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { opt ->
                DropdownMenuItem(
                    text = { Text(optionLabel(opt)) },
                    trailingIcon = { if (opt == selected) SymbolIcon(Symbols.Check, null) },
                    onClick = { onSelect(opt); open = false },
                )
            }
        }
    }
}

@Composable
fun SwitchSettingRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    SettingsRow(
        title = title,
        subtitle = subtitle,
        onClick = { onCheckedChange(!checked) },
        dimmed = !enabled,
        trailing = {
            Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled, modifier = Modifier.padding(end = 12.dp))
        },
    )
}

/**
 * A slider with its name and value above it. The value moves with the finger and is saved when it lets go ([onCommit]), since
 * some of these re-scan or re-analyse on every change. [step] rounds what the finger picks; [onReset] shows a Reset button off [resetTo].
 */
@Composable
fun SliderSettingRow(
    title: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    label: (Float) -> String,
    onCommit: (Float) -> Unit,
    step: Float = 0f,
    resetTo: Float? = null,
    subtitle: String? = null,
) {
    var current by remember(value) { mutableFloatStateOf(value) }
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(label(current), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (resetTo != null && current != resetTo) {
                TextButton(onClick = { current = resetTo; onCommit(resetTo) }) { Text("Reset") }
            }
        }
        Slider(
            value = current,
            onValueChange = { current = if (step > 0f) (it / step).let(Math::round) * step else it },
            onValueChangeFinished = { onCommit(current) },
            valueRange = valueRange,
        )
        if (subtitle != null) {
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
        }
    }
}
