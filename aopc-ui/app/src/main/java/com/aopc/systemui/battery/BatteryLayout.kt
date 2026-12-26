// Copyright (C) 2026 The BoringDroid Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
package com.aopc.systemui.battery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import com.aopc.systemui.PluginComposeView
import com.aopc.systemui.taskbar.TaskbarState
import com.aopc.systemui.theme.AopcMaterialTheme
import java.util.Locale

private const val ID = "com.android.systemui:id/"

/**
 * Battery detail rows. Every value comes from [TaskbarState]'s ACTION_BATTERY_CHANGED feed, the
 * same broadcast that drives the tray readout, so the panel cannot disagree with the dock.
 *
 * The panel is a Material 3 surface: the readings are list items on it and the charge level is
 * Material's own progress bar, so the numbers read the way the rest of the shell reads.
 */
class BatteryLayout(context: android.content.Context, private val state: TaskbarState) :
    PluginComposeView(context) {

    @Composable
    override fun Content() {
        AopcMaterialTheme {
            val percent by state.batteryPercent.collectAsState()
            val charging by state.batteryCharging.collectAsState()
            val voltageMv by state.batteryVoltageMv.collectAsState()
            val temperatureC by state.batteryTemperatureC.collectAsState()
            val health by state.batteryHealth.collectAsState()
            // Not a flow any more: the value never changes, see TaskbarState.
            val minutes = state.batteryMinutesRemaining
            val colors = MaterialTheme.colorScheme

            Surface(
                modifier = Modifier.fillMaxSize(),
                color = colors.surfaceContainer,
                // The window clips this panel to its own 12dp outline, so the surface carries
                // the same radius the window draws around it.
                shape = MaterialTheme.shapes.medium,
            ) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(20.dp),
                    // Same outer padding and section gap as ActionCenterLayout: the two panels open
                    // from the same dock and must not read as differently sized.
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "$percent%",
                            style = MaterialTheme.typography.displaySmall,
                            color = colors.onSurface,
                            modifier =
                                Modifier.semantics {
                                    testTagsAsResourceId = true
                                    testTag = ID + "battery_panel_percent"
                                },
                        )
                        Text(
                            text = if (charging) "Charging" else "On battery",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            modifier =
                                Modifier.semantics {
                                    testTagsAsResourceId = true
                                    testTag = ID + "battery_panel_charging"
                                },
                        )
                    }
                    // The charge level, as Material's own progress bar. The value is the level
                    // the battery broadcast reports, clamped: a kernel that reports more than a
                    // full charge must not draw a bar past its end.
                    LinearProgressIndicator(
                        progress = { percent.coerceIn(0, 100) / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    HorizontalDivider(color = colors.outlineVariant)
                    // "n/a" rather than a blank or a wrong zero: these extras are optional in
                    // ACTION_BATTERY_CHANGED and a laptop kernel may omit any of them.
                    BatteryRow("Voltage", voltageMv.takeIf { it > 0 }?.let { "%.2f V".format(Locale.US, it / 1000f) })
                    BatteryRow("Health", health)
                    BatteryRow(
                        "Temperature",
                        temperatureC.takeIf { !it.isNaN() }?.let { "%.1f °C".format(Locale.US, it) },
                    )
                    BatteryRow(
                        "Time to full",
                        minutes?.takeIf { it > 0 }?.let { formatMinutes(it) },
                    )
                }
            }
        }
    }

    private fun formatMinutes(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h > 0 && m > 0 -> "${h}h ${m}m"
            h > 0 -> "${h}h"
            else -> "${m}m"
        }
    }
}

/**
 * One reading: what it is, and what it reads.
 *
 * A Material 3 list item: the name is the headline and the value is the trailing content, so
 * every value in the panel lines up at the right-hand edge.
 */
@Composable
private fun BatteryRow(label: String, value: String?) {
    val colors = MaterialTheme.colorScheme
    ListItem(
        headlineContent = {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = colors.onSurfaceVariant,
            )
        },
        trailingContent = {
            Text(
                text = value ?: "n/a",
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface,
            )
        },
        // The row sits on the panel's own surface, so it does not paint a second one.
        colors = ListItemDefaults.colors(containerColor = colors.surfaceContainer),
    )
}
