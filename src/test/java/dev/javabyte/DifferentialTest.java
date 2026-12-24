package dev.javabyte;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.javabyte.guest.Basics;
import dev.javabyte.guest.StackKeyed;
import dev.javabyte.report.Report;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs harmless programs on the real JVM and in the emulator and requires identical output.
 * This is the main guard on interpreter correctness: it needs no hand-written expectations, so
 * extending a fixture automatically extends the check.
 */
class DifferentialTest {

    @TempDir
    Path temp;

    @Test
    void languageFeaturesMatchRealJvm() throws Exception {
        List<String> expected = Fixtures.realOutput(Basics.class);
        Report report = Fixtures.run(Fixtures.config(Fixtures.jar(temp, Map.of(), Basics.class)));
        assertTrue(report.hasOutcome("completed"), Fixtures.outcomes(report));
        assertEquals(String.join("\n", expected), String.join("\n", Fixtures.stdout(report)), Fixtures.outcomes(report));
        assertEquals(List.of(), report.events().byCategory("gap"), "no emulation gaps expected");
    }

    @Test
    void jdkBoundaryFeaturesMatchRealJvm() throws Exception {
        java.util.List<String> expected = Fixtures.realOutput(dev.javabyte.guest.Advanced.class);
        Report report = Fixtures.run(Fixtures.config(Fixtures.jar(temp, Map.of(), dev.javabyte.guest.Advanced.class)));
        assertEquals(String.join("\n", expected), String.join("\n", Fixtures.stdout(report)), Fixtures.outcomes(report));
        assertEquals(List.of(), report.events().byCategory("gap"), "no emulation gaps expected");
    }

    @Test
    void multiThreadedProgramMatchesRealJvm() throws Exception {
        java.util.List<String> expected = Fixtures.realOutput(dev.javabyte.guest.Concurrency.class);
        Report report = Fixtures.run(Fixtures.config(Fixtures.jar(temp, Map.of(), dev.javabyte.guest.Concurrency.class)));
        assertEquals(String.join("\n", expected), String.join("\n", Fixtures.stdout(report)), Fixtures.outcomes(report));
        assertEquals(0, Fixtures.events(report, "thread", "stopped").size(), "no thread should have hung: " + Fixtures.outcomes(report));
        assertEquals(List.of(), report.events().byCategory("gap"), "no emulation gaps expected");
    }

    @Test
    void stackTraceKeyedDecryptionMatchesRealJvm() throws Exception {
        List<String> expected = Fixtures.realOutput(StackKeyed.class);
        Report report = Fixtures.run(Fixtures.config(Fixtures.jar(temp, Map.of(), StackKeyed.class)));
        assertEquals(expected, Fixtures.stdout(report), Fixtures.outcomes(report));
        assertEquals("alpha payload", expected.get(0), "fixture self-check");
    }

    /** Reflection, method handles, dynamic proxies and executors: the tools obfuscators hide calls behind. */
    @Test
    void reflectionHandlesProxiesAndExecutorsMatchRealJvm() throws Exception {
        List<String> expected = Fixtures.realOutput(dev.javabyte.guest.Introspection.class);
        Report report = Fixtures.run(Fixtures.config(Fixtures.jar(temp, Map.of(), dev.javabyte.guest.Introspection.class)));
        assertEquals(String.join("\n", expected), String.join("\n", Fixtures.stdout(report)), Fixtures.outcomes(report));
        assertEquals(List.of(), report.events().byCategory("gap"), "no emulation gaps expected");
        assertTrue(expected.size() >= 14, "fixture self-check: " + expected);
    }

    /**
     * Asynchronous tasks that throw, errors included (a class whose initialiser failed): the
     * future fails and the code that started the task goes on, so a thread waiting for that
     * code is not left waiting for ever.
     */
    @Test
    void failingAsyncTasksMatchRealJvm() throws Exception {
        List<String> expected = Fixtures.realOutput(dev.javabyte.guest.AsyncFailures.class);
        Report report = Fixtures.run(Fixtures.config(Fixtures.jar(temp, Map.of(), dev.javabyte.guest.AsyncFailures.class)));
        assertEquals(String.join("\n", expected), String.join("\n", Fixtures.stdout(report)), Fixtures.outcomes(report));
        assertEquals(List.of(), report.events().byCategory("gap"), "no emulation gaps expected");
        assertEquals("waited: ready", expected.get(expected.size() - 1), "fixture self-check");
    }

