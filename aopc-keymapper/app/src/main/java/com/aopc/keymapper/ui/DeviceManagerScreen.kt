package com.aopc.keymapper

/*
 * The Device Manager: the page that shows the port's identity and changes it.
 *
 * The page is Material 3 and the device's own colours: every colour comes from
 * MaterialTheme.colorScheme, so the page follows the Material You palette the way the
 * rest of the app does, and it is the same Material the rest of the app is made of.
 * The icons are Material's own (the core set, fifty-six glyphs in 804 KB, already in
 * the tree), and the three the core set does not carry -- import, export and the phone --
 * are the app's own drawables in Material's geometry.
 *
 * The screen draws and the activity decides: every parameter here is plain data or a
 * callback, and the screen holds no Context and does no IO of its own.
 *
 * **The page is two panes, because the screen is 1920 dp wide.**  A single column of
 * cards on a panel that wide gives every card two thousand pixels of empty paper and a
 * line of text in the corner of it, so the page is a list pane and a detail pane:
 *
 *   * the LEFT pane is what the player picks and what the player does -- the whole set
 *     of identities, and the actions;
 *   * the RIGHT pane is the identity that is chosen: its header, its ten names, and
 *     what an identity cannot fix.
 *
 * Everything in both panes is aligned to the left, and no box is given the whole width
 * of the screen: the detail pane's content is a column of its own, capped, so the
 * sections read as boxes on a page instead of bands across a wall.
 */

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * One identity the page can show.
 *
 * <p>The rows are the model's own -- the ten names, nine of them typed and the
 * fingerprint derived -- and the origin says where the identity came from.
 */
internal data class IdentityEntry(
    val name: String,
    val title: String,
    /** Where it came from: built-in, the player's own, captured, or made here. */
    val origin: String,
    val rows: List<IdentityRow>,
    /** "none" or "cpuinfo": what the identity needs beside it. */
    val needs: String,
    /** The GPU's own model, when the identity names one: "Adreno 730". */
    val gpuModel: String,
    /** The OpenGL vendor the identity tells the driver: "Qualcomm". */
    val glVendor: String,
    /** The OpenGL renderer the identity tells the driver: "Adreno (TM) 730". */
    val glRenderer: String,
    /** The tail of the GL version the identity tells the driver. */
    val glVersionSuffix: String,
    /** The guest's cpuinfo the identity carries, or nothing. */
    val cpuinfo: CpuinfoFacts?,
)

/**
 * The width the list pane takes.
 *
 * <p>The pane holds the names of the identities and the buttons that work on them, and
 * nothing else: a name is a line of text and a button is a line of text with an icon.
 * A pane wider than this would put the buttons a long way from the names they act on.
 */
private val LIST_PANE_DP = 520

/**
 * The width the detail pane's column is capped at.
 *
 * <p>The detail is a form: ten names, a platform line and a few notes. A form that runs
 * to the far edge of a 1920 dp panel puts a field's label two screens away from the
 * field, so the column stops here and the pane keeps the rest as margin.
 */
private val DETAIL_MAX_DP = 1040

/**
 * The width the label of a hardware line takes.
 *
 * <p>The label is a word and the value is a sentence, so the label gets a column of
 * its own and the values line up under each other.
 */
private val LABEL_WIDTH_DP = 140

/**
 * The width a field takes: what its own text needs, and not the width of the page.
 *
 * <p>The field has to hold its label as well as its value, and the label sits in the
 * box's corner -- so the wider of the two is what the box is measured against.
 */
private fun fieldWidth(label: String, value: String): Dp {
    val chars = maxOf(label.length, value.length)
    return (chars * 11 + 44).coerceIn(190, 620).dp
}

/** Where an identity came from. The page says it in the page's own words. */
internal object IdentityOrigin {
    const val BUILT_IN = "builtin"
    const val OWN = "own"
    const val CAPTURED = "captured"
    const val NEW = "new"

    /** The port's own identity: the default, and the one the revert puts back. */
    const val DEFAULT = "default"
}

