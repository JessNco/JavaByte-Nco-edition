package dev.javabyte;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import dev.javabyte.cli.Main;
import dev.javabyte.config.ConfigLoader;
import dev.javabyte.config.ConfigLoader.ConfigException;
import dev.javabyte.config.EmulatorConfig;
import dev.javabyte.guest.Basics;
import dev.javabyte.guest.Concurrency;
import dev.javabyte.guest.sim.Dice;
import dev.javabyte.guest.sim.HiddenDice;
import dev.javabyte.guest.sim.HttpRat;
import dev.javabyte.guest.sim.Limits;
import dev.javabyte.report.Event;
import dev.javabyte.report.Report;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The promises made to people and programs that drive the tool: how a config is read, what
 * each command prints and returns, and what a report contains.
 *
 * <p>These are the parts scripts and AI agents depend on, so a failure here means a caller
 * somewhere would break, even if the emulation itself is still correct. Changing an
 * expectation in this class is a change to the public interface; see CONTRIBUTING.md.
 */
class ContractTest {

    @TempDir
    Path temp;

    private Path basics;

    @BeforeEach
    void buildSample() throws IOException {
        basics = Fixtures.jar(temp, Map.of(), Basics.class);
    }

    /** What one command-line invocation produced. */
    private record Cli(int exitCode, String out, String err) {
        JsonNode json() throws IOException {
            return ConfigLoader.json().readTree(out);
        }
    }

