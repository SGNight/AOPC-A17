package com.aopc.systemui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.aopc.systemui.R
import com.aopc.systemui.theme.AccentPalette
import com.aopc.systemui.theme.AccentPreset
import com.aopc.systemui.theme.AccentStyle
import com.aopc.systemui.theme.SystemAccent
import com.aopc.systemui.theme.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The Appearance page: the accent, the palette style and the light/dark choice.
 *
 * **The accent is the platform's.** The swatches are *seeds*: the colour the platform's
 * Monet engine builds the whole palette from, the way Material You builds one from a
 * wallpaper. The platform applies the result to the framework, so the choice moves the
 * whole system -- the launcher, the dialogs and the shell -- and not only the shell.
 *
 * **The style is the palette's shape, not its colours.** Material You has several
 * palettes for one seed: "tonal spot" is the quiet one, "vibrant" pushes the chroma up,
 * "expressive" is the 2025 one, and "monochrome" is the accent with the colour taken out.
 * They are the platform's own styles, so the names are the platform's names.
 */
@Composable
fun AppearancePage(onBack: () -> Unit, onClose: () -> Unit) {
    val state by SystemAccent.state.collectAsState()
    val mode by SystemAccent.themeMode.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current

    SettingsHeader(
        title = stringResource(R.string.settings_section_appearance),
        onBack = onBack,
        onDone = onClose,
    )

    SectionLabel(stringResource(R.string.settings_accent_label))
    // The wallpaper's own colours and the seeds, in one grid: the wallpaper is just
    // another choice of accent, and a line of its own would say it was a different
    // kind of thing.
    // The mode the preview is drawn in: the palette's primary is a different colour in
    // light and in dark, so the swatch follows the choice the user has made.
    val dark =
        when (mode) {
            ThemeMode.SYSTEM -> isSystemInDarkTheme()
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
        }
    // The palette each seed produces, computed by the platform's own Monet engine -- the
    // same engine the Theme Service computes the applied palette with, so this is what the
    // system will wear and not an approximation of it. The work is off the composition:
    // eight seeds are eight Monet constructions, and the main thread is the wrong place
    // for them. Until they arrive, the swatch shows its seed.
    var previews by remember { mutableStateOf<Map<AccentPreset, Color>>(emptyMap()) }
    // The wallpaper's own palette. Reading it is a binder call to the wallpaper service.
    var wallpaperPreview by remember { mutableStateOf<Color?>(null) }
    LaunchedEffect(state.style, dark) {
        val computed =
            withContext(Dispatchers.IO) {
                val seeds =
                    AccentPreset.entries.associate { preset ->
                        preset to
                            Color(AccentPalette.primaryForSeed(preset.seed, dark, state.style))
                    }
                val wallpaper =
                    AccentPalette.primaryForWallpaper(context, dark, state.style)?.let { Color(it) }
                seeds to wallpaper
            }
        previews = computed.first
        wallpaperPreview = computed.second
    }
    val swatches =
        buildList {
            // The wallpaper is the first swatch, and it is a choice like any other.
            add(
                Swatch(
                    label = stringResource(R.string.settings_accent_wallpaper),
                    color = wallpaperPreview ?: MaterialTheme.colorScheme.surfaceContainerHighest,
                    seedColor = null,
                    preset = null,
                )
            )
            AccentPreset.entries.forEach { preset ->
                add(
                    Swatch(
                        label = preset.label,
                        color = previews[preset] ?: Color(preset.seed),
                        seedColor = Color(preset.seed),
                        preset = preset,
                    )
                )
            }
        }
    swatches.chunked(SWATCHES_PER_ROW).forEach { row ->
        Row(
            horizontalArrangement = Arrangement.spacedBy(SWATCH_GAP),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        ) {
            row.forEach { swatch ->
                AccentSwatch(
                    label = swatch.label,
                    color = swatch.color,
                    seedColor = swatch.seedColor,
                    selected = if (swatch.preset == null) state.fromWallpaper else state.preset == swatch.preset,
                    onClick = {
                        if (swatch.preset == null) {
                            SystemAccent.applyWallpaper(context, state.style)
                        } else {
                            SystemAccent.applyPreset(context, swatch.preset, state.style)
                        }
                    },
                )
            }
        }
    }
    Spacer(Modifier.size(12.dp))
    HorizontalDivider()

    SectionLabel(stringResource(R.string.settings_style_label))
    AccentStyle.entries.chunked(SWATCHES_PER_ROW).forEach { row ->
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
        ) {
            row.forEach { style ->
                FilterChip(
                    selected = state.style == style,
                    onClick = { applyStyle(context, style) },
                    label = { Text(style.label) },
                )
            }
        }
    }
    Spacer(Modifier.size(12.dp))
    HorizontalDivider()

    SectionLabel(stringResource(R.string.settings_theme_label))
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
    ) {
        ThemeMode.entries.forEach { entry ->
            FilterChip(
                selected = mode == entry,
                onClick = { SystemAccent.setThemeMode(context, entry) },
                label = { Text(entry.label) },
            )
        }
    }
    Spacer(Modifier.size(12.dp))
}

