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

import android.hardware.input.InputManagerGlobal
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume
import org.junit.Test

/**
 * The look pans inside the area the player set, and this is the test that says so on the device.
 *
 * <p>The engine's own gtest suite covers the clamp in isolation
 * (`GameKeyMapper_test.cpp`, "TheLookPansInsideTheRectangleThePlayerSet"). This test is the
 * other half: it says that the engine *running on this device* holds the look to the area the
 * player set, through the same path the app uses -- the app's own writer, the wire, the AIDL,
 * and the engine's own state.
 *
 * <p>The chain it walks is the whole one, and every link is the app's:
 *
 * <ol>
 *   <li>the **app's native library** writes the layout, so the four edges on the wire are the
 *       ones the app's sliders produce and not a hand-written constant;</li>
 *   <li>the **engine** reads them, and publishes the rectangle it read and the room it holds
 *       the look to;</li>
 *   <li>the **app's own arithmetic** says the same room, so the number the player is shown and
 *       the number the look is held to cannot disagree.</li>
 * </ol>
 *
 * <p>The name ends in `DeviceTest` because it needs the framework: the host runner
 * (`tools/host-tests/run-host-tests.sh`) compiles the same sources and cannot run this one,
 * because there is no engine on a host JVM.
 *
 * <p>**Two ways to run it.** The engine's calls are behind `FILTER_EVENTS`, a *signature*
 * permission, and this tree grants it to a **system** app. The harness is a data app, so
 * inside the harness's own process the call is refused with a `SecurityException` and the
 * test is **skipped**, not failed -- with the reason said out loud. The same check runs
 * for real as a program, under `app_process` as root, where the framework's permission
 * check passes for uid 0:
 *
 *     adb shell 'CLASSPATH=/data/local/tmp/GamesManagerTest.apk app_process /system/bin \
 *         com.aopc.keymapper.EnginePanRectDeviceTest'
 *
 * `tools/build-keymapper-tests.sh --engine` does that and prints the result.
 */
class EnginePanRectDeviceTest {

    @Test
    fun theAreaThePlayerSetIsTheAreaTheLookIsHeldTo() {
        checkTheLookPansInsideTheAreaThePlayerSet()
    }

    companion object {

        /**
         * The check as a program, for the run that has the permission.
         *
         * <p>It is the same code the JUnit test runs -- one function, two callers -- so the
         * program cannot drift away from the test.
         */
        @JvmStatic
        fun main(args: Array<String>) {
            try {
                checkTheLookPansInsideTheAreaThePlayerSet()
                println("OK: the look pans inside the area the player set")
            } catch (e: Throwable) {
                println("FAIL: the look does not pan inside the area the player set: $e")
                e.printStackTrace()
                // A non-zero exit, so a script that runs this can tell.
                Runtime.getRuntime().halt(1)
            }
        }
    }
}

/**
 * The check itself.
 *
 * <p>Every method it calls on the framework exists only because one of the port's own patches
 * adds it, so on a framework without that patch they throw `NoSuchMethodError`. That is a
 * failure of the test's premise and not a crash.
 */