    /** Runs the command line in this JVM with both output streams captured. */
    private static Cli cli(String... args) {
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
        try {
            int code = Main.execute(args);
            return new Cli(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
        }
    }

    private Path write(String name, String text) throws IOException {
        return Files.writeString(temp.resolve(name), text);
    }

    // ------------------------------------------------------------------ configuration

    @Test
    void yamlAndJsonConfigsAreEquivalent() throws IOException {
        EmulatorConfig yaml = ConfigLoader.load(write("a.yaml", "sample: x.jar\nlimits:\n  maxSleeps: 7\nenvironment: {os: linux}\n"), List.of());
        EmulatorConfig json = ConfigLoader.load(
                write("a.json", "{\"sample\":\"x.jar\",\"limits\":{\"maxSleeps\":7},\"environment\":{\"os\":\"linux\"}}"), List.of());
        assertEquals(ConfigLoader.toYaml(yaml), ConfigLoader.toYaml(json));
        assertEquals(7, yaml.limits.maxSleeps);
        assertEquals("linux", yaml.environment.os);
    }

    @Test
    void emptyConfigGivesTheDocumentedDefaults() throws IOException {
        EmulatorConfig config = ConfigLoader.load(write("empty.yaml", ""), List.of());
        assertEquals("windows", config.environment.os);
        assertEquals("respond", config.network.mode);
        assertEquals(120, config.limits.timeoutSeconds);
        assertEquals("phantom", config.policy.onBlocked);
        // The printed defaults must themselves be a loadable config.
        EmulatorConfig reloaded = ConfigLoader.load(write("defaults.yaml", ConfigLoader.toYaml(new EmulatorConfig())), List.of());
        assertEquals(ConfigLoader.toYaml(config), ConfigLoader.toYaml(reloaded));
    }

    @Test
    void overridesKeepTheirTypesAndCreateMissingSections() throws IOException {
        EmulatorConfig config = ConfigLoader.load(write("o.yaml", "limits: {maxSleeps: 7}\n"), List.of(
                "limits.timeoutSeconds=30",
                "limits.maxSleeps=9",
                "environment.os=linux",
                "threads.runShutdownHooks=false",
                "classpath=[a.jar, b.jar]",
                "environment.env={APPDATA: 'C:\\Temp'}"));
        assertEquals(30, config.limits.timeoutSeconds);
        assertEquals(9, config.limits.maxSleeps, "a later override wins over the file");
        assertEquals("linux", config.environment.os);
        assertFalse(config.threads.runShutdownHooks);
        assertEquals(List.of("a.jar", "b.jar"), config.classpath);
        // A key that itself contains dots (user.dir) cannot be addressed by a dotted path; the
        // whole map is given as an inline value instead.
        assertEquals(Map.of("APPDATA", "C:\\Temp"), config.environment.env);
    }

    /** Every mistake a config can contain must be refused before the run, naming the offending key. */
    @Test
    void invalidConfigsAreRejectedWithTheKeyNamed() {
        Map<String, String> cases = Map.ofEntries(
                Map.entry("limitz: {}", "limitz"),
                Map.entry("limits: {maxSleep: 3}", "maxSleep"),
                Map.entry("environment: {os: macos}", "environment.os"),
                Map.entry("network: {mode: live}", "network.mode"),
                Map.entry("policy: {onBlocked: ignore}", "policy.onBlocked"),
                Map.entry("threads: {mode: parallel}", "threads.mode"),
                Map.entry("limits: {timeoutSeconds: 0}", "timeoutSeconds"),
                Map.entry("limits: {maxSleeps: -1}", "maxSleeps"),
                Map.entry("entryPoints: [{type: agent}]", "entryPoints[0].type"),
                Map.entry("entryPoints: [{type: method, class: A}]", "entryPoints[0].method"),
                Map.entry("hooks: [{action: return}]", "hooks[0].method"),
                Map.entry("hooks: [{method: 'A.b', action: explode}]", "hooks[0].action"),
                Map.entry("hooks: [{method: 'A.b', action: run-argument, argument: -1}]", "hooks[0].argument"),
                Map.entry("hooks: [{method: 'A.b', action: skip, argument: 0}]", "hooks[0].argument"),
                Map.entry("network: {http: [{url: a}, {body: x}]}", "network.http[1].url"),
                Map.entry("network: {http: [{url: '(unclosed'}]}", "network.http[0].url"),
                Map.entry("processes: [{command: '['}]", "processes[0].command"),
                Map.entry("environment: {clockStart: yesterday}", "environment.clockStart"),
                Map.entry("limits: [1, 2]", "limits must be a mapping"),
                Map.entry("classpath: lib.jar", "classpath must be a list"),
                Map.entry("threads: {runShutdownHooks: maybe}", "true or false"),
                Map.entry("- a\n- b", "mapping"),
                Map.entry("limits: {timeoutSeconds: soon}", "timeoutSeconds"));
        cases.forEach((text, expectedInMessage) -> {
            ConfigException failure = assertThrows(ConfigException.class,
                    () -> ConfigLoader.load(write("bad.yaml", text), List.of()), text);
            assertTrue(failure.getMessage().contains(expectedInMessage),
                    "message for [" + text + "] should mention " + expectedInMessage + ": " + failure.getMessage());
        });
        assertThrows(ConfigException.class, () -> ConfigLoader.load(null, List.of("no-equals-sign")));
        assertThrows(ConfigException.class, () -> ConfigLoader.load(temp.resolve("absent.yaml"), List.of()));
    }

    /** Examples that stop loading are worse than no examples. */
    @Test
    void shippedExampleConfigsLoad() throws IOException {
        try (Stream<Path> examples = Files.list(Path.of("examples"))) {
            List<Path> files = examples.filter(file -> file.toString().endsWith(".yaml")).toList();
            assertFalse(files.isEmpty());
            for (Path file : files) {
                ConfigLoader.load(file, List.of());
            }
        }
    }

    // ------------------------------------------------------------------ command line

    @Test
    void runWritesReportTraceAndArtifacts() throws IOException {
        Path out = temp.resolve("out");
        Cli result = cli("run", basics.toString(), "-o", out.toString(), "--json");
        assertEquals(0, result.exitCode(), result.err());

        JsonNode printed = result.json();
        JsonNode saved = ConfigLoader.json().readTree(out.resolve("report.json").toFile());
        assertEquals(saved, printed, "--json must print exactly what report.json holds");
        assertEquals(1, printed.get("schemaVersion").asInt());
        for (String field : List.of("tool", "sample", "runs", "summary", "blockers", "interventions", "artifacts", "events", "config")) {
            assertTrue(printed.has(field), "report is missing '" + field + "'");
        }
        for (String field : List.of("instructions", "eventCounts", "eventsDropped", "processes", "httpRequests", "connections",
                "dnsLookups", "filesWritten", "classesDefined", "nativeLibraries", "blockedCalls", "gaps")) {
            assertTrue(printed.get("summary").has(field), "summary is missing '" + field + "'");
        }
        assertEquals(64, printed.get("sample").get("sha256").asText().length());

        long previous = -1;
        for (JsonNode event : printed.get("events")) {
            for (String field : List.of("seq", "category", "action", "data")) {
                assertTrue(event.has(field), "event is missing '" + field + "': " + event);
            }
            assertTrue(event.get("seq").asLong() > previous, "event numbers must increase");
            previous = event.get("seq").asLong();
        }
        assertEquals(printed.get("events").size(), Files.readAllLines(out.resolve("trace.log")).size(),
                "the trace holds one line per event");
        for (JsonNode artifact : printed.get("artifacts")) {
            assertTrue(Files.isRegularFile(out.resolve(artifact.asText())), "listed artifact does not exist: " + artifact);
        }
    }

    @Test
    void textSummaryNamesTheReportFile() {
        Path out = temp.resolve("text-out");
        Cli result = cli("run", basics.toString(), "-o", out.toString());
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("report.json"), result.out());
        assertTrue(result.out().contains("completed"), result.out());
    }