/**
 * Put a palette style in force.
 *
 * The style lives in the same settings blob as the colour, so changing it keeps the
 * accent the user picked: only the style is written back.
 */
private fun applyStyle(context: android.content.Context, style: AccentStyle) {
    val state = SystemAccent.state.value
    if (state.preset != null) {
        SystemAccent.applyPreset(context, state.preset, style)
    } else {
        SystemAccent.applyWallpaper(context, style)
    }
}

/** A small heading above a group of rows. */
@Composable
internal fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
    )
}

/**
 * One accent swatch: the seed colour in a circle, with the name under it.
 *
 * The selection is a ring, not a tick: a tick needs an icon the shell does not carry, and
 * a ring reads the same way at the size a swatch is drawn.
 */
@Composable
private fun AccentSwatch(
    label: String,
    color: Color,
    seedColor: Color?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
            Modifier.width(SWATCH_CELL_WIDTH)
                .padding(vertical = 6.dp)
                .clickable(onClick = onClick)
                .semantics { contentDescription = label },
    ) {
        Box(
            modifier =
                Modifier.size(SWATCH_SIZE)
                    .clip(CircleShape)
                    .background(color)
                    .border(
                        width = if (selected) 3.dp else 1.dp,
                        color =
                            if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                        shape = CircleShape,
                    ),
        ) {
            // The seed the palette was built from, as a dot in the corner. Two seeds can
            // be close enough in hue that their palettes are hard to tell apart, and the
            // seed is the thing the user picks.
            if (seedColor != null) {
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.BottomEnd)
                            .padding(3.dp)
                            .size(SWATCH_SEED_SIZE)
                            .clip(CircleShape)
                            .background(seedColor)
                            .border(
                                width = 2.dp,
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                shape = CircleShape,
                            ),
                )
            }
        }
        Spacer(Modifier.size(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
    }
}

/**
 * One swatch in the grid: the colour it draws and the preset it picks, if any.
 *
 * The wallpaper's own colours are a choice with no preset behind them, so the preset is
 * null for that one and the swatch is not looked up by name.
 */
private data class Swatch(
    val label: String,
    /** The palette's primary: what the system will wear. */
    val color: Color,
    /** The seed the palette is built from, drawn as a dot; null for the wallpaper. */
    val seedColor: Color?,
    val preset: AccentPreset?,
)

/** How many swatches sit on one row. */
private const val SWATCHES_PER_ROW = 3

/** The gap between two swatches. */
private val SWATCH_GAP = 12.dp

/** The diameter of a swatch. */
private val SWATCH_SIZE = 44.dp

/** The seed dot in the corner of a swatch. */
private val SWATCH_SEED_SIZE = 14.dp

/** The width a swatch and its label take. */
private val SWATCH_CELL_WIDTH = 88.dp
