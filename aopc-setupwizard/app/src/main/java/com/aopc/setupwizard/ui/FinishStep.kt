package com.aopc.setupwizard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.aopc.setupwizard.R
import com.aopc.setupwizard.apply.Applier

/**
 * The last screen: what was chosen, and the button that makes it so.
 *
 * The summary is what the person is about to get, in the order the writes
 * happen. When the writes have run, their outcome is here as well: a line
 * for each one, and the failures if there were any.
 */
@Composable
fun FinishStep(
    summary: List<Pair<String, String>>,
    outcome: Applier.Outcome?,
    applying: Boolean,
    buttonLabel: String,
    onStart: () -> Unit,
) {
    WizardFrame(
        title = stringResource(R.string.finish_title),
        subtitle = stringResource(R.string.finish_subtitle),
        action = {
            if (applying) {
                CircularProgressIndicator(
                    modifier = Modifier.size(48.dp),
                    strokeWidth = 4.dp,
                )
            } else {
                WizardButton(buttonLabel, onStart)
            }
        },
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            Text(
                text = stringResource(R.string.finish_thanks),
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )

            ChoiceCard {
                summary.forEachIndexed { index, (label, value) ->
                    SummaryRow(label, value)
                    if (index < summary.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }

            if (outcome != null) {
                ChoiceCard {
                    SectionLabel(stringResource(R.string.finish_result))
                    outcome.lines.forEach { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

/** One line of the summary: the name of the thing, and what it is. */
@Composable
private fun SummaryRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.End,
        )
    }
}