    @Test
    void exitCodesFollowTheDocumentation() throws IOException {
        Path limits = Fixtures.jar(Files.createDirectory(temp.resolve("limits")), Map.of(), Limits.class);
        String out = temp.resolve("codes").toString();

        assertEquals(3, cli("run", limits.toString(), "-o", out, "-s", "entryPoints=[{args: [spin]}]",
                "-s", "limits.maxInstructions=100000", "-s", "output.console=quiet").exitCode(), "instruction limit");
        assertEquals(3, cli("run", limits.toString(), "-o", out, "-s", "entryPoints=[{args: [spin]}]",
                "-s", "limits.timeoutSeconds=1", "-s", "output.console=quiet").exitCode(), "time limit");
        assertEquals(0, cli("run", limits.toString(), "-o", out, "-s", "entryPoints=[{args: [beacon]}]",
                "-s", "output.console=quiet").exitCode(), "a sleep budget is a normal end, not a limit failure");

        Cli unknownKey = cli("run", basics.toString(), "-o", out, "-s", "limits.maxSleep=1");
        assertEquals(2, unknownKey.exitCode());
        assertTrue(unknownKey.err().contains("maxSleep"), unknownKey.err());

        Cli noSample = cli("run", "-o", out);
        assertEquals(2, noSample.exitCode(), noSample.err());
        Cli missingSample = cli("run", temp.resolve("nothing.jar").toString(), "-o", out);
        assertEquals(2, missingSample.exitCode(), missingSample.err());
        Cli notAJar = cli("run", write("notes.txt", "plain text").toString(), "-o", out);
        assertEquals(2, notAJar.exitCode(), notAJar.err());
        Cli rootOnClassPath = cli("run", basics.toString(), "-o", out, "-s", "classpath=['" + temp.getRoot() + "']",
                "-s", "output.console=quiet");
        assertEquals(2, rootOnClassPath.exitCode(), rootOnClassPath.err());
        assertTrue(rootOnClassPath.err().contains("root directory"), rootOnClassPath.err());
        Cli missingOnClassPath = cli("run", basics.toString(), "-o", out, "-s", "classpath=['" + temp.resolve("no-such.jar") + "']",
                "-s", "output.console=quiet");
        assertEquals(2, missingOnClassPath.exitCode(), missingOnClassPath.err());
        assertTrue(missingOnClassPath.err().contains("does not exist"), missingOnClassPath.err());
        Cli badEntry = cli("run", basics.toString(), "-o", out, "-s", "entryPoints=[{type: method, class: No.Such, method: run}]",
                "-s", "output.console=quiet");
        assertEquals(2, badEntry.exitCode(), badEntry.err());

        assertEquals(2, cli().exitCode(), "no arguments prints usage");
        assertEquals(2, cli("frobnicate").exitCode(), "unknown command");
        assertEquals(0, cli("--help").exitCode());
        assertEquals(0, cli("--version").exitCode());
    }

    @Test
    void quietConsoleStillWritesTheReport() {
        Path out = temp.resolve("quiet");
        Cli result = cli("run", basics.toString(), "-o", out.toString(), "-s", "output.console=quiet");
        assertEquals("", result.out());
        assertTrue(Files.isRegularFile(out.resolve("report.json")));
    }