/**
 * The Device Manager's page.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun DeviceManagerScreen(
    entries: List<IdentityEntry>,
    selected: String,
    catalogue: List<DeviceEntry>,
    platform: String,
    message: String?,
    busy: Boolean,
    onSelect: (String) -> Unit,
    onEdit: (String, String) -> Unit,
    onImport: () -> Unit,
    onExport: () -> Unit,
    onNew: (String) -> Unit,
    onApply: () -> Unit,
    onRevert: () -> Unit,
    onMessageShown: () -> Unit,
    onBack: () -> Unit,
) {
    val host = remember { SnackbarHostState() }
    var newOpen by remember { mutableStateOf(false) }

    // The message is shown once and then cleared by the activity, so the same text
    // twice in a row is two messages and not one.
    LaunchedEffect(message) {
        val text = message ?: return@LaunchedEffect
        host.showSnackbar(text)
        onMessageShown()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.dm_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back_desc),
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(host) },
    ) { padding ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            // The list pane: what the player picks, and what the player does.
            Column(
                modifier = Modifier
                    .width(LIST_PANE_DP.dp)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                IdentitiesSection(
                    entries = entries,
                    selected = selected,
                    onSelect = onSelect,
                    onImport = onImport,
                    onExport = onExport,
                    onNew = { newOpen = true },
                    busy = busy,
                )
            }

            VerticalDivider()

            // The detail pane: the identity that is chosen.
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
            ) {
                if (busy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                Column(
                    modifier = Modifier
                        .widthIn(max = DETAIL_MAX_DP.dp)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    val current = entries.firstOrNull { it.name == selected }
                    if (current == null) {
                        Text(
                            text = stringResource(R.string.dm_no_profile),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        IdentityHeaderCard(
                            current = current,
                            platform = platform,
                        )
                        ApplySection(
                            busy = busy,
                            onApply = onApply,
                            onRevert = onRevert,
                        )
                        NamesCard(
                            current = current,
                            onEdit = onEdit,
                        )
                        HardwareCard(current = current)
                        CannotFixCard()
                    }
                }
            }
        }
    }

    // The new identity: the catalogue's devices, and a build layer that never was.
    if (newOpen) {
        AlertDialog(
            onDismissRequest = { newOpen = false },
            title = { Text(stringResource(R.string.dm_new_title)) },
            text = {
                Column {
                    Text(
                        text = stringResource(R.string.dm_new_hint),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    for (entry in catalogue) {
                        ListItem(
                            headlineContent = { Text(entry.title) },
                            modifier = Modifier.selectable(
                                selected = false,
                                onClick = {
                                    newOpen = false
                                    onNew(entry.name)
                                },
                            ),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { newOpen = false }) {
                    Text(stringResource(R.string.dm_cancel))
                }
            },
        )
    }
}

/**
 * The identities: the whole set, and the two buttons that carry it in and out.
 *
 * <p>The set comes first, because the set is what the actions work on, and the
 * description says what the set is.  The identities are a list of choices, so they
 * are a list of Material list items with a radio button each -- one is chosen, and
 * the chosen one is the one that is in force.
 */
@Composable
private fun IdentitiesSection(
    entries: List<IdentityEntry>,
    selected: String,
    onSelect: (String) -> Unit,
    onImport: () -> Unit,
    onExport: () -> Unit,
    onNew: () -> Unit,
    busy: Boolean,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.dm_identities_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.dm_identities_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = onImport, enabled = !busy) {
                    Icon(
                        painter = painterResource(R.drawable.ic_import),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.dm_import_all),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                OutlinedButton(onClick = onExport, enabled = !busy) {
                    Icon(
                        painter = painterResource(R.drawable.ic_export),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.dm_export_all),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                FilledTonalButton(onClick = onNew, enabled = !busy) {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.dm_new),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
            Text(
                text = stringResource(R.string.dm_export_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider()
            for (entry in entries) {
                val chosen = entry.name == selected
                ListItem(
                    headlineContent = { Text(entry.title) },
                    supportingContent = { Text(originText(entry.origin)) },
                    leadingContent = {
                        RadioButton(selected = chosen, onClick = null)
                    },
                    colors = ListItemDefaults.colors(
                        containerColor = if (chosen) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            Color.Transparent
                        },
                    ),
                    modifier = Modifier.selectable(
                        selected = chosen,
                        role = Role.RadioButton,
                        onClick = { onSelect(entry.name) },
                    ),
                )
            }
        }
    }
}

