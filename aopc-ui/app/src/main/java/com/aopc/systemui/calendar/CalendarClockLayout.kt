// Copyright (C) 2026 The BoringDroid Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
package com.aopc.systemui.calendar

import com.aopc.systemui.PluginComposeView
import android.content.Context
import android.text.format.DateFormat
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aopc.systemui.theme.AopcListDetailPaneScaffold
import com.aopc.systemui.theme.AopcMaterialTheme
import com.aopc.systemui.R
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.delay

/**
 * Compose-based Calendar & Clock panel (M5.5) per the M3 Expressive design. Mirrors
 * `.bd-calendar` in `project/BoringdroidSystemUI.html`:
 *  - Big time + long-date header (`.cal-clock`).
 *  - Month header with prev/next chevrons (`.cal-head`).
 *  - 7-column day grid with dow labels, today highlight, event dot (`.cal-grid`).
 *  - The agenda for the selected day (`.cal-agenda`) backed by [CalendarEventFeed].
 *
 * The two lower parts are Material 3's **list-detail layout** (see
 * [AopcListDetailPaneScaffold]): the month grid is the LIST pane (with the month header,
 * which belongs to the grid), and the agenda is the DETAIL pane. The grid is the list, so it
 * is what a narrow panel keeps -- a compact calendar panel is a month picker, which is the
 * right fallback.
 *
 * Event data flows from [CalendarEventLoader] → [CalendarEventFeed.flow]; the loader is owned
 * by [CalendarClockWindow] so the panel itself stays hermetic to recomposition.
 */
@OptIn(ExperimentalComposeUiApi::class)
class CalendarClockLayout(
    context: Context,
    /**
     * The panel's own width in dp.
     *
     * A panel is an overlay window, not an Activity: there is no window metrics to ask, so the
     * pane scaffold's size class comes from the width the panel was given.
     */
    private val panelWidthDp: Dp,
    /**
     * Called with the first-of-month timestamp of the month the panel is showing.
     *
     * The panel asks for the events of the month it displays, so the query follows the
     * month navigation instead of staying on the month the panel opened on.
     */
    private val onMonthAnchorChanged: (Long) -> Unit,
) : FrameLayout(context) {
    private val composeView =
        PluginComposeView(context) {
            AopcMaterialTheme { CalendarClockPanel(panelWidthDp, onMonthAnchorChanged) }
        }

    init {
        composeView.layoutParams =
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        addView(composeView)
    }
}

/**
 * Compose writes the raw testTag into `AccessibilityNodeInfo.setViewIdResourceName` when
 * `testTagsAsResourceId = true`. Prefix every testTag with `pkg:id/` so UiAutomator's
 * `By.res(pkg, id)` matches — same convention as the taskbar / action center.
 */
private const val ID = "com.android.systemui:id/"

