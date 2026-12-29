package com.aopc.setupwizard

import android.app.UiModeManager
import android.content.Context
import android.content.res.Resources
import android.os.Bundle
import android.provider.Settings
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.WindowInsetsController
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.aopc.setupwizard.apply.Applier
import com.aopc.setupwizard.model.Choices
import com.aopc.setupwizard.model.Locales
import com.aopc.setupwizard.model.Theme
import com.aopc.setupwizard.model.Wallpaper
import com.aopc.setupwizard.model.WritePlan
import com.aopc.setupwizard.ui.DeviceNameStep
import com.aopc.setupwizard.ui.FinishStep
import com.aopc.setupwizard.ui.RegionStep
import com.aopc.setupwizard.ui.ThemeStep
import com.aopc.setupwizard.ui.WelcomeStep
import com.aopc.setupwizard.ui.WizardTheme
import com.aopc.setupwizard.ui.accentLabel
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The wizard's host.
 *
 * One activity, five screens, and the writes at the end. The activity holds
 * the state (in the saved instance state, because the theme and the language
 * reconfigure the activity under it), the screens hold nothing but the choice
 * they ask for, and the plan in the model holds the order the writes happen
 * in.
 *
 * The wizard is the HOME activity while it is pending, so the framework puts
 * it up at systemReady, before the lock screen: the device is not provisioned
 * yet, and the tree's keyguard stays down until it is.
 */
class MainActivity : ComponentActivity(), ScrollHost {

    /** What the live writes log under. */
    private companion object {
        const val TAG = "AopcSetupWizard"
    }

    private lateinit var state: WizardState

    /** What the writes did, restored across process death. */
    private var restoredOutcome: Applier.Outcome? = null

    /**
     * The touchpad's scroll, on its way to the list on screen.
     *
     * The buffer is there so that the touch that carries the distance never
     * waits for the list: the list is collecting already, and a scroll that
     * arrives with nobody listening is a scroll nobody asked for.
     */
    override val pointerScroll = MutableSharedFlow<Float>(extraBufferCapacity = 8)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // The whole screen is the wizard: the content goes edge to edge, and the
        // system bars are hidden (see hideSystemBars).
        window.setDecorFitsSystemWindows(false)

        state = WizardState(initialChoices())
        if (savedInstanceState != null) {
            state.restore(savedInstanceState)
            restoredOutcome = savedInstanceState.outcome()
        }

