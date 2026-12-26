package com.aopc.setupwizard.ui

import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.aopc.setupwizard.R
import com.aopc.setupwizard.model.Zones

/**
 * The fourth screen: the timezone.
 *
 * There are six hundred timezones, so they are a list and there is a search
 * box: the person setting the machine up knows "London" or "Europe", and not
 * the rest -- and the offset too, because "UTC+1" is what the person
 * actually knows.
 *
 * The list is read by the offset, from zero upward, and every row carries
 * its offset beside its name. The search box holds the name and the offset of
 * the zone that is chosen -- the same thing the rows hold.
 */
@Composable
fun RegionStep(
    zones: List<String>,
    zone: String,
    currentZone: String,
    onZone: (String) -> Unit,
    onBack: () -> Unit,
    onNext: () -> Unit,
) {
    // What the box holds, and what the list is filtered by: they come apart
    // when a zone is picked.
    // The box holds the zone's own name and its offset -- the same thing the
    // rows hold -- and not the offset alone.
    var text by remember { mutableStateOf(Zones.labelOf(zone)) }
    var filter by remember { mutableStateOf("") }
    val shown = remember(zones, filter) { Zones.filter(zones, filter) }

    WizardFrame(
        title = stringResource(R.string.region_title),
        subtitle = stringResource(R.string.region_subtitle),
        onBack = onBack,
        action = { WizardButton(stringResource(R.string.next), onNext) },
    ) {
        ChoiceCard {
            SearchBox(
                value = text,
                hint = stringResource(R.string.region_filter),
                supporting = stringResource(R.string.current_setting, currentZone),
                clearLabel = stringResource(R.string.region_filter_clear),
                onChange = {
                    text = it
                    filter = it
                },
                onClear = {
                    text = ""
                    filter = ""
                },
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ChoiceList(room = ListRoom) {
                items(shown, key = { it }) { candidate ->
                    ChoiceRow(
                        label = Zones.labelOf(candidate),
                        selected = candidate == zone,
                        onClick = {
                            onZone(candidate)
                            text = Zones.labelOf(candidate)
                            filter = ""
                        },
                    )
                }
            }
        }
    }
}
