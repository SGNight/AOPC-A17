package com.aopc.setupwizard.ui

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aopc.setupwizard.R
import com.aopc.setupwizard.model.Locales

/**
 * The first screen: the language.
 *
 * The list is the languages the framework itself carries, one row each, with
 * the name the person reads ("English (United States)") and not the tag
 * behind it. The bare language is left out when the language has countries
 * of its own, and the framework's pseudo-locales are left out altogether.
 *
 * The search box holds the selection -- "English (United States)" when the
 * device is on it -- and the rows under it are every language until
 * the person types something. Typing filters; picking a language puts it in
 * the box and brings the whole list back.
 */
@Composable
fun WelcomeStep(
    languages: List<Locales.LanguageEntry>,
    currentLanguage: String,
    chosenLanguage: String,
    onChoose: (String) -> Unit,
    onNext: () -> Unit,
) {
    // What the box holds, and what the list is filtered by. They come apart
    // when a language is picked: the box holds the language, the list is not
    // filtered at all.
    // The box holds the name of the language, not its tag: "English (United
    // States)" is what the person reads, and "en-US" is what the machine
    // reads.
    var text by remember { mutableStateOf(Locales.displayName(chosenLanguage)) }
    var filter by remember { mutableStateOf("") }
    val shown = remember(languages, filter) { Locales.filter(languages, filter) }

    WizardFrame(
        title = stringResource(R.string.welcome_title),
        subtitle = stringResource(R.string.welcome_subtitle),
        logo = {
            // The wizard's own mark: the settings/applications icon, in the
            // scheme's own primary -- the accent the device is on -- and
            // not the colour the icon carries, so the mark reads on the
            // light background as well as the dark one. (The accent the
            // person picks on the theme screen is a different thing: it
            // lands on the device when the wizard writes it, at the end.)
            Icon(
                painter = painterResource(R.drawable.settings_applications_24),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(72.dp),
            )
        },
        action = { WizardButton(stringResource(R.string.next), onNext) },
    ) {
        ChoiceCard {
            SearchBox(
                value = text,
                hint = stringResource(R.string.language_search),
                supporting = stringResource(
                    R.string.current_setting,
                    Locales.displayName(currentLanguage),
                ),
                clearLabel = stringResource(R.string.language_search_clear),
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
                items(shown, key = { it.tag }) { entry ->
                    ChoiceRow(
                        label = entry.name,
                        selected = entry.tag == chosenLanguage,
                        onClick = {
                            onChoose(entry.tag)
                            text = Locales.displayName(entry.tag)
                            filter = ""
                        },
                    )
                }
            }
        }
    }
}