    /**
     * Run-time annotations on guest classes: a module base class reading its subclass's
     * annotation (as client mods register modules), every kind of member value, defaults,
     * {@code @Inherited}, and an annotation kept in the class file only, which stays hidden.
     */
    @Test
    void annotationsOnGuestClassesMatchRealJvm() throws Exception {
        List<String> expected = Fixtures.realOutput(dev.javabyte.guest.Annotated.class);
        Report report = Fixtures.run(Fixtures.config(Fixtures.jar(temp, Map.of(), dev.javabyte.guest.Annotated.class)));
        assertEquals(String.join("\n", expected), String.join("\n", Fixtures.stdout(report)), Fixtures.outcomes(report));
        assertEquals(List.of(), report.events().byCategory("gap"), "no emulation gaps expected");
        assertEquals("TargetESP RENDER", expected.get(0), "fixture self-check");
    }

    /**
     * {@code Object.clone()} on plain guest objects, on guest classes that extend JDK classes and
     * through reflection, and the three atomic field updaters with their error cases.
     */
    @Test
    void cloneAndFieldUpdatersMatchRealJvm() throws Exception {
        List<String> expected = Fixtures.realOutput(dev.javabyte.guest.CloneAndUpdaters.class);
        Report report = Fixtures.run(Fixtures.config(Fixtures.jar(temp, Map.of(),
                dev.javabyte.guest.CloneAndUpdaters.class, Class.forName("dev.javabyte.guest.UpdaterOutsider"))));
        assertEquals(String.join("\n", expected), String.join("\n", Fixtures.stdout(report)), Fixtures.outcomes(report));
        assertEquals(List.of(), report.events().byCategory("gap"), "no emulation gaps expected");
        // Fixture self-check: the lines that show each case really ran on the real JVM.
        for (String line : List.of("sealed CloneNotSupportedException dev.javabyte.guest.CloneAndUpdaters$Sealed",
                "outsider RuntimeException caused by IllegalAccessException", "nestmate 1",
                "class java.util.concurrent.atomic.AtomicReferenceFieldUpdater$AtomicReferenceFieldUpdaterImpl true false",
                "class java.util.concurrent.atomic.AtomicIntegerFieldUpdater$AtomicIntegerFieldUpdaterImpl true true")) {
            assertTrue(expected.contains(line), "fixture self-check, missing \"" + line + "\": " + expected);
        }
    }

    /**
     * Uncaught-exception handlers (a thread's own, a thread group's, the default one, a handler
     * that throws, executor tasks), interrupts of threads in every kind of wait, executors
     * stopped with {@code shutdownNow} and {@code cancel(true)}, and the errors for a monitor
     * the caller does not own and for a thread started twice.
     */
    @Test
    void handlersInterruptsAndMonitorOwnershipMatchRealJvm() throws Exception {
        List<String> expected = Fixtures.realOutput(dev.javabyte.guest.ThreadSignals.class);
        Report report = Fixtures.run(Fixtures.config(Fixtures.jar(temp, Map.of(), dev.javabyte.guest.ThreadSignals.class)));
        assertEquals(String.join("\n", expected), String.join("\n", Fixtures.stdout(report)), Fixtures.outcomes(report));
        assertEquals(0, Fixtures.events(report, "thread", "stopped").size(), "no thread should have hung: " + Fixtures.outcomes(report));
        assertEquals(List.of(), report.events().byCategory("gap"), "no emulation gaps expected");
        // Fixture self-check: the lines that show each case really ran on the real JVM.
        for (String line : List.of("default:w1:boom true", "own:w2:boom2 alive=true", "group:w3:boom3", "default:w4:boom4 true",
                "default:true:executed", "sleeper:sleep interrupted false", "waiter:null true", "joiner interrupted",
                "shutdownNow 0 stopped true", "cancel true true true", "wait IMSE", "second start refused", "done")) {
            assertTrue(expected.contains(line), "fixture self-check, missing \"" + line + "\": " + expected);
        }
        assertEquals(1, Fixtures.events(report, "thread", "handler-threw").size(), "a handler that throws is recorded");
    }
}