@Composable
@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3AdaptiveApi::class)
private fun CalendarClockPanel(
    panelWidthDp: Dp,
    onMonthAnchorChanged: (Long) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    // The selected month is stored as the first-of-month timestamp; month navigation mutates it.
    var monthAnchor by remember {
        mutableStateOf(startOfMonth(System.currentTimeMillis()))
    }
    // The day the agenda is about. It starts at today, so the panel opens on today's agenda,
    // and it follows the grid: a tap on a day is what the detail pane is about.
    var selectedDay by remember {
        mutableStateOf(CalendarGridHelpers.startOfDay(System.currentTimeMillis()))
    }
    // The month the user is looking at drives the query. Without this the panel held the
    // events of the month it opened on for as long as it was open, so every other month
    // showed an empty agenda and no dots -- which reads as a data problem and is a code
    // problem.
    LaunchedEffect(monthAnchor) { onMonthAnchorChanged(monthAnchor) }
    val today = remember { CalendarGridHelpers.startOfDay(System.currentTimeMillis()) }
    // A selection that belongs to another month is not shown by this month's grid, so the
    // grid falls back to today when today is in it, and to the first of the month otherwise.
    val selected =
        remember(monthAnchor, selectedDay, today) {
            val chosen = CalendarGridHelpers.startOfDay(selectedDay)
            when {
                monthOf(chosen) == monthOf(monthAnchor) -> chosen
                monthOf(today) == monthOf(monthAnchor) -> today
                else -> startOfMonth(monthAnchor)
            }
        }
    Surface(
        modifier =
            Modifier.fillMaxSize().semantics {
                testTagsAsResourceId = true
                testTag = ID + "calendar_clock_panel"
            },
        color = colors.surface,
        // See ActionCenterLayout: `large` (16dp) aligns the panel's outer edge with the
        // inner tiles and matches the design's compact panel rounding.
        shape = MaterialTheme.shapes.large,
        tonalElevation = 3.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            CalendarClockHeader()
            AopcListDetailPaneScaffold(
                panelWidthDp = panelWidthDp,
                modifier = Modifier.weight(1f),
                // The list pane: the month grid, with the month header that drives it.
                listPane = {
                    Column(modifier = Modifier.fillMaxSize()) {
                        MonthHeader(
                            monthAnchor = monthAnchor,
                            onPrev = { monthAnchor = CalendarGridHelpers.shiftMonth(monthAnchor, -1) },
                            onNext = { monthAnchor = CalendarGridHelpers.shiftMonth(monthAnchor, +1) },
                        )
                        MonthGrid(
                            monthAnchor = monthAnchor,
                            selectedDay = selected,
                            onSelect = { selectedDay = it },
                        )
                    }
                },
                // The detail pane: the agenda of the selected day.
                detailPane = {
                    AgendaList(selectedDay = selected, modifier = Modifier.fillMaxSize())
                },
            )
        }
    }
}