private fun checkTheLookPansInsideTheAreaThePlayerSet() {
    try {
        val im = InputManagerGlobal.getInstance()
        assertNotNull("the framework has no input service", im)

        // The master switch is on by default, but the app can turn it off and the test has
        // to say what it found: the switch is put back the way it was.
        val wasEnabled = stats(im).getBoolean("enabled")

        try {
            // The app's own writer. The library is inside this APK, so this is the app's own
            // code, on the device, and not a copy of the layout text written out by hand.
            val spec = NativeModel.spec(MODEL_TEXT)

            // The current version -- the one that carries the area and the timelines -- and a
            // record that has the four edges.
            assertTrue("the writer did not use the current version: $spec",
                    spec.startsWith("AOPCKEYMAP6 "))
            val fields = spec.trim().lines()[1].trim().split(Regex("\\s+"))
            assertEquals("the record does not carry the four edges", 19, fields.size)

            // The edges the app worked out, as they went on the wire.
            assertEquals("the left edge on the wire", 0.3, fields[15].toDouble(), 0.0001)
            assertEquals("the top edge on the wire", 0.1, fields[16].toDouble(), 0.0001)
            assertEquals("the right edge on the wire", 0.7, fields[17].toDouble(), 0.0001)
            assertEquals("the bottom edge on the wire", 0.9, fields[18].toDouble(), 0.0001)

            assertTrue("the engine refused the layout", im.setGameKeyMap(PKG, spec))
            im.setGameKeyMapperEnabled(true)

            // Arming the harness's own package: the mapper only maps the window that has
            // the focus, and the window in front is the harness's.
            im.setGameKeyMapperActivePackage(PKG)

            val s = stats(im)
            assertEquals("the focused window is not the harness's, so nothing is mapped",
                    PKG, s.getString("armed"))
            assertTrue("the engine has no area to hold the look to", s.getBoolean("pan"))

            // The rectangle the engine read, which is the rectangle the app wrote.
            assertEquals("the left edge the engine read", 0.3, s.getDouble("panLeft"), 0.0001)
            assertEquals("the top edge the engine read", 0.1, s.getDouble("panTop"), 0.0001)
            assertEquals("the right edge the engine read", 0.7, s.getDouble("panRight"), 0.0001)
            assertEquals("the bottom edge the engine read", 0.9, s.getDouble("panBottom"), 0.0001)

            // The room the engine holds the look to: the anchor is in the middle of the
            // rectangle, so a fifth across and two fifths up.
            assertEquals("the room the engine holds the look to",
                    0.2, s.getDouble("roomX"), 0.0001)
            assertEquals("the room the engine holds the look to",
                    0.4, s.getDouble("roomY"), 0.0001)

            // And the app's own arithmetic says the same, so the number the player is shown
            // and the number the look is held to cannot drift apart.
            assertEquals("the app's room across", 0.2, NativeModel.panRoomXArea(ANCHOR_X, PAN_W), 0.0001)
            assertEquals("the app's room up", 0.4, NativeModel.panRoomYArea(ANCHOR_Y, PAN_H), 0.0001)
        } catch (e: NoSuchMethodError) {
            fail("the framework does not have the game key mapper: " + e.message)
        } finally {
            // The engine is left as it was found: nothing armed, no layout of ours left in
            // it. The layout is removed with a spec that has no bindings -- an empty spec
            // is refused by the engine, and a refused spec keeps the old one.
            try {
                im.setGameKeyMapperActivePackage("")
                im.setGameKeyMap(PKG, EMPTY_SPEC)
                im.setGameKeyMapperEnabled(wasEnabled)
            } catch (e: SecurityException) {
                // The cleanup is behind the same permission as the check, so it is refused
                // in the same place.
                assumeNoPermission(e)
            }
        }
    } catch (e: SecurityException) {
        // The harness is a data app and the engine's calls are behind a signature
        // permission that this tree grants to a system app. The check cannot run here;
        // it runs as a program, as root (see the file's header).
        assumeNoPermission(e)
    } catch (e: NoSuchMethodError) {
        fail("the framework does not have the game key mapper: " + e.message)
    }
}

/**
 * Turns the refusal into a skipped test rather than a failed one.
 *
 * <p>The permission is missing in one place and not another -- the harness's own process,
 * against the same app -- and a test that fails because of where it was run from is a test
 * that hides the thing it is for.
 */
private fun assumeNoPermission(e: SecurityException) {
    Assume.assumeNoException(
            "the harness is a data app and the engine is behind FILTER_EVENTS; " +
                    "the check runs as a program, as root", e)
}

/** The engine's counters, as the framework's own JSON. */
private fun stats(im: InputManagerGlobal): JSONObject {
    return JSONObject(im.gameKeyMapperStats)
}

/**
 * The package the layout is installed for: the harness's own.
 *
 * <p>It has to be the package of the window in front, because the mapper maps the focused
 * window and not the resumed activity.
 */
private const val PKG = "com.aopc.keymapper.tests"

/** The space key, as the engine's wire format numbers it. */
private const val CODE = 62

/** Where the look is anchored: the middle of the screen. */
private const val ANCHOR_X = 0.5
private const val ANCHOR_Y = 0.5

/** The area the player set: Panda's own, a little under half the screen wide and tall. */
private const val PAN_W = 0.4
private const val PAN_H = 0.8

/**
 * The layout, in the model's own text.
 *
 * <p>Eighteen fields: code, type, x, y, radius, dx, dy, sensitivity, ms, stick, sensitivity,
 * system sensitivity, modifier, the reserved macro pair, the control id, and the pan area's
 * width and height. The type is 7, the POV: the touch the mouse drives.
 */
private const val MODEL_TEXT =
        "$CODE 7 $ANCHOR_X $ANCHOR_Y 0.05 0 0 1 16 0 1 1 0 0 0 1 $PAN_W $PAN_H\n"

/** A layout with no bindings at all: the engine reads it as "remove this layout".
 *
 * <p>The header carries two counts now -- the bindings and the timelines -- and a layout
 * with none of either says so: "AOPCKEYMAP6 0 0".
 */
private const val EMPTY_SPEC = "AOPCKEYMAP6 0 0\n"