/**
 * The two buttons that put the identity in force.
 *
 * <p>They are here and not in the list pane: they act on the identity the page is
 * showing, and the page shows it on the right.  Apply writes this one, and Revert
 * puts the default back -- the port's own identity, the one the list starts with.
 */
@Composable
private fun ApplySection(
    busy: Boolean,
    onApply: () -> Unit,
    onRevert: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(onClick = onApply, enabled = !busy) {
            Icon(
                Icons.Filled.Check,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.dm_apply),
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        OutlinedButton(onClick = onRevert, enabled = !busy) {
            Icon(
                Icons.Filled.Refresh,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.dm_revert),
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

/**
 * The identity that is chosen: what it is, and where it came from.
 *
 * <p>This is the header of the detail, so it carries the identity's own name and
 * the platform line -- the reason the identity cannot claim another Android version.
 */
@Composable
private fun IdentityHeaderCard(current: IdentityEntry, platform: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = current.title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = originText(current.origin),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider()
            // The platform line: the port's own, and the reason it cannot be
            // anything else.
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    Icons.Filled.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Column(modifier = Modifier.padding(start = 12.dp)) {
                    Text(
                        text = platform,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.dm_platform_why),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            // What the identity needs beside it.
            if (current.needs == "cpuinfo") {
                Row(verticalAlignment = Alignment.Top) {
                    Icon(
                        Icons.Filled.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = stringResource(R.string.dm_needs_cpuinfo),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(start = 12.dp),
                    )
                }
            }
        }
    }
}

/**
 * The ten names: nine of them typed, the tenth derived.
 *
 * <p>The fields wrap: each box is as wide as the name in it needs and no wider, and
 * the boxes pack to the left, so a short name gets a short box and the page reads
 * as a form rather than as a column of empty lines.
 */
@Composable
private fun NamesCard(current: IdentityEntry, onEdit: (String, String) -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.dm_names_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                for (row in current.rows) {
                    if (row.editable) {
                        val label = rowLabel(row.label)
                        OutlinedTextField(
                            value = row.value,
                            onValueChange = { onEdit(row.property, it) },
                            label = { Text(label) },
                            singleLine = true,
                            modifier = Modifier.width(fieldWidth(label, row.value)),
                        )
                    } else {
                        // The fingerprint is derived from the names above it, so it is
                        // shown and not typed: a typed fingerprint would be a way to
                        // make the table and the names disagree.
                        OutlinedTextField(
                            value = row.value,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text(rowLabel(row.label)) },
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            Text(
                text = stringResource(R.string.dm_row_derived),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * The hardware: the CPU, the GPU and the guest's cpuinfo.
 *
 * <p>These are the three things an identity says it runs on, and Apply installs
 * all of them: the CPU's model and the GPU's name in the table, and the cpuinfo
 * as the boot's own file.  That is why the cpuinfo is here and not only a note
 * at the bottom of the page: it is the one of the three that is not a property.
 */
@Composable
private fun HardwareCard(current: IdentityEntry) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.dm_hardware_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            HardwareLine(
                label = stringResource(R.string.dm_cpu_model),
                value = current.cpuModel(),
            )
            HardwareLine(
                label = stringResource(R.string.dm_gpu_model),
                value = current.gpuModel.ifEmpty {
                    stringResource(R.string.dm_gpu_unknown)
                },
            )
            HardwareLine(
                label = stringResource(R.string.dm_gpu_name),
                value = current.gpuName(),
            )
            HardwareLine(
                label = stringResource(R.string.dm_gl_vendor),
                value = current.glVendor.ifEmpty {
                    stringResource(R.string.dm_gl_unknown)
                },
            )
            HardwareLine(
                label = stringResource(R.string.dm_gl_renderer),
                value = current.glRenderer.ifEmpty {
                    stringResource(R.string.dm_gl_unknown)
                },
            )
            HardwareLine(
                label = stringResource(R.string.dm_cpuinfo),
                value = current.cpuinfo?.hardware ?: stringResource(R.string.dm_cpuinfo_none),
            )
            if (current.cpuinfo != null) {
                Text(
                    text = current.cpuinfo.processors.toString() + " processors",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = LABEL_WIDTH_DP.dp),
                )
                Text(
                    text = "Features: " + current.cpuinfo.features,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = LABEL_WIDTH_DP.dp),
                )
            }
            Text(
                text = stringResource(R.string.dm_hardware_hint, current.gpuName()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * One line of the hardware card: the name of the thing, and the thing.
 */
@Composable
private fun HardwareLine(label: String, value: String) {
    Row(verticalAlignment = Alignment.Top) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(LABEL_WIDTH_DP.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** The value of one of the identity's rows, by the property it carries. */
private fun IdentityEntry.valueOf(property: String): String {
    for (row in rows) {
        if (row.property == property) {
            return row.value
        }
    }
    return ""
}

/** The CPU's model and the platform it runs on, as the page shows it. */
private fun IdentityEntry.cpuModel(): String {
    val soc = valueOf("ro.soc.model")
    val platform = valueOf("ro.board.platform")
    if (soc.isEmpty()) {
        return platform
    }
    if (platform.isEmpty()) {
        return soc
    }
    return soc + ", " + platform
}

/** The GPU's name: the property the game's own code reads. */
private fun IdentityEntry.gpuName(): String = valueOf("ro.hardware.egl")

/**
 * What an identity cannot fix, in the page's own words.
 *
 * <p>An outlined card, because this is the quietest thing on the page: it is a note
 * at the bottom, not another box to work in.
 */
@Composable
private fun CannotFixCard() {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = stringResource(R.string.dm_cannot_fix),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(start = 12.dp),
                )
            }
            for (note in listOf(
                R.string.dm_cannot_fix_preview,
                R.string.dm_cannot_fix_codenames,
                R.string.dm_cannot_fix_kernel,
                R.string.dm_cannot_fix_memory,
            )) {
                Text(
                    text = stringResource(note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Where an identity came from, in the page's own words. */
@Composable
private fun originText(origin: String): String = when (origin) {
    IdentityOrigin.BUILT_IN -> stringResource(R.string.dm_source_builtin)
    IdentityOrigin.OWN -> stringResource(R.string.dm_source_own)
    IdentityOrigin.CAPTURED -> stringResource(R.string.dm_source_captured)
    IdentityOrigin.NEW -> stringResource(R.string.dm_source_new)
    IdentityOrigin.DEFAULT -> stringResource(R.string.dm_source_default)
    else -> origin
}

/**
 * The name of a row, in the page's own words.
 *
 * <p>The model's row carries a key and not a sentence: a sentence is a thing that gets
 * translated, and the page is what says it.
 */
@Composable
private fun rowLabel(label: String): String = when (label) {
    "brand" -> stringResource(R.string.dm_row_brand)
    "manufacturer" -> stringResource(R.string.dm_row_manufacturer)
    "model" -> stringResource(R.string.dm_row_model)
    "device" -> stringResource(R.string.dm_row_device)
    "product" -> stringResource(R.string.dm_row_product)
    "board" -> stringResource(R.string.dm_row_board)
    "platform" -> stringResource(R.string.dm_row_platform)
    "soc" -> stringResource(R.string.dm_row_soc)
    "gpu" -> stringResource(R.string.dm_row_gpu)
    "name" -> stringResource(R.string.dm_row_name)
    "fingerprint" -> stringResource(R.string.dm_row_fingerprint)
    else -> label
}
