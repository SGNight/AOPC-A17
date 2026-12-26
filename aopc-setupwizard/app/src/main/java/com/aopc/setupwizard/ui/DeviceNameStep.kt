package com.aopc.setupwizard.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aopc.setupwizard.R

/**
 * The second screen: the name of the device.
 *
 * The field is filled in with the name the device already has, so that
 * leaving it alone changes nothing -- and an empty field means "keep the
 * name it has", because a device with no name has nothing to show in the
 * settings.
 */
@Composable
fun DeviceNameStep(
    name: String,
    onName: (String) -> Unit,
    onBack: () -> Unit,
    onNext: () -> Unit,
) {
    WizardFrame(
        title = stringResource(R.string.name_title),
        subtitle = stringResource(R.string.name_subtitle),
        onBack = onBack,
        action = { WizardButton(stringResource(R.string.next), onNext) },
    ) {
        ChoiceCard {
            OutlinedTextField(
                value = name,
                onValueChange = onName,
                label = { Text(stringResource(R.string.name_label)) },
                placeholder = { Text(stringResource(R.string.name_hint)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }
}
