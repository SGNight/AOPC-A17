/*
 * Copyright (C) 2026 The Android Open-Portable Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.aopc.keymapper

import android.os.SystemProperties
import android.util.Log

/**
 * The module's logging: one tag, and one switch for the detail.
 *
 * <p>**One tag for the whole module.** The app, the catalogue and the game's page all log
 * under `AopcMapper`, so a session on a device is one grep:
 *
 * <pre>
 *   adb logcat -d -s AopcMapper
 * </pre>
 *
 * <p>Three tags meant three greps, and a line that arrived under a tag nobody was
 * looking at is a line nobody reads.
 *
 * <p>**The detail is off by default.** The mapper's tick runs once a second for as long
 * as a game is in front, and the counters it prints move on every injection: at the
 * default level that is a line a second, forever, and it buries the lines that matter.
 * So the per-tick detail is logged at **debug**, where a default logcat does not show
 * it, and the switch below raises it to **info** when somebody is actually watching:
 *
 * <pre>
 *   adb shell setprop debug.aopc.mapper 1
 *   adb logcat -d -s AopcMapper
 * </pre>
 *
 * <p>The property is read once, when the service starts. A log that changes its mind
 * halfway through a session is worse than one that never changes.
 */
internal object AopcLog {

    /** The tag every line of the mapper's own logging carries. */
    const val TAG = "AopcMapper"

    /** The property that raises the per-tick detail to info. */
    private const val VERBOSE_PROP = "debug.aopc.mapper"

    /**
     * Whether the per-tick detail is logged at info.
     *
     * <p>It is read once, at the class's first use, so a session's log is consistent
     * from its first line to its last.
     */
    val verbose: Boolean = try {
        SystemProperties.getBoolean(VERBOSE_PROP, false)
    } catch (e: RuntimeException) {
        // A framework without the property API: the detail stays at debug.
        false
    }

    /**
     * The per-tick detail: the counters, the age of the blob.
     *
     * <p>At info when somebody is watching, at debug otherwise.
     */
    fun detail(message: String) {
        if (verbose) {
            Log.i(TAG, message)
        } else {
            Log.d(TAG, message)
        }
    }
}