        // Back goes one screen back, and stops there: finishing on the first
        // screen would make the framework re-resolve HOME and bring the wizard
        // straight back.
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (!ApplyRun.running) {
                        state.back()
                    }
                }
            },
        )

        setContent {
            val choices = state.choices
            val step = state.step
            val outcome = ApplyRun.outcome ?: restoredOutcome
            val applying = ApplyRun.running
            LaunchedEffect(applying, outcome) {
                if (!applying && outcome?.failed == false) {
                    finish()
                }
            }
            WizardTheme(dark = choices.theme == Theme.DARK) {
                when (step) {
                    Step.WELCOME -> WelcomeStep(
                        languages = languages,
                        currentLanguage = currentLanguage(),
                        chosenLanguage = choices.languageTag.ifEmpty { currentLanguage() },
                        onChoose = { tag ->
                            state.update(choices.copy(languageTag = tag))
                        },
                        onNext = { state.goTo(Step.THEME) },
                    )

                    Step.THEME -> ThemeStep(
                        theme = choices.theme,
                        accent = choices.accent,
                        wallpaper = choices.wallpaper,
                        onTheme = { theme ->
                            state.update(choices.copy(theme = theme))
                        },
                        onAccent = { accent ->
                            state.update(choices.copy(accent = accent))
                        },
                        onWallpaper = { wallpaper ->
                            state.update(choices.copy(wallpaper = wallpaper))
                        },
                        onBack = { state.back() },
                        onNext = { state.goTo(Step.REGION) },
                    )

                    Step.REGION -> RegionStep(
                        zones = TimeZone.getAvailableIDs().toList(),
                        zone = choices.timeZoneId.ifEmpty { TimeZone.getDefault().id },
                        currentZone = TimeZone.getDefault().id,
                        onZone = { zone ->
                            state.update(choices.copy(timeZoneId = zone))
                        },
                        onBack = { state.back() },
                        onNext = { state.goTo(Step.DEVICE_NAME) },
                    )

                    Step.DEVICE_NAME -> DeviceNameStep(
                        name = choices.deviceName,
                        onName = { name ->
                            state.update(choices.copy(deviceName = name))
                        },
                        onBack = { state.back() },
                        onNext = { state.goTo(Step.FINISH) },
                    )

                    Step.FINISH -> FinishStep(
                        summary = summary(choices),
                        outcome = outcome,
                        applying = applying,
                        buttonLabel = if (outcome == null) {
                            getString(R.string.finish_start)
                        } else {
                            getString(R.string.finish_close)
                        },
                        onStart = {
                            if (outcome == null) {
                                ApplyRun.start(this, choices)
                            } else {
                                finish()
                            }
                        },
                    )
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        state.save(outState)
        // The outcome goes into the bundle with the rest of the state. The
        // accent write re-applies the platform's theme overlay, and that
        // overlay recreates the activities under it -- so the wizard's own
        // activity is recreated by its own last write. Without this the
        // failure lines would be lost in the recreation, and a write that
        // failed would be a silent one.
        (ApplyRun.outcome ?: restoredOutcome)?.let { outState.putOutcome(it) }
    }

    /**
     * The touchpad's scroll.
     *
     * The framework's gesture converter does not give an app a scroll: it
     * puts a finger on the screen -- at the corner, where there is nothing
     * -- and drags it, and the distance the user scrolled is on the event's
     * gesture axes. The list is not under that finger, so the list does not
     * move by itself, and the drag goes to whatever is at the corner. The
     * distance is read here and handed to the list.
     *
     * The distance is relative to the last sample, so every event that
     * carries one is a step of its own.
     *
     * **The finger starts at the screen's corner** -- the converter's own
     * coordinates are zeroed and only the delta is added to them -- so the
     * event goes to the window that owns the corner, and the wizard sees it
     * only when the wizard is that window. The shell's rule that gives the
     * wizard the whole screen is what makes it so; until that rule is in
     * the image, the touchpad's scroll lands on the desktop and this
     * handler never runs.
     */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            val distance = event.getAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE)
            if (distance != 0f) {
                pointerScroll.tryEmit(distance)
            }
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemBars()
        }
    }

    /**
     * Hides the status bar and the navigation bar.
     *
     * The window's insets controller only exists once the decor view is
     * attached to the window, and asking for it before that does not merely
     * answer null: the framework's getter dereferences a null decor and
     * throws (PhoneWindow.getInsetsController asks the decor, which answers
     * the pending controller, and that is null until the view is attached).
     * The wizard died on its first launch with a NullPointerException on the
     * first line of its onCreate. The decor's own controller is asked
     * instead, and the bars are hidden when the window takes the focus,
     * which is when the decor is attached.
     *
     * The theme already asks for a full-screen window (windowFullscreen, the
     * transparent bars and the cutout drawn into), so this is the belt to
     * that braces: the bars come back when something else shows them, and
     * this puts them away again.
     */
    private fun hideSystemBars() {
        window.decorView.windowInsetsController?.let { bars ->
            bars.hide(WindowInsets.Type.systemBars())
            bars.systemBarsBehavior =
                WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    /**
     * The choices the device already has.
     *
     * The name is the one the device has, so the field starts where the
     * device already is, and the theme is the theme the device is on: the
     * port comes up dark.
     */
    private fun initialChoices(): Choices {
        val uiMode = getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
        return Choices(
            deviceName = Settings.Global.getString(
                contentResolver, Settings.Global.DEVICE_NAME,
            ) ?: "",
            theme = if (uiMode.nightMode == UiModeManager.MODE_NIGHT_YES) {
                Theme.DARK
            } else {
                Theme.LIGHT
            },
        )
    }

    /**
     * The languages the framework itself carries.
     *
     * The system's own asset manager, not the app's: the app's would answer
     * with the app's locales as well, and the framework's is the list that
     * matches the image. The list is put in the shape the person reads it
     * in -- one row per language, by the name and not by the tag.
     *
     * It is built once and kept. The name of every language the image
     * carries has to be looked up, and that is a hundred lookups the
     * framework does not do for free: building the list again on every
     * redraw put a fifth of a second in every choice the person made on
     * this screen.
     */
    private val languages: List<Locales.LanguageEntry> by lazy {
        Locales.languages(localeTags)
    }

    /**
     * The tags the image carries, as the framework carries them.
     *
     * The language a region brings has to be one of these: a tag the image
     * does not carry would configure a language the framework has no
     * strings for.
     */
    private val localeTags: List<String> by lazy {
        Resources.getSystem().assets.locales.toList()
    }

    /** The language the device is on. */
    private fun currentLanguage(): String = Locale.getDefault().toLanguageTag()

    /**
     * What the device is about to become.
     *
     * In the order the screens came: the language, the look of the device,
     * where it is, and the name of it.
     */
    private fun summary(choices: Choices): List<Pair<String, String>> = listOf(
        getString(R.string.summary_language) to
            Locales.displayName(choices.languageTag.ifEmpty { currentLanguage() }),
        getString(R.string.summary_theme) to
            getString(
                if (choices.theme == Theme.DARK) {
                    R.string.theme_dark
                } else {
                    R.string.theme_light
                },
            ),
        getString(R.string.summary_accent) to
            getString(accentLabel(choices.accent)),
        getString(R.string.summary_wallpaper) to
            getString(
                when (choices.wallpaper) {
                    Wallpaper.DARK -> R.string.wallpaper_one
                    Wallpaper.LIGHT -> R.string.wallpaper_two
                },
            ),
        getString(R.string.summary_zone) to
            choices.timeZoneId.ifEmpty { TimeZone.getDefault().id },
        getString(R.string.summary_name) to
            choices.deviceName.ifEmpty { getString(R.string.summary_name_kept) },
    )

}

/**
 * The writes, off the main thread, across activity recreation.
 *
 * The write plan walks settings, theme and wallpaper while a progress
 * indicator stays up; the settings can recreate the activity under it, so
 * the run lives here and not in the activity instance. A failure does not
 * stop the rest, and the UI shows the lines instead of exiting.
 */
private object ApplyRun {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    var running by mutableStateOf(false)
        private set
    var outcome by mutableStateOf<Applier.Outcome?>(null)
        private set

    fun start(context: Context, choices: Choices) {
        if (running) return
        running = true
        val app = context.applicationContext
        val actions = WritePlan.of(choices)
        scope.launch {
            val result = Applier(app).apply(actions)
            withContext(Dispatchers.Main) {
                outcome = result
                running = false
            }
        }
    }
}

/**
 * The outcome, in the bundle.
 *
 * The wizard's activity is recreated by the theme overlay its own accent
 * write re-applies, so the outcome of the writes has to survive the
 * recreation: a failure the user is never shown is a silent failure.
 */
private fun Bundle.putOutcome(outcome: Applier.Outcome) {
    putStringArrayList(KEY_OUTCOME_LINES, ArrayList(outcome.lines))
    putBoolean(KEY_OUTCOME_FAILED, outcome.failed)
}

/** The outcome from the bundle, or null when the writes have not run. */
private fun Bundle.outcome(): Applier.Outcome? {
    val lines = getStringArrayList(KEY_OUTCOME_LINES) ?: return null
    return Applier.Outcome(lines, getBoolean(KEY_OUTCOME_FAILED))
}

private const val KEY_OUTCOME_LINES = "aopc.setupwizard.outcome.lines"
private const val KEY_OUTCOME_FAILED = "aopc.setupwizard.outcome.failed"
