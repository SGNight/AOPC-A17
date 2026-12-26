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

import android.hardware.input.IGameKeyMapperObserver
import android.hardware.input.InputManagerGlobal
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The free look is a toggle, and this is the test that says so on the device.
 *
 * <p>The engine's own gtest suite covers the latch in isolation
 * (`GameKeyMapper_test.cpp`, "TheFreeLookIsAToggle"). This test is the other half: it says
 * that the engine *running on this device* does it, through the same path the app uses --
 * the AIDL, the binder, and the engine's own state.
 *
 * <p>What makes it a test and not a demonstration is the release. A free look that was a
 * hold came on with the press and went off with the release; a free look that is a toggle
 * comes on with the press and **stays** on, and the next press gives it back. So the
 * assertion that matters is the one in the middle: the look is still on after the key has
 * been let go of. On the old engine that assertion fails, and it fails for the right
 * reason.
 *
 * <p>The layout is the smallest one that says what it means: one free look, on the space
 * key. The engine's wire format is `AOPCKEYMAP4` -- a header and one record per binding,
 * fifteen fields, and the second field is the binding's type. 9 is the free look (the
 * engine's `BindingType::Lock`).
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
 *         com.aopc.keymapper.EngineToggleDeviceTest'
 *
 * `tools/build-keymapper-tests.sh --engine` does that and prints the result.
 */
class EngineToggleDeviceTest {

    @Test
    fun theFreeLookStaysOnAfterTheReleaseAndTheNextPressTurnsItOff() {
        checkTheFreeLookIsAToggle()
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
                checkTheFreeLookIsAToggle()
                println("OK: the free look is a toggle")
            } catch (e: Throwable) {
                println("FAIL: the free look is not a toggle: $e")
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
 * <p>Every method it calls exists only because one of the port's own patches adds it, so
 * on a framework without that patch they throw `NoSuchMethodError`. That is a failure of
 * the test's premise and not a crash, and the app's own calls are guarded the same way
 * (MapperService.kt, GameActivity.kt).
 */
private fun checkTheFreeLookIsAToggle() {
    try {
        val im = InputManagerGlobal.getInstance()
        assertNotNull("the framework has no input service", im)

        val blobs = CopyOnWriteArrayList<ByteArray>()
        val observer = object : IGameKeyMapperObserver.Stub() {
            override fun onGameKeyMapperState(seq: Long, state: ByteArray?) {
                if (state != null) {
                    blobs.add(state)
                }
            }
        }

        // The master switch is on by default, but the app can turn it off and the test has
        // to say what it found: the switch is put back the way it was. The state is read
        // before the try that changes it, because the finally has to be able to restore it.
        val wasEnabled = stats(im).getBoolean("enabled")

        try {
            im.registerGameKeyMapperObserver(observer)

            assertTrue("the engine refused the layout", im.setGameKeyMap(PKG, SPEC))

            im.setGameKeyMapperEnabled(true)

            // Arming the harness's own package: the mapper only maps the window that has
            // the focus, and the window in front is the harness's.
            im.setGameKeyMapperActivePackage(PKG)

            // The engine refuses the press when the layout is not live, and this is the
            // check that says why: the armed package is the package of the focused
            // window.
            assertEquals("the focused window is not the harness's, so nothing is mapped",
                    PKG, stats(im).getString("armed"))

            // Nothing is latched before any key is pressed.
            assertFalse("the look is on before any key was pressed", look(im))

            // One press: the view comes on.
            assertTrue("the engine refused the press",
                    im.setGameKeyMapperBindingPressed(PKG, CODE, true))

            // And the release is not the way out. This is the assertion the old engine
            // fails: it let the look go with the key.
            im.setGameKeyMapperBindingPressed(PKG, CODE, false)
            assertTrue("the look went off with the key: it is a hold, not a toggle", look(im))

            // And the overlay's own blob agrees with the counters: the app draws the look
            // from the blob, so a toggle that the blob does not carry is a toggle the
            // player cannot see.
            //
            // The engine pushes the blob on its own timer and rate-limits it to one push
            // every PUSH_INTERVAL_MS, so the push has not happened yet when a press and a
            // release are over in a microsecond. The wait is for the push, and it is here
            // -- while the look is on -- because the blob says what the state was when it
            // was built.
            Thread.sleep(BLOB_WAIT_MS)
            val lit = blobs.map { StateBlob.parse(it) }.any { it.status == StateBlob.Status.OK && it.look }
            assertTrue("no blob carried the look on", lit)

            // The next press gives it back.
            im.setGameKeyMapperBindingPressed(PKG, CODE, true)
            im.setGameKeyMapperBindingPressed(PKG, CODE, false)
            assertFalse("the look stayed on after the second press", look(im))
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
                im.unregisterGameKeyMapperObserver(observer)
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

/** Whether the look is in force, as the engine's own counters say it. */
private fun look(im: InputManagerGlobal): Boolean {
    return stats(im).getBoolean("look")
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

/**
 * How long the test waits for the engine's blob.
 *
 * <p>The engine pushes the state on its own timer and rate-limits it to one push every
 * `PUSH_INTERVAL_MS` (16 ms), so the wait has to be longer than that and longer than the
 * timer thread's own wake-up. A quarter of a second is generous and still quick.
 */
private const val BLOB_WAIT_MS = 250L

/**
 * One free look.
 *
 * <p>code, type, x, y, radius, dx, dy, sensitivity, ms, stick, sensitivity, modifier,
 * script, parameter, control id.
 */
private const val SPEC = "AOPCKEYMAP4 1\n62 9 0.5 0.5 0.05 0 0 1 16 0 1 0 0 0 1\n"

/** A layout with no bindings at all: the engine reads it as "remove this layout". */
private const val EMPTY_SPEC = "AOPCKEYMAP4 0\n"
