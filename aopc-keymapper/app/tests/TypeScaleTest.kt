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

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The app's type scale, and the fact that it is Material's.
 *
 * <p>The app is two halves: the Compose screens and the plain-view overlay. The first reads
 * {@code MaterialTheme.typography}, the second reads {@link Md3}. Both have to render body
 * text at the same size, and the numbers that decide that live here, in a file both halves
 * can read and a test can check.
 *
 * <p>These four are Material 3's own roles, a step above Material's numbers: the port's
 * screen is wide and Material's 14 sp of body text is a thin line on a panel that size.
 * {@code titleLarge} 26, {@code bodyMedium} 16, {@code bodySmall} 14, {@code labelLarge} 16.
 * A number that is not one of them does not belong in this file -- it belongs in the
 * surface that needs it, named there.
 */
class TypeScaleTest {

    /** The four roles the framework half uses, a step above Material's sizes. */
    @Test
    fun theScaleIsTheFourMaterialRoles() {
        assertEquals(26f, TypeScale.TITLE_LARGE_SP, 0.01f)
        assertEquals(16f, TypeScale.BODY_MEDIUM_SP, 0.01f)
        assertEquals(14f, TypeScale.BODY_SMALL_SP, 0.01f)
        assertEquals(16f, TypeScale.LABEL_LARGE_SP, 0.01f)
    }
}
