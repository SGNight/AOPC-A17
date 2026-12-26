package com.aopc.keymapper

/*
 * The screens live in ui/ but keep the app's own package on purpose.
 *
 * The engine, the wire format, the palette and the overlay are package-private, and the
 * screens read all of them. Making five classes public to satisfy a directory name would be
 * the worse trade; the package is what Java's access rules follow, not the folder.
 */

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * One slider: the name on the left, the value on the right, the track under them.
 *
 * <p>The app has sliders in two places -- the editor's cards and the overlay's panel and
 * sheets -- and they are the same control with the same numbers, so they are one control
 * here. The overlay's own sliders were a hand-drawn `SeekBar`, and the
 * editor's were Material's; after this there is one Material slider and both halves use it,
 * so a change to the look is a change to both.
 *
 * <p>The track is **continuous**: Material's `Slider` draws a tick for every step, and the
 * sensitivity slider has ninety-eight of them -- so the track came out as a dotted line
 * rather than a track. That was measured on the port on 2026-11-17, and it is worse than
 * the hand-drawn `SeekBar` this replaced. Material's own answer for a fine-grained control
 * is the continuous slider, and the whole number comes from the app: the thumb's value is
 * rounded to the nearest whole position, so the player still gets ninety-eight stops and
 * the track is still a track.
 *
 * <p>The thumb's position is kept here and not read back from the mapper, because the value
 * that is committed when the user lets go has to be the last one the drag reached -- the
 * mapper's own number is one recomposition behind.
 *
 * <p>The number that arrives from outside -- the engine's own sensitivity, or the one the
 * "Match the mouse" button set -- reaches the thumb through the effect below. It does not
 * do that while the player is dragging: the thumb belongs to the finger then, and a value
 * that arrives mid-drag would pull it back under the finger.
 *
 * @param label the name of what the slider sets.
 * @param value the position the slider holds now.
 * @param valueRange the two ends of the slider.
 * @param onChange the thumb moved: the number is written, and the value is not settled yet.
 * @param onRelease the user let go: this is when the change is worth saving.
 * @param readout what the value is called, if the slider shows it. It is a function of the
 *        position, so the number follows the thumb while the player drags.
 */
@Composable
fun AopcSlider(
    label: String,
    value: Int,
    valueRange: ClosedFloatingPointRange<Float>,
    onChange: (Int) -> Unit,
    onRelease: (Int) -> Unit = {},
    readout: ((Int) -> String)? = null,
) {
    var held by remember { mutableStateOf(value) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(value) {
        if (!dragging) {
            held = value
        }
    }
    Column {
        Row {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (readout != null) {
                Text(
                    text = readout(held),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
        Slider(
            value = held.toFloat(),
            onValueChange = {
                dragging = true
                // The nearest whole position, and not the one below: the hand-drawn
                // SeekBar this replaced snapped to the nearest, and a value that rounds
                // down leaves the last step out of reach.
                held = it.roundToInt()
                onChange(held)
            },
            onValueChangeFinished = {
                dragging = false
                onRelease(held)
            },
            valueRange = valueRange,
            // The continuous slider: no ticks, and the whole number comes from the app.
            steps = 0,
        )
    }
}
