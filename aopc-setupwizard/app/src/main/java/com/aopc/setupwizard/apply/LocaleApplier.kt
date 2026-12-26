package com.aopc.setupwizard.apply

import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList

/**
 * The system's language.
 *
 * The call goes through the locale manager's own service call, which is the
 * framework's way of setting the system locale: it writes persist.sys.locale
 * and reconfigures everything that follows. The server checks CHANGE_CONFIGURATION
 * and the WRITE_SETTINGS appop, and the app holds both.
 */
object LocaleApplier {

    fun applySystemLocale(context: Context, languageTag: String) {
        val localeManager =
            context.getSystemService(Context.LOCALE_SERVICE) as LocaleManager
        localeManager.setSystemLocales(LocaleList.forLanguageTags(languageTag))
    }
}