    @Test
    void inspectDescribesTheSampleWithoutRunningIt() throws IOException {
        Cli result = cli("inspect", "--json", basics.toString());
        assertEquals(0, result.exitCode(), result.err());
        JsonNode description = result.json();
        assertEquals(Basics.class.getName(), description.get("mainClass").asText().replace('/', '.'));
        for (String field : List.of("mainCandidates", "classLoaders", "nativeMethodCount", "largestResources")) {
            assertTrue(description.has(field), "inspect output is missing '" + field + "' (AGENTS.md names it)");
        }
        assertEquals(0, cli("inspect", basics.toString()).exitCode());
        assertEquals(2, cli("inspect", temp.resolve("nothing.jar").toString()).exitCode());
        assertEquals(2, cli("inspect", write("notes.txt", "plain text").toString()).exitCode(), "not a jar or class file");

        // A folder of classes, which 'run' also accepts.
        Path folder = Files.createDirectories(temp.resolve("classes/dev/javabyte/guest"));
        Files.write(folder.resolve("Basics.class"), Fixtures.classBytes(Basics.class));
        Cli fromFolder = cli("inspect", "--json", temp.resolve("classes").toString());
        assertEquals(0, fromFolder.exitCode(), fromFolder.err());
        assertTrue(fromFolder.json().get("mainCandidates").toString().contains("dev/javabyte/guest/Basics"), fromFolder.out());
    }

    @Test
    void disasmPrintsInstructionsWithoutRunningAnything() throws IOException {
        Path classFile = Files.write(temp.resolve("Basics.class"), Fixtures.classBytes(Basics.class));
        Cli single = cli("disasm", classFile.toString());
        assertEquals(0, single.exitCode(), single.err());
        assertTrue(single.out().contains("class dev/javabyte/guest/Basics"), single.out());
        assertTrue(single.out().contains("public static main([Ljava/lang/String;)V"), "methods are listed");
        assertTrue(single.out().contains("INVOKESTATIC") || single.out().contains("INVOKEVIRTUAL"), "instructions are listed");

        // A class inside a jar, named with dots or slashes.
        Cli inJar = cli("disasm", basics.toString(), "--class", Basics.class.getName());
        assertEquals(0, inJar.exitCode(), inJar.err());
        assertEquals(single.out(), inJar.out());
        assertEquals(0, cli("disasm", basics.toString(), "--class", "dev/javabyte/guest/Basics").exitCode());

        // Problems are usage errors with the reason, never a crash.
        assertEquals(2, cli("disasm", basics.toString()).exitCode(), "a jar needs --class");
        assertEquals(2, cli("disasm", basics.toString(), "--class", "no.Such").exitCode());
        assertEquals(2, cli("disasm", write("notes.txt", "plain text").toString()).exitCode());
        assertEquals(2, cli("disasm", temp.resolve("missing.class").toString()).exitCode());
        byte[] damaged = Fixtures.classBytes(Basics.class);
        Path cut = Files.write(temp.resolve("Cut.class"), java.util.Arrays.copyOf(damaged, damaged.length / 2));
        Cli broken = cli("disasm", cut.toString());
        assertEquals(2, broken.exitCode(), broken.err());
        assertTrue(broken.err().contains("damaged"), broken.err());
    }

    @Test
    void initPrintsAConfigThatRuns() throws IOException {
        Cli init = cli("init", basics.toString());
        assertEquals(0, init.exitCode(), init.err());
        Path config = write("generated.yaml", init.out());
        Cli run = cli("run", "-c", config.toString(), "-o", temp.resolve("init-out").toString(), "--json");
        assertEquals(0, run.exitCode(), run.err());
        assertEquals("completed", run.json().get("runs").get(0).get("outcome").asText());
    }

    @Test
    void defaultsAndPolicyArePrintable() throws IOException {
        Cli yaml = cli("defaults");
        assertEquals(0, yaml.exitCode());
        ConfigLoader.load(write("printed-defaults.yaml", yaml.out()), List.of());
        assertTrue(cli("defaults", "--json").json().has("limits"));

        Cli policy = cli("policy");
        assertEquals(0, policy.exitCode());
        assertTrue(policy.out().contains("java/lang/String"), "the allow-list should be printed");

        // The JSON form lists every rule of the text form, with its effect, section and note.
        var rules = cli("policy", "--json").json().get("rules");
        long ruleLines = policy.out().lines().map(String::strip).filter(l -> !l.isEmpty() && !l.startsWith("#")).count();
        assertEquals(ruleLines, rules.size());
        var string = rules.get(1);
        assertEquals("java/lang/String", string.get("rule").asText());
        assertTrue(string.get("allow").asBoolean());
        assertEquals("core language types", string.get("section").asText());
        var timer = java.util.stream.StreamSupport.stream(rules.spliterator(), false)
                .filter(r -> r.get("rule").asText().equals("java/util/Timer")).findFirst().orElseThrow();
        assertFalse(timer.get("allow").asBoolean(), "a ! rule is a deny");
        assertTrue(timer.get("note").asText().startsWith("Exceptions to the java/util tree"), timer.toString());
    }

