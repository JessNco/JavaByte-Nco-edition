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

    /**
     * Method handle lookups pick the overload whose types are those asked for, also where the
     * overloads differ only in the sample's own classes, and a lookup of a method that is
     * not there fails.
     */
    @Test
    void methodHandleLookupsAmongOverloadsMatchRealJvm() throws Exception {
        List<String> expected = Fixtures.realOutput(dev.javabyte.guest.HandleOverloads.class);
        Report report = Fixtures.run(Fixtures.config(Fixtures.jar(temp, Map.of(), dev.javabyte.guest.HandleOverloads.class)));
        assertEquals(String.join("\n", expected), String.join("\n", Fixtures.stdout(report)), Fixtures.outcomes(report));
        assertEquals(List.of(), report.events().byCategory("gap"), "no emulation gaps expected");
        assertEquals("B ovB", expected.get(1), "fixture self-check");
    }

    /**
     * An asynchronous task runs beside its caller, not in its place, so one that waits for
     * what the caller does next gets it; and a future's timeout fires when its time is up.
     */
    @Test
    void asyncTasksAndFutureTimeoutsMatchRealJvm() throws Exception {
        List<String> expected = Fixtures.realOutput(dev.javabyte.guest.AsyncTiming.class);
        Report report = Fixtures.run(Fixtures.config(Fixtures.jar(temp, Map.of(), dev.javabyte.guest.AsyncTiming.class)));
        assertEquals(String.join("\n", expected), String.join("\n", Fixtures.stdout(report)), Fixtures.outcomes(report));
        assertEquals(List.of(), report.events().byCategory("gap"), "no emulation gaps expected");
        assertEquals("consumed cmd1", expected.get(1), "fixture self-check");
        assertEquals(0, Fixtures.events(report, "thread", "stopped").size(), "no thread should have hung: " + Fixtures.outcomes(report));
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

    /**
     * Classes whose static initialisers fail: every later use, uses of a subclass included, gets
     * {@code NoClassDefFoundError}, whose cause names the first failure and where it happened.
     */
    @Test
    void failedInitialisersMatchRealJvm() throws Exception {
        List<String> expected = Fixtures.realOutput(dev.javabyte.guest.FailedInitialisers.class);
        dev.javabyte.config.EmulatorConfig config = Fixtures.config(Fixtures.jar(temp, Map.of(), dev.javabyte.guest.FailedInitialisers.class));
        // The cause exists since Java 17, the oldest version the tests run on.
        config.environment.properties.putAll(Map.of("java.version", "17.0.9", "java.specification.version", "17"));
        Report report = Fixtures.run(config);
        assertEquals(String.join("\n", expected), String.join("\n", Fixtures.stdout(report)), Fixtures.outcomes(report));
        assertEquals(List.of(), report.events().byCategory("gap"), "no emulation gaps expected");
        assertTrue(expected.contains("one cause for all uses: true"), "fixture self-check: " + expected);
        assertTrue(expected.stream().noneMatch(line -> line.endsWith(" worked")), "fixture self-check: " + expected);
    }

    /**
     * What Kotlin's reflection needs to read the annotations of a sample's class: values kept
     * per class ({@code ClassValue}), canonical names and enclosing members, sealed classes,
     * and calls through {@code Method.invoke} on an annotation, a lambda and a proxy.
     */
    @Test
    void classCachesAndReflectiveCallsMatchRealJvm() throws Exception {
        List<String> expected = Fixtures.realOutput(dev.javabyte.guest.ClassCaches.class);
        Report report = Fixtures.run(Fixtures.config(Fixtures.jar(temp, Map.of(), dev.javabyte.guest.ClassCaches.class)));
        assertEquals(String.join("\n", expected), String.join("\n", Fixtures.stdout(report)), Fixtures.outcomes(report));
        assertEquals(List.of(), report.events().byCategory("gap"), "no emulation gaps expected");
        assertEquals("supplied", expected.get(expected.size() - 1), "fixture self-check");
    }

    /**
     * A provider with algorithms of its own (a digest, a cipher, a MAC and a signature no JDK
     * has): the sample's implementations run behind the JDK's engine objects, found by name,
     * alias, transformation, provider object and with no provider named, and fail as on a real
     * JVM where the class cannot be constructed or is of another kind.
     */
    @Test
    void aProvidersOwnAlgorithmsMatchRealJvm() throws Exception {
        List<String> expected = Fixtures.realOutput(dev.javabyte.guest.OwnAlgorithms.class);
        dev.javabyte.config.EmulatorConfig config = Fixtures.config(Fixtures.jar(temp, Map.of(), dev.javabyte.guest.OwnAlgorithms.class));
        Report report = Fixtures.run(config);
        // By default the JDK answers for a name it has too, here MD5; that one line differs.
        java.util.function.Predicate<String> standardName = line -> line.startsWith("standard name");
        assertEquals(String.join("\n", expected.stream().filter(standardName.negate()).toList()),
                String.join("\n", Fixtures.stdout(report).stream().filter(standardName.negate()).toList()), Fixtures.outcomes(report));
        assertEquals(1, report.events().byCategory("gap").size(), "only the MD5 the JDK answered: " + report.events().byCategory("gap"));
        assertEquals("provider-substituted", report.events().byCategory("gap").get(0).action());

        config.environment.providerCode = "own";
        Report own = Fixtures.run(config);
        assertEquals(String.join("\n", expected), String.join("\n", Fixtures.stdout(own)), Fixtures.outcomes(own));
        assertEquals(List.of(), own.events().byCategory("gap"), "no emulation gaps expected");

        // Fixture self-check: the lines that show the cases really ran on the real JVM.
        for (String line : List.of("digest by name = 6214 XOR2 Homemade 2 true", "digest with no provider named = 6214 Homemade",
                "cipher by name = 6f626b6b68 hello XorC Homemade none/none", "signature = 19 true false Homemade",
                "constructor that fails ! java.security.NoSuchAlgorithmException caused by java.lang.IllegalStateException",
                "standard name, the provider's own = 6214", "after removal ! java.security.NoSuchAlgorithmException")) {
            assertTrue(expected.contains(line), "fixture self-check, missing \"" + line + "\": " + expected);
        }
    }

    /** On the Java 8 profile the sample sees no cause, as on a real Java 8, but the report still says what failed and where. */
    @Test
    void reportSaysWhereAFailedInitialiserFailed() throws Exception {
        dev.javabyte.config.EmulatorConfig config = Fixtures.config(Fixtures.jar(temp, Map.of(), dev.javabyte.guest.FailedInitialisers.class));
        String module = "dev.javabyte.guest.FailedInitialisers$Module";
        for (int i = 0; i < 2; i++) {
            dev.javabyte.config.EmulatorConfig.EntryPoint entry = new dev.javabyte.config.EmulatorConfig.EntryPoint();
            entry.type = "method";
            entry.className = module;
            entry.method = "key";
            config.entryPoints.add(entry);
        }
        List<String> details = Fixtures.run(config).runs().stream().map(Report.Run::detail).filter(java.util.Objects::nonNull).toList();
        String keys = "dev.javabyte.guest.FailedInitialisers$Keys";
        assertEquals(2, details.size(), details.toString());
        for (String detail : details) {
            List<String> lines = detail.lines().map(line -> line.strip().replaceAll("FailedInitialisers.java:\\d+", "line")).toList();
            int wrapped = lines.indexOf("caused by java.lang.IllegalStateException: java.lang.IllegalStateException");
            assertTrue(wrapped > 0, detail);
            assertEquals(List.of("at " + keys + ".<clinit>(line)", "caused by java.lang.IllegalStateException: null",
                    "at " + keys + ".build(line)", "at " + keys + ".<clinit>(line)"), lines.subList(wrapped + 1, lines.size()), detail);
        }
        assertTrue(details.get(0).startsWith("java.lang.ExceptionInInitializerError: null"), details.get(0));
        assertTrue(details.get(1).startsWith("java.lang.NoClassDefFoundError: Could not initialize class " + module), details.get(1));

        List<String> java8 = Fixtures.stdout(Fixtures.run(Fixtures.config(Path.of(config.sample))));
        assertTrue(java8.stream().noneMatch(line -> line.contains("[in thread")), "Java 8 gives no cause: " + java8);
    }

    /**
     * A program's own objects go through ObjectOutputStream and ObjectInputStream as on a
     * real JVM: the same bytes out, the same objects back, the same refusals.
     */
    @Test
    void serializationOfOwnClassesMatchesRealJvm() throws Exception {
        List<String> expected = Fixtures.realOutputInOwnJvm(dev.javabyte.guest.Serialized.class);
        Report report = Fixtures.run(Fixtures.config(Fixtures.jar(temp, Map.of(), dev.javabyte.guest.Serialized.class)));
        assertEquals(String.join("\n", expected), String.join("\n", Fixtures.stdout(report)), Fixtures.outcomes(report));
        assertEquals(List.of(), report.events().byCategory("gap"), "no emulation gaps expected");
        assertTrue(Fixtures.stdout(report).stream().noneMatch(line -> !line.startsWith("crafted ") && (line.contains("javabyte.shell") || line.contains("javabyte$"))),
                "nothing of the generated classes shows");
        assertTrue(expected.get(0).startsWith("plain bytes 6"), "fixture self-check: " + expected.get(0));
        assertTrue(expected.stream().noneMatch(line -> line.contains(" ! ") && !line.matches("(notser|holder-notser|noctor|suid|unknown|enum const|confused|crafted) .*")),
                "fixture self-check: only the refusals fail on a real JVM");
    }
}
