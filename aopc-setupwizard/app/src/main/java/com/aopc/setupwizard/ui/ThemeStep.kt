package com.aopc.setupwizard.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.aopc.setupwizard.R
import com.aopc.setupwizard.model.Accent
import com.aopc.setupwizard.model.Theme
import com.aopc.setupwizard.model.Wallpaper

/**
 * The third screen: the theme and the wallpaper.
 *
 * The theme is applied to the wizard itself the moment it is picked, so the
 * screen the person is looking at changes with the choice -- which is the
 * only honest way to show what "dark" means on this device.
 *
 * The two wallpapers are the two pictures the port ships, and the person
 * picks one by clicking it: the first one is the one that is chosen to begin
 * with, and the chosen one carries the frame and the tick.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThemeStep(
    theme: Theme,
    accent: Accent,
    wallpaper: Wallpaper,
    onTheme: (Theme) -> Unit,
    onAccent: (Accent) -> Unit,
    onWallpaper: (Wallpaper) -> Unit,
    onBack: () -> Unit,
    onNext: () -> Unit,
) {
    WizardFrame(
        title = stringResource(R.string.theme_title),
        subtitle = stringResource(R.string.theme_subtitle),
        onBack = onBack,
        action = { WizardButton(stringResource(R.string.next), onNext) },
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            ChoiceCard {
                SectionLabel(stringResource(R.string.theme_section))
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    SegmentedButton(
                        shape = SegmentedButtonDefaults.itemShape(
                            index = 0,
                            count = 2,
                            baseShape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
                        ),
                        selected = theme == Theme.LIGHT,
                        onClick = { onTheme(Theme.LIGHT) },
                    ) {
                        Text(stringResource(R.string.theme_light))
                    }
                    SegmentedButton(
                        shape = SegmentedButtonDefaults.itemShape(
                            index = 1,
                            count = 2,
                            baseShape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
                        ),
                        selected = theme == Theme.DARK,
                        onClick = { onTheme(Theme.DARK) },
                    ) {
                        Text(stringResource(R.string.theme_dark))
                    }
                }
            }

            ChoiceCard {
                SectionLabel(stringResource(R.string.accent_section))
                AccentRow(accent = accent, onAccent = onAccent)
            }

            ChoiceCard {
                SectionLabel(stringResource(R.string.wallpaper_section))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    WallpaperChoice(
                        label = stringResource(R.string.wallpaper_one),
                        asset = "wallpapers/dark.jpg",
                        chosen = wallpaper == Wallpaper.DARK,
                        onClick = { onWallpaper(Wallpaper.DARK) },
                        modifier = Modifier.weight(1f),
                    )
                    WallpaperChoice(
                        label = stringResource(R.string.wallpaper_two),
                        asset = "wallpapers/light.jpg",
                        chosen = wallpaper == Wallpaper.LIGHT,
                        onClick = { onWallpaper(Wallpaper.LIGHT) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/**
 * The five accent colours, as five circles.
 *
 * The circle is the seed colour itself, not a picture of the palette the seed
 * will produce: the platform builds the whole scheme from the seed, and the
 * scheme is the platform's business. The chosen one carries the ring and the
 * tick.
 */
@Composable
private fun AccentRow(accent: Accent, onAccent: (Accent) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Accent.entries.forEach { option ->
            AccentSwatch(
                label = stringResource(accentLabel(option)),
                seed = option.seed,
                chosen = option == accent,
                onClick = { onAccent(option) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * One accent colour: the circle, and the name under it.
 *
 * The name is under the circle rather than in it, so the circle stays a
 * circle: the name of a colour inside the colour itself is unreadable in the
 * light half of the palette.
 */
@Composable
private fun AccentSwatch(
    label: String,
    seed: Int,
    chosen: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .selectable(selected = chosen, onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(Color(seed))
                .border(
                    width = if (chosen) 4.dp else 0.dp,
                    color = MaterialTheme.colorScheme.onSurface,
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (chosen) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(32.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * The name of an accent colour.
 *
 * A plain function and not a composable, because the last screen's summary
 * wants the name too and it is not a composable.
 */
internal fun accentLabel(accent: Accent): Int = when (accent) {
    Accent.PURPLE -> R.string.accent_purple
    Accent.BLUE -> R.string.accent_blue
    Accent.GREEN -> R.string.accent_green
    Accent.AMBER -> R.string.accent_amber
    Accent.RED -> R.string.accent_red
}

/**
 * One wallpaper, as a picture the person clicks.
 *
 * The chosen one carries the frame in the primary colour and a tick; the
 * other one is plain.
 */
@Composable
private fun WallpaperChoice(
    label: String,
    asset: String,
    chosen: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val preview = rememberWallpaper(asset)
    Card(
        onClick = onClick,
        modifier = modifier,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        border = if (chosen) {
            BorderStroke(3.dp, MaterialTheme.colorScheme.primary)
        } else {
            null
        },
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (preview != null) {
                    Image(
                        bitmap = preview,
                        contentDescription = label,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                if (chosen) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
    }
}

/**
 * The wallpaper the choice shows.
 *
 * The images travel inside the APK, and a tree that was staged without them
 * must not crash the wizard: the choice shows an empty box instead.
 */
@Composable
private fun rememberWallpaper(assetName: String): ImageBitmap? {
    val context = LocalContext.current
    return remember(assetName) {
        try {
            context.assets.open(assetName).use { stream ->
                BitmapFactory.decodeStream(stream)?.asImageBitmap()
            }
        } catch (e: Exception) {
            null
        }
    }
}
