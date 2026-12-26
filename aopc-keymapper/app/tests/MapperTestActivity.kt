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

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.widget.TextView
import org.junit.runner.JUnitCore
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener

/**
 * The test harness.
 *
 * <p>This tree has neither the old JUnit3 runner ({@code android.test.InstrumentationTestRunner}
 * is gone) nor androidx, so the harness is a few lines of our own: it hands the test classes
 * to JUnit4 and reports the result to logcat under {@code AopcMapperTest}.
 *
 * <p>It is an app and not an instrumentation, and that is deliberate. An instrumentation runs
 * <em>inside</em> the process of the app it targets, so the app's classes and the test's
 * classes share one process -- and this tree's framework refuses to start a self-targeting
 * instrumentation at all. The way out is to keep the two apart: this harness is its own app,
 * it carries its own copy of the classes under test, and the app under test is never in the
 * process. One copy of every class, one process, no class loader mismatch.
 *
 * <p>**The log is the point.** A test run on a device is read through logcat, so the run
 * says three things and nothing else:
 *
 * <ul>
 *   <li>one line when the run starts, with the number of classes and the number of tests;
 *   <li>one line per failure, at error level, with the test's name and its stack;
 *   <li>one summary line at the end: the number of tests, the number that failed and the
 *       number that were <em>skipped</em>.
 * </ul>
 *
 * <p>The skipped count is there because **a test that did not run is a test that says
 * nothing**: the drirc tests that put a file through Mesa's own parser need a Mesa probe
 * that is not on a device, so they are skipped there, and a green run that quietly left
 * them out has to say so rather than look like a green run that made them.
 *
 * <p>The whole report is also written to {@code files/mapper-test-report.txt}, because the
 * log buffer is a ring and a report that scrolled off it is a report that is gone.
 *
 * <p>Run it with:
 *
 * <pre>
 *   adb install -r out/target/product/aopc/app/GamesManagerTest.apk
 *   adb shell am start -n com.aopc.keymapper.tests/com.aopc.keymapper.MapperTestActivity
 *   adb logcat -d -s AopcMapperTest
 * </pre>
 */
class MapperTestActivity : Activity() {

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)

        // The same classes the host runner runs (tools/host-tests/run-host-tests.sh): a
        // test that only runs on the host is a test that does not run on the device.
        //
        // Two of them are the other way round, and both for a reason. The live engine
        // tests cannot run on the host at all -- there is no engine on a host JVM -- so
        // they are here and only here. And the guard against the app's own Profiles and
        // the app's own catalogue runs on the host only: this harness is a different
        // package with no resources, so it cannot carry Catalog.kt at all.
        val classes = arrayOf(
            MapDocumentTest::class.java,
            KeyCatalogTest::class.java,
            GamePaletteTest::class.java,
            GameListTest::class.java,
            EditorCardsTest::class.java,
            StateBlobTest::class.java,
            HudGeometryTest::class.java,
            // The identity list: the packages that carry the port's identity, and the
            // switch the player turns on and off from the game page.
            IdentityTest::class.java,
            TypeScaleTest::class.java,
            RunningTasksTest::class.java,
            AutoAddTest::class.java,
            OverlayModelsTest::class.java,
            SheetModelTest::class.java,
            ControlWireTest::class.java,
            // The identity's ten rows and the builder that renders them: the rules the
            // Device Manager's page stands on.
            IdentityProfileTest::class.java,
            // The driver's own conf: the per-package file that carries the GPU's
            // three strings.
            IdentityDricTest::class.java,
            // The guest's cpuinfo, and the three lines of it the Device Manager shows.
            CpuinfoTest::class.java,
            // The whole set of identities as one document: the import and the export
            // read and write the set and not one identity.
            IdentitySetTest::class.java,
            // The two live engine tests. They cannot run in the harness -- it is a data
            // app and the engine's calls are behind a signature permission -- so they
            // report as skipped here, and tools/build-keymapper-tests.sh --engine runs
            // them for real.
            EngineToggleDeviceTest::class.java,
            EnginePanRectDeviceTest::class.java,
        )

        Log.i(TAG, "running " + classes.size + " test classes")

        val skipped = intArrayOf(0)
        val core = JUnitCore()
        core.addListener(object : RunListener() {
            override fun testAssumptionFailure(failure: Failure) {
                skipped[0]++
                Log.i(TAG, "SKIPPED: " + failure.testHeader + " -- " + failure.message)
            }
        })
        val result = core.run(*classes)

        val report = StringBuilder()
        for (failure in result.failures) {
            // One line per failure, and the stack with it: a failure whose cause is not in
            // the log is a failure somebody has to reproduce.
            Log.e(TAG, "FAILURE: " + failure.testHeader + "\n"
                    + failure.message + "\n" + failure.trace)
            report.append("FAILURE: ").append(failure.testHeader).append('\n')
                .append(failure.message).append('\n')
                .append(failure.trace).append('\n')
        }
        val summary = (if (result.wasSuccessful()) "OK (" else "FAILURES!!! (") +
                "${result.runCount} tests, ${result.failureCount} failed, ${skipped[0]} skipped)"
        Log.i(TAG, summary)

        report.append(summary).append('\n')
        val text = report.toString()
        writeReport(text)

        // The result stays on screen as well as in the log: a test run on a device should be
        // readable without a host attached.
        val view = TextView(this)
        view.setPadding(24, 24, 24, 24)
        view.text = text
        setContentView(view)
    }

    /** The report on the device, next to the crash log the service writes. */
    private fun writeReport(text: String) {
        try {
            val file = java.io.File(filesDir, "mapper-test-report.txt")
            file.writeText(text)
            Log.i(TAG, "report: " + file.absolutePath)
        } catch (e: Exception) {
            Log.e(TAG, "could not write the report: " + e.message)
        }
    }

    companion object {
        private const val TAG = "AopcMapperTest"
    }
}
