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

import android.content.Context

/**
 * Density: the one thing the framework half of the app still needs from the old helpers.
 *
 * <p>It used to be `Md3.kt`, a file that made the Material 3 views the app needed: the text
 * views, the buttons, the icon button and the slider. Every one of those is Compose now --
 * the overlay's bar, its panel, its sheets, the HUD and the handle are all Material 3
 * widgets -- so what was left in the file was the dp-to-pixel conversion and nothing else.
 * A file called `Md3` that holds a dp helper is a name that lies, so it is `Dp.kt` and it
 * says what it does.
 *
 * <p>The Compose half asks the framework for the same number with `dp`, and the two agree
 * because both read the same `displayMetrics.density`.
 */
internal object Dp {

    /**
     * [value] dp as pixels on this screen.
     *
     * <p>The half pixel is added before the cut, so a value that is not a whole number of
     * pixels rounds up instead of down -- the same rule the framework's own `dp` uses.
     */
    @JvmStatic
    fun of(context: Context, value: Int): Int {
        return (value * context.resources.displayMetrics.density + 0.5f).toInt()
    }
}
