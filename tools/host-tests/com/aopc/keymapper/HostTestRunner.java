package com.aopc.keymapper;

import org.junit.runner.JUnitCore;
import org.junit.runner.Result;
import org.junit.runner.notification.Failure;
import org.junit.runner.notification.RunListener;

/**
 * Runs the app's JUnit tests on a host JVM.
 *
 * <p>The harness that normally runs them is an app on the device
 * ({@code com.aopc.keymapper.tests}), and this branch's device is not reachable, so this is
 * the same JUnit4 run without the device: the same four test classes, the same runner, the
 * same assertions.
 *
 * <p>It lives in the app's package because the classes under test are package-private: the
 * tests have to be in the same class loader as the classes they call.
 */
public final class HostTestRunner {

    private HostTestRunner() {}

    public static void main(String[] args) {
        final Class<?>[] classes;
        if (args.length > 0) {
            classes = new Class<?>[args.length];
            for (int i = 0; i < args.length; i++) {
                classes[i] = classFor(args[i]);
            }
        } else {
            classes = new Class<?>[] {
                MapDocumentTest.class,
                KeyCatalogTest.class,
                GamePaletteTest.class,
                GameListTest.class,
                EditorCardsTest.class,
                StateBlobTest.class,
                HudGeometryTest.class,
                // The identity list: the packages that carry the port's identity, and
                // the switch the player turns on and off from the game page.
                IdentityTest.class,
                TypeScaleTest.class,
                RunningTasksTest.class,
                AutoAddTest.class,
                // The overlay's two rules: the HUD's readouts and the sheet's rows.
                OverlayModelsTest.class,
                // The sheet's own numbers: which position a slider holds and what it means.
                SheetModelTest.class,
                // The control daemon's wire format: the numbers a reply carries.
                ControlWireTest.class,
                // The identity's ten rows and the builder that renders them: the rules
                // the Device Manager's page stands on.
                IdentityProfileTest.class,
                // The guest's cpuinfo, and the three lines of it the Device Manager
                // shows.
                CpuinfoTest.class,
                // The whole set of identities as one document: the file the import
                // and the export read and write.
                IdentitySetTest.class,
                // The driver's own conf: the per-package file that carries the GPU's
                // three strings, and the rule that the identity's three replace the
                // ones that are there.
                IdentityDricTest.class,
                // The guard, against the app's own Profiles and the app's own catalogue.
                // This one runs on the host only: the device harness is a different
                // package with no resources, so it cannot carry Catalog.kt at all.
                ProfilesGuardTest.class};
        }
        final JUnitCore core = new JUnitCore();
        // A test that did not run is a test that says nothing, and the run says so
        // here: a green run that quietly left a check out is not the same as a green
        // run that made it. An assumption failure is a test that was skipped; JUnit
        // 4.12 counts those apart from the failures and does not report the number,
        // so it is counted here.
        final int[] skipped = {0};
        core.addListener(new RunListener() {
            @Override
            public void testAssumptionFailure(Failure failure) {
                skipped[0]++;
                System.out.println("SKIPPED: " + failure.getTestHeader());
            }
        });
        final Result result = core.run(classes);
        for (final Failure failure : result.getFailures()) {
            System.out.println("FAILURE: " + failure.getTestHeader());
            System.out.println(failure.getMessage());
            System.out.println(failure.getTrace());
        }
        // One line, and the same wording the device harness prints, so the two runs are
        // read the same way: the number of tests, the number that failed and the number
        // that did not run at all.
        System.out.println((result.wasSuccessful() ? "OK (" : "FAILURES!!! (")
                + result.getRunCount() + " tests, "
                + result.getFailureCount() + " failed, "
                + skipped[0] + " skipped"
                + (result.getIgnoreCount() > 0 ? ", " + result.getIgnoreCount() + " ignored" : "")
                + ")");
        System.exit(result.wasSuccessful() ? 0 : 1);
    }

    /** The test class with that name. */
    private static Class<?> classFor(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException e) {
            throw new IllegalArgumentException("no such test class: " + name, e);
        }
    }
}
