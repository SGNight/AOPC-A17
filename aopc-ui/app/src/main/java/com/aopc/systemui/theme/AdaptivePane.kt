// Copyright (C) 2026 The BoringDroid Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
package com.aopc.systemui.theme

import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffold
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffoldDefaults
import androidx.compose.material3.adaptive.layout.PaneScaffoldDirective
import androidx.compose.material3.adaptive.layout.ThreePaneScaffoldDestinationItem
import androidx.compose.material3.adaptive.layout.ThreePaneScaffoldPaneScope
import androidx.compose.material3.adaptive.layout.ThreePaneScaffoldRole
import androidx.compose.material3.adaptive.layout.calculateThreePaneScaffoldValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Material 3 adaptive layout for the shell's floating panels.
 *
 * The tree ships `androidx.compose.material3:material3-adaptive-layout` **1.3.0-alpha09**, which
 * is Material's own answer for large screens: a pane scaffold that splits a surface into a list
 * pane and a detail pane, and reflows it when the space runs out.
 *
 * **A panel is not an Activity.** There is no `WindowMetricsCalculator` to ask and no activity
 * window to measure -- a panel is an overlay window whose size the port itself asks for. So the
 * size class comes from the width the panel was given, in dp. That is also the right answer: a
 * panel that is 420dp wide behaves like a compact window even on a 1920dp display, because the
 * pane split is about the panel, not about the display behind it.
 *
 * **The directive is built here, not through `calculatePaneScaffoldDirective`.** That function
 * reads `WindowAdaptiveInfo.windowSizeClass.minWidth`, and the `androidx.window:window-core` the
 * tree ships (**1.6.0-alpha02**) has no such property -- the adaptive library was compiled against
 * a newer window-core. Calling it would throw `NoSuchMethodError` the first time a panel opened.
 * `PaneScaffoldDirective`'s own constructor is self-contained, so building it directly keeps the
 * incompatible call out of the picture entirely.
 */
private object AopcAdaptive {

    /**
     * Material's medium-width breakpoint, in dp.
     *
     * Material's own rule gives one pane below it and two above it. The shell's panels are
     * desktop flyouts, and the library ships
     * `calculatePaneScaffoldDirectiveWithTwoPanesOnMediumWidth` for exactly that case, so the
     * second pane starts here rather than at the expanded breakpoint.
     */
    val MediumWidth: Dp = 600.dp

    /**
     * The pane directive for a panel of [widthDp].
     *
     * One pane below [MediumWidth], two above it, with Material's 24dp gutter between them.
     */
    @OptIn(ExperimentalMaterial3AdaptiveApi::class)
    fun directive(widthDp: Dp): PaneScaffoldDirective {
        val twoPanes = widthDp >= MediumWidth
        return PaneScaffoldDirective(
            maxHorizontalPartitions = if (twoPanes) 2 else 1,
            horizontalPartitionSpacerSize = if (twoPanes) 24.dp else 0.dp,
            maxVerticalPartitions = 1,
            verticalPartitionSpacerSize = 0.dp,
            // Material's own preferred pane width. The library keeps its default in an
            // internal constant, so the number is written out here.
            defaultPanePreferredWidth = 360.dp,
            excludedBounds = emptyList(),
        )
    }
}

/**
 * Material 3's list-detail pane scaffold, for one of the shell's panels.
 *
 * The list pane is on the left, the detail pane on the right, and the two are separated by
 * Material's 24dp gutter. When the panel is too narrow for both, the **list** is what stays --
 * the list is passed as the scaffold's current destination, so it takes the single partition and
 * the detail pane is adapted away. That is Material's own list-detail behaviour: a compact
 * list-detail shows the list, and the detail is what you get when there is room for it.
 *
 * @param panelWidthDp the width of the panel in dp, which is what the size class is taken from.
 * @param listPane the list: the grid, the agenda, the controls.
 * @param detailPane the detail: what the list item is about.
 * @param extraPane the optional third pane, which is hidden unless there is room for it.
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
fun AopcListDetailPaneScaffold(
    panelWidthDp: Dp,
    listPane: @Composable ThreePaneScaffoldPaneScope.() -> Unit,
    detailPane: @Composable ThreePaneScaffoldPaneScope.() -> Unit,
    modifier: Modifier = Modifier,
    extraPane: (@Composable ThreePaneScaffoldPaneScope.() -> Unit)? = null,
) {
    val directive = remember(panelWidthDp) { AopcAdaptive.directive(panelWidthDp) }
    val value =
        remember(directive) {
            calculateThreePaneScaffoldValue(
                maxHorizontalPartitions = directive.maxHorizontalPartitions,
                adaptStrategies = ListDetailPaneScaffoldDefaults.adaptStrategies(),
                // The list is the current destination, so it takes the partition when there is
                // only one. Without this the detail pane would take it, and a narrow panel
                // would show the detail with no list to have got there from.
                currentDestination =
                    ThreePaneScaffoldDestinationItem<Unit>(ThreePaneScaffoldRole.Secondary),
            )
        }
    ListDetailPaneScaffold(
        directive = directive,
        value = value,
        listPane = listPane,
        detailPane = detailPane,
        modifier = modifier,
        extraPane = extraPane,
    )
}