@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun CalendarClockHeader() {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    // Tick every 30 s — same cadence as the action center clock; the panel is transient and the
    // worst-case HH:mm skew is half a minute.
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(30_000L)
        }
    }
    val context = LocalContext.current
    val timeFormat = remember(context) { DateFormat.getTimeFormat(context) }
    val dateFormat = remember(context) { DateFormat.getLongDateFormat(context) }
    val date = remember(now) { Date(now) }
    Column(
        modifier =
            Modifier.fillMaxWidth().semantics {
                testTagsAsResourceId = true
                testTag = ID + "calendar_clock_header"
            }
    ) {
        Text(
            text = timeFormat.format(date),
            style = MaterialTheme.typography.displayLarge,
            fontWeight = FontWeight.W500,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = dateFormat.format(date),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun MonthHeader(monthAnchor: Long, onPrev: () -> Unit, onNext: () -> Unit) {
    val monthFormat = remember { SimpleDateFormat("MMMM yyyy", Locale.getDefault()) }
    Row(
        modifier =
            Modifier.fillMaxWidth().semantics {
                testTagsAsResourceId = true
                testTag = ID + "calendar_month_header"
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onPrev,
            modifier =
                Modifier.semantics {
                    testTagsAsResourceId = true
                    testTag = ID + "calendar_prev_month"
                },
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_chevron_start),
                contentDescription = stringResource(R.string.calendar_previous_month_description),
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(24.dp),
            )
        }
        Text(
            text = monthFormat.format(Date(monthAnchor)),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier =
                Modifier.weight(1f).semantics {
                    testTagsAsResourceId = true
                    testTag = ID + "calendar_month_label"
                },
        )
        IconButton(
            onClick = onNext,
            modifier =
                Modifier.semantics {
                    testTagsAsResourceId = true
                    testTag = ID + "calendar_next_month"
                },
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_chevron_end),
                contentDescription = stringResource(R.string.calendar_next_month_description),
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun MonthGrid(
    monthAnchor: Long,
    selectedDay: Long,
    onSelect: (Long) -> Unit,
) {
    val events by CalendarEventFeed.flow.collectAsState()
    val gridStart = remember(monthAnchor) { CalendarGridHelpers.monthGridStart(monthAnchor) }
    // The 42 day starts, computed with the calendar rather than by adding 24 hours: a DST
    // change inside the month made the fixed step repeat one date and skip the next.
    val gridDays =
        remember(monthAnchor) {
            CalendarGridHelpers.startOfDays(gridStart, CalendarGridHelpers.GRID_DAYS)
        }
    val eventDaySet =
        remember(events) {
            events.asSequence().map { CalendarGridHelpers.startOfDay(it.beginMillis) }.toHashSet()
        }
    val today = remember(monthAnchor) { CalendarGridHelpers.startOfDay(System.currentTimeMillis()) }
    val selectedMonth = remember(monthAnchor) { monthOf(monthAnchor) }
    val dowLabels = remember { buildDowLabels() }
    Column(
        modifier =
            Modifier.fillMaxWidth().semantics {
                testTagsAsResourceId = true
                testTag = ID + "calendar_grid"
            },
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            dowLabels.forEach { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f).padding(vertical = 6.dp),
                )
            }
        }
        // 6 weeks × 7 days. Hard-coding the 42-cell grid avoids nested LazyGrid inside the
        // non-scrolling panel Column (which would need explicit height constraints).
        for (week in 0 until 6) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                for (dow in 0 until 7) {
                    val dayMillis = gridDays[week * 7 + dow]
                    DayCell(
                        dayMillis = dayMillis,
                        inSelectedMonth = monthOf(dayMillis) == selectedMonth,
                        isToday = dayMillis == today,
                        isSelected = dayMillis == selectedDay,
                        hasEvent = eventDaySet.contains(dayMillis),
                        onClick = { onSelect(dayMillis) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/**
 * One day of the month grid.
 *
 * A Material 3 surface that is the button: the selected day wears the primary container, the
 * day outside the month is drawn in the muted variant colour, and a day with an event gets
 * the dot underneath, the way a date picker marks one.
 */
@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun DayCell(
    dayMillis: Long,
    inSelectedMonth: Boolean,
    isToday: Boolean,
    isSelected: Boolean,
    hasEvent: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val day = remember(dayMillis) { dayOfMonth(dayMillis) }
    val textColor =
        when {
            isSelected -> colors.onPrimaryContainer
            !inSelectedMonth -> colors.onSurfaceVariant.copy(alpha = 0.38f)
            isToday -> colors.primary
            else -> colors.onSurface
        }
    // The click is a plain `Modifier.clickable` and not the clickable `Surface`: Material's
    // clickable surface enforces a 48dp minimum, and seven of those do not fit the pane, so
    // the grid would overflow. The ripple is still Material's own -- it comes from the
    // indication the theme installs.
    Surface(
        modifier =
            modifier.aspectRatio(1f).clickable { onClick() }.clearAndSetSemantics {
                testTagsAsResourceId = true
                testTag = ID + "cal_day_$day"
                contentDescription =
                    buildString {
                        append("Day ")
                        append(day)
                        if (isToday) append(" today")
                        if (isSelected) append(" selected")
                        if (hasEvent) append(" has event")
                    }
            },
        shape = CircleShape,
        color = if (isSelected) colors.primaryContainer else Color.Transparent,
        contentColor = textColor,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = day.toString(),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (isToday || isSelected) FontWeight.Bold else FontWeight.Medium,
            )
            if (hasEvent) {
                Box(
                    modifier =
                        Modifier.align(Alignment.BottomCenter)
                            .padding(bottom = 4.dp)
                            .size(4.dp)
                            .clip(CircleShape)
                            .background(if (isSelected) colors.onPrimaryContainer else colors.primary)
                )
            }
        }
    }
}

@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun AgendaList(selectedDay: Long, modifier: Modifier = Modifier) {
    val events by CalendarEventFeed.flow.collectAsState()
    val context = LocalContext.current
    val today = remember { CalendarGridHelpers.startOfDay(System.currentTimeMillis()) }
    val dayStart = remember(selectedDay) { CalendarGridHelpers.startOfDay(selectedDay) }
    val dayEnd = remember(dayStart) { CalendarGridHelpers.endOfDay(dayStart) }
    val dayEvents =
        remember(events, dayStart, dayEnd) {
            events.filter {
                // An instance belongs to the day if it overlaps [dayStart, dayEnd).
                it.beginMillis < dayEnd && it.endMillis > dayStart
            }
        }
    val isToday = dayStart == today
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text =
                if (isToday) "Today's agenda"
                else DateFormat.getMediumDateFormat(context).format(Date(dayStart)),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(vertical = 4.dp),
        )
        LazyColumn(
            modifier =
                Modifier.fillMaxWidth().weight(1f).semantics {
                    testTagsAsResourceId = true
                    testTag = ID + "calendar_agenda"
                },
            contentPadding = PaddingValues(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (dayEvents.isEmpty()) {
                item { AgendaEmpty(isToday) }
            } else {
                items(dayEvents, key = { it.instanceId }) { event -> AgendaRow(event) }
            }
        }
    }
}

@Composable
private fun AgendaEmpty(isToday: Boolean) {
    Surface(
        modifier =
            Modifier.fillMaxWidth().semantics {
                testTagsAsResourceId = true
                testTag = ID + "calendar_agenda_empty"
            },
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = MaterialTheme.shapes.large,
    ) {
        Text(
            text = if (isToday) "No events today" else "No events",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp),
        )
    }
}