    // ------------------------------------------------------------------ determinism

    /** What an event says, without the sequence number. */
    private static List<String> lines(Report report) {
        return report.events().events().stream().map(Event::toLine).toList();
    }

    /**
     * Two runs of the same sample with the same config must give the same report. Analysts
     * compare runs to see the effect of a config change; noise between identical runs would
     * make that impossible. The fixtures cover hash ordering, network traffic, several threads
     * and, in {@link Dice} and {@link HiddenDice}, every source of randomness and time, including
     * what the JDK draws for itself.
     */
    @Test
    void identicalRunsGiveIdenticalReports() throws IOException {
        for (Class<?> fixture : List.of(Basics.class, Concurrency.class, HttpRat.class, Dice.class, HiddenDice.class)) {
            Path jar = Fixtures.jar(Files.createTempDirectory(temp, "det"), Map.of(), fixture);
            Report first = Fixtures.run(repeatable(jar, 7L));
            Thread.onSpinWait();
            Report second = Fixtures.run(repeatable(jar, 7L));
            assertEquals(lines(first), lines(second), fixture.getSimpleName() + " differed between two identical runs");
            assertEquals(first.runs(), second.runs());
        }
    }

    private static EmulatorConfig repeatable(Path jar, Long seed) {
        EmulatorConfig config = Fixtures.config(jar);
        config.environment.clockStart = "2024-03-01T09:00:00Z";
        config.environment.randomSeed = seed;
        return config;
    }

    /** The seed must really drive the numbers: another seed, or none, gives another run. */
    @Test
    void randomSeedSelectsTheRandomNumbers() throws IOException {
        Path jar = Fixtures.jar(Files.createDirectory(temp.resolve("dice")), Map.of(), Dice.class);
        List<String> seven = Fixtures.stdout(Fixtures.run(repeatable(jar, 7L)));
        List<String> eight = Fixtures.stdout(Fixtures.run(repeatable(jar, 8L)));
        List<String> entropy = Fixtures.stdout(Fixtures.run(repeatable(jar, null)));
        assertEquals(8, seven.size(), seven.toString());
        for (int line : new int[] {0, 1, 3, 4, 5}) {
            assertFalse(seven.get(line).equals(eight.get(line)), "seed had no effect on: " + seven.get(line));
            assertFalse(seven.get(line).equals(entropy.get(line)), "real entropy matched the seeded value: " + seven.get(line));
        }
        // A generator the sample seeds itself keeps its own stream, as on a real JVM.
        assertEquals("seeded " + new java.util.Random(42).nextInt(1_000_000), seven.get(2));
        assertEquals(seven.get(2), entropy.get(2));
        assertEquals(seven.get(6), eight.get(6), "the clock does not depend on the seed");
        // clockStart plus the 90 simulated seconds, on every clock the JDK offers. The virtual
        // clock also moves on with each instruction and each read, hence the small tolerances
        // (and a whole second prints without a fraction).
        assertTrue(seven.get(6).matches("time 17092836900\\d\\d slept 900\\d\\d"), seven.get(6));
        assertTrue(seven.get(7).matches("date \\d{1,2} calendar \\d{1,2} gregorian \\d{1,2} instant \\d{1,2} clock \\d{1,2} zoned \\d{1,2}"
                + " utc-date 2024-03-01 utc-time 2024-03-01T09:01:30(\\.0\\d\\d)?"), seven.get(7));
        assertTrue(seven.get(5).matches("uuid [0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"), seven.get(5));
        assertTrue(seven.get(4).matches("thread-local 1\\d\\d -?\\d+"), "bounds must still be honoured: " + seven.get(4));
    }

    /** The cap on stored events is visible in the summary, so a truncated report cannot pass for a full one. */
    @Test
    void droppedEventsAreCountedInTheSummary() throws IOException {
        EmulatorConfig config = Fixtures.config(Fixtures.jar(Files.createDirectory(temp.resolve("flood")), Map.of(), Limits.class));
        EmulatorConfig.EntryPoint entry = new EmulatorConfig.EntryPoint();
        entry.args.add("flood");
        config.entryPoints.add(entry);
        config.limits.maxEventsPerCategory = 50;
        Report report = Fixtures.run(config);

        assertEquals(50, report.events().byCategory("console").size());
        Map<?, ?> summary = (Map<?, ?>) report.toMap().get("summary");
        assertEquals(Map.of("console", 452), summary.get("eventsDropped"), "500 lines, the two framing lines, 50 kept");
        assertEquals(1, Fixtures.events(report, "process", "exec").size(), "other categories are unaffected by a full one");
    }