/** One event of the agenda, as a Material 3 list item. */
@Composable
private fun AgendaRow(event: CalendarEvent) {
    val colors = MaterialTheme.colorScheme
    val dot =
        remember(event.colorArgb) {
            event.colorArgb?.let { Color(it or 0xFF000000.toInt()) } ?: Color.Unspecified
        }
    val timeLabel = remember(event.beginMillis, event.endMillis, event.allDay) { timeLabel(event) }
    ListItem(
        headlineContent = {
            Text(
                text = event.title ?: "(No title)",
                style = MaterialTheme.typography.titleSmall,
                color = colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier.semantics {
                        testTagsAsResourceId = true
                        testTag = ID + "agenda_item_title"
                    },
            )
        },
        supportingContent = {
            Text(
                text = timeLabel,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier =
                    Modifier.semantics {
                        testTagsAsResourceId = true
                        testTag = ID + "agenda_item_time"
                    },
            )
        },
        leadingContent = {
            Box(
                modifier =
                    Modifier.padding(top = 6.dp)
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(if (dot == Color.Unspecified) colors.primary else dot)
            )
        },
        colors = ListItemDefaults.colors(containerColor = colors.surfaceContainerHigh),
        modifier = Modifier.fillMaxWidth(),
    )
}

private fun timeLabel(event: CalendarEvent): String {
    if (event.allDay) return "All day"
    val fmt = SimpleDateFormat("h:mm a", Locale.getDefault())
    return "${fmt.format(Date(event.beginMillis))} – ${fmt.format(Date(event.endMillis))}"
}

private fun startOfMonth(millis: Long): Long {
    val cal = Calendar.getInstance(TimeZone.getDefault())
    cal.timeInMillis = millis
    cal.set(Calendar.DAY_OF_MONTH, 1)
    cal.set(Calendar.HOUR_OF_DAY, 0)
    cal.set(Calendar.MINUTE, 0)
    cal.set(Calendar.SECOND, 0)
    cal.set(Calendar.MILLISECOND, 0)
    return cal.timeInMillis
}

private fun monthOf(millis: Long): Int {
    val cal = Calendar.getInstance(TimeZone.getDefault())
    cal.timeInMillis = millis
    return cal.get(Calendar.YEAR) * 12 + cal.get(Calendar.MONTH)
}

private fun dayOfMonth(millis: Long): Int {
    val cal = Calendar.getInstance(TimeZone.getDefault())
    cal.timeInMillis = millis
    return cal.get(Calendar.DAY_OF_MONTH)
}

private fun buildDowLabels(): List<String> {
    // Sunday-first ordering matches CalendarGridHelpers.monthGridStart.
    val fmt = SimpleDateFormat("EEE", Locale.getDefault())
    val cal = Calendar.getInstance(TimeZone.getDefault())
    cal.set(Calendar.YEAR, 2024)
    cal.set(Calendar.MONTH, Calendar.JANUARY)
    cal.set(Calendar.DAY_OF_MONTH, 7) // a Sunday
    val labels = mutableListOf<String>()
    for (i in 0 until 7) {
        labels += fmt.format(cal.time).take(2)
        cal.add(Calendar.DAY_OF_MONTH, 1)
    }
    return labels
}