    // ------------------------------------------------------------------ validate and schema

    @Test
    void validateListsEveryProblemWithItsKey() throws IOException {
        Path config = write("many.yaml", String.join("\n",
                "limitz: {}",
                "limits: {maxSleep: 3, timeoutSeconds: soon}",
                "environment: {os: macos, clockStart: yesterday}",
                "network: {http: [{url: x}, {body: y}]}",
                "entryPoints: [{type: method}]", ""));
        Cli result = cli("validate", "-c", config.toString(), "--json");
        assertEquals(2, result.exitCode());
        JsonNode answer = result.json();
        assertFalse(answer.get("valid").asBoolean());
        List<String> keys = new java.util.ArrayList<>();
        answer.get("problems").forEach(p -> keys.add(p.get("key").asText()));
        assertEquals(List.of("limitz", "limits.maxSleep", "limits.timeoutSeconds", "environment.os", "entryPoints[0].class",
                "entryPoints[0].method", "environment.clockStart", "network.http[1].url"), keys,
                "structural problems first, then rules involving several options, all in one pass");
        assertTrue(answer.get("problems").get(1).get("message").asText().contains("did you mean 'limits.maxSleeps'"));

        Cli text = cli("validate", "-c", config.toString());
        assertEquals(2, text.exitCode());
        assertTrue(text.out().startsWith("8 problems:"), text.out());

        assertEquals(0, cli("validate", "-c", write("ok.yaml", "limits: {maxSleeps: 3}\n").toString()).exitCode());
        assertEquals(0, cli("validate").exitCode(), "no config at all is valid: everything has a default");
        Cli broken = cli("validate", "-c", write("broken.yaml", "limits: {maxSleeps: [\n").toString(), "--json");
        assertEquals(2, broken.exitCode());
        assertTrue(broken.json().get("problems").get(0).get("message").asText().contains("line"), "syntax errors name the line");

        // run refuses the same config with the same messages.
        Cli run = cli("run", basics.toString(), "-c", config.toString());
        assertEquals(2, run.exitCode());
        assertTrue(run.err().contains("8 problems"), run.err());
    }

    @Test
    void validateAgreesWithOverrides() throws IOException {
        Path config = write("fixable.yaml", "limits: {timeoutSeconds: 0}\n");
        assertEquals(2, cli("validate", "-c", config.toString()).exitCode());
        assertEquals(0, cli("validate", "-c", config.toString(), "-s", "limits.timeoutSeconds=30").exitCode());
    }

    @Test
    void schemaDescribesEveryOption() throws IOException {
        JsonNode schema = cli("schema", "--json").json();
        assertEquals(1, schema.get("schemaVersion").asInt());
        java.util.Map<String, JsonNode> byPath = new java.util.LinkedHashMap<>();
        schema.get("options").forEach(o -> byPath.put(o.get("path").asText(), o));
        for (JsonNode option : byPath.values()) {
            assertTrue(option.hasNonNull("description") && option.get("description").asText().length() > 10,
                    "every option needs a description: " + option);
        }
        assertEquals("integer", byPath.get("limits.timeoutSeconds").get("type").asText());
        assertEquals(120, byPath.get("limits.timeoutSeconds").get("default").asInt());
        assertEquals(List.of("windows", "linux"),
                java.util.stream.StreamSupport.stream(byPath.get("environment.os").get("allowed").spliterator(), false).map(JsonNode::asText).toList());
        assertEquals("list", byPath.get("network.http").get("type").asText());
        assertEquals("object", byPath.get("network.http").get("element").asText());
        assertTrue(byPath.containsKey("network.http[].url"), "list items are described too");
        assertTrue(byPath.containsKey("entryPoints[].class"), "the JSON name is used, not the Java field name");
        assertEquals(0, cli("schema").exitCode());

        // Every option the schema knows is documented in docs/CONFIG.md.
        String reference = Files.readString(Path.of("docs/CONFIG.md"));
        for (String path : byPath.keySet()) {
            String leaf = path.substring(path.lastIndexOf('.') + 1);
            assertTrue(reference.contains("`" + leaf + "`"), "docs/CONFIG.md does not mention " + path);
        }
    }
}
