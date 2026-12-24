package dev.javabyte.report;

import dev.javabyte.config.ConfigLoader;
import dev.javabyte.config.EmulatorConfig;
import dev.javabyte.vm.Values;
import dev.javabyte.vm.VirtualMachine;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The result of one emulation, in two renderings of the same data: JSON for tools and agents,
 * and a short text summary for people.
 *
 * <p>The JSON layout is a stable interface. Fields may be added, but existing ones should keep
 * their meaning, since scripts and prompts will be written against them.
 */
public final class Report {

    public static final String TOOL_NAME = "javabyte";
    /** Taken from the Maven build, so the version is stated in exactly one place (pom.xml). */
    public static final String TOOL_VERSION = readVersion();

    /**
     * Version of the JSON layout. Increase it only for a change that would break a reader:
     * removing or renaming a field, or changing what one means. Adding fields does not count.
     */
    public static final int SCHEMA_VERSION = 1;

    private static String readVersion() {
        try (java.io.InputStream in = Report.class.getResourceAsStream("/dev/javabyte/version.properties")) {
            java.util.Properties properties = new java.util.Properties();
            if (in != null) {
                properties.load(in);
            }
            return properties.getProperty("version", "unknown");
        } catch (IOException e) {
            return "unknown";
        }
    }

    /** How one entry point (or the tasks it queued) ended. */
    public record Run(String entry, String outcome, String detail, long instructions) {}

    private final EmulatorConfig config;
    private final Path samplePath;
    private final String sampleSha256;
    private final long sampleSize;
    private final String mainClass;
    private final VirtualMachine vm;
    private final List<Run> runs = new ArrayList<>();

    /** Starts the report of one run; the runs and the events are added as they happen. */
    public Report(EmulatorConfig config, Path samplePath, byte[] sampleBytes, String mainClass, VirtualMachine vm) {
        this.config = config;
        this.samplePath = samplePath;
        this.sampleSha256 = VirtualMachine.sha256(sampleBytes);
        this.sampleSize = sampleBytes.length;
        this.mainClass = mainClass;
        this.vm = vm;
    }

    /** Records how one entry point (or batch of queued tasks) ended. */
    public synchronized void addRun(String entry, String outcome, String detail, long instructions) {
        Run run = new Run(entry, outcome, detail, instructions);
        runs.add(run);
        runListener.accept(run);
    }

    private java.util.function.Consumer<Run> runListener = run -> {};

    /** Receives each finished entry point as it is added. */
    public void setRunListener(java.util.function.Consumer<Run> listener) {
        this.runListener = listener;
    }

    public String samplePath() {
        return samplePath.toString();
    }

    public String sampleSha256() {
        return sampleSha256;
    }

    public long sampleSize() {
        return sampleSize;
    }

    public String mainClass() {
        return mainClass;
    }

    /** Called once execution has stopped; reserved for derived data. */
    public void complete() {
        vm.events.flush();
    }

    public List<Run> runs() {
        return runs;
    }

    public EventLog events() {
        return vm.events;
    }

    public boolean hasOutcome(String outcome) {
        return runs.stream().anyMatch(run -> run.outcome().equals(outcome));
    }

    /** True if any part of the run was cut short by a budget rather than ending by itself. */
    public boolean stoppedByLimit() {
        return hasOutcome("timeout") || hasOutcome("instruction-limit");
    }

    // ------------------------------------------------------------------ JSON

    /**
     * The whole report as the document {@code report.json} holds; its layout is versioned by
     * {@code schemaVersion}.
     */
    public Map<String, Object> toMap() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schemaVersion", SCHEMA_VERSION);
        root.put("tool", Map.of("name", TOOL_NAME, "version", TOOL_VERSION));

        Map<String, Object> sample = new LinkedHashMap<>();
        sample.put("path", samplePath.toString());
        sample.put("sha256", sampleSha256);
        sample.put("size", sampleSize);
        sample.put("mainClass", mainClass);
        sample.put("classCount", vm.classes.classNames().size());
        sample.put("virtualPath", vm.env.samplePath());
        root.put("sample", sample);

        root.put("runs", runs);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("instructions", vm.instructionCount());
        summary.put("eventCounts", vm.events.counts());
        summary.put("eventsDropped", vm.events.dropped());
        summary.put("processes", values("process", "exec", "command"));
        summary.put("httpRequests", values("net", "http", "url"));
        summary.put("connections", values("net", "connect", "endpoint"));
        summary.put("dnsLookups", values("net", "dns", "host"));
        summary.put("filesWritten", values("file", "write", "path"));
        summary.put("classesDefined", values("class", "define", "name"));
        summary.put("nativeLibraries", values("native", "load-library", "library"));
        summary.put("blockedCalls", values("policy", "blocked", "member"));
        summary.put("gaps", vm.events.byCategory("gap").size());
        root.put("summary", summary);

        root.put("blockers", vm.events.steering().blockers());
        root.put("interventions", vm.events.steering().interventions(config));
        root.put("artifacts", vm.artifacts.saved());
        root.put("events", vm.events.events());
        root.put("config", config);
        return root;
    }

    /** Distinct values of one data field across events of a kind, in first-seen order. */
    private List<Object> values(String category, String action, String field) {
        // A LinkedHashSet removes repeats while keeping first-seen order, without the
        // quadratic cost of searching a list for every event.
        java.util.Set<Object> values = new java.util.LinkedHashSet<>();
        for (Event event : vm.events.events()) {
            Object value = event.data().get(field);
            if (event.category().equals(category) && event.action().equals(action) && value != null) {
                values.add(value);
            }
        }
        return new ArrayList<>(values);
    }

    public void writeJson(Path file) throws IOException {
        Files.writeString(file, toJson());
    }

    /**
     * The report as JSON text, with strings from the sample exactly as they were (the encoder
     * escapes control characters, and half a surrogate pair is written as an escape so that
     * the text can always be stored as UTF-8).
     */
    public String toJson() {
        try {
            return Text.jsonSafe(ConfigLoader.json().writeValueAsString(toMap()));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ text

    /** Maximum lines shown per section of the text summary; the JSON report has everything. */
    private static final int SECTION_LIMIT = 25;

    /**
     * The summary for a person. Text from the sample is shown on one line each with control
     * characters escaped ({@link Text}).
     */
    public String toText() {
        StringBuilder text = new StringBuilder();
        text.append("JavaByte ").append(TOOL_VERSION).append(" report\n");
        text.append("  sample   ").append(Text.visible(String.valueOf(samplePath))).append("  (").append(sampleSize).append(" bytes)\n");
        text.append("  sha256   ").append(sampleSha256).append('\n');
        text.append("  classes  ").append(vm.classes.classNames().size())
                .append(mainClass == null ? "" : "   Main-Class: " + Text.visible(mainClass)).append('\n');
        text.append("  executed ").append(vm.instructionCount()).append(" instructions\n\n");

        text.append("Outcome\n");
        for (Run run : runs) {
            text.append("  ").append(Text.visible(run.entry())).append(": ").append(run.outcome());
            if (run.detail() != null) {
                text.append(" - ").append(Text.visible(run.detail().lines().findFirst().orElse("")));
            }
            text.append('\n');
        }

        list(text, "What stopped it early", vm.events.steering().blockers(), blocker -> blocker.get("where") + ": " + blocker.get("why")
                + (blocker.containsKey("try") ? " Try: " + json(blocker.get("try")) : ""));
        list(text, "Overrides in effect (say so in a finding)", vm.events.steering().interventions(config),
                used -> used.get("setting") + ": " + used.get("what") + (used.containsKey("count") ? " (" + used.get("count") + "x)" : ""));

        section(text, "Processes the sample tried to launch", "process", "exec", "command");
        section(text, "HTTP requests", "net", "http", "url");
        section(text, "Socket connections", "net", "connect", "endpoint");
        section(text, "DNS lookups", "net", "dns", "host");
        section(text, "Files written", "file", "write", "path");
        section(text, "Classes defined at run time", "class", "define", "name");
        section(text, "Native libraries loaded", "native", "load-library", "library");
        section(text, "Classes looked up by name", "reflect", "forName", "name");
        section(text, "Strings returned by static methods (likely decrypted)", "string", "returned", "value");
        section(text, "Cipher keys", "crypto", "cipher-init", Report::keyLine);
        section(text, "Keys derived from passwords", "crypto", "key-derivation", Report::keyLine);
        section(text, "Cipher output (decrypted data appears here)", "crypto", "cipher-output",
                event -> Values.truncate(String.valueOf(event.data().get("preview")), SUMMARY_VALUE_LENGTH));
        section(text, "Calls blocked by policy", "policy", "blocked", "member");
        section(text, "Emulation gaps (results here may differ from a real run)", "gap", null, event -> event.action() + " " + event.data());
        return text.toString();
    }

    /** How much of a cipher's output the text summary shows; the report holds the rest. */
    private static final int SUMMARY_VALUE_LENGTH = 300;

    /**
     * One line for a key: the algorithm, then every other field the event has, in its order
     * ({@code mode}, {@code key}, {@code iv}; or {@code password}, {@code salt}, {@code iterations},
     * {@code keyLength}, {@code key}). Fields without a value are left out.
     */
    private static String keyLine(Event event) {
        StringBuilder line = new StringBuilder(String.valueOf(event.data().get("algorithm")));
        event.data().forEach((name, value) -> {
            if (!name.equals("algorithm") && value != null) {
                line.append("  ").append(name).append('=').append(value);
            }
        });
        return line.toString();
    }

    /** A section listing one field of each event of a kind. */
    private void section(StringBuilder text, String title, String category, String action, String field) {
        section(text, title, category, action, event -> String.valueOf(event.data().get(field)));
    }

    /**
     * A section with one line per event of a kind, repeats shown once.
     *
     * @param action the events' action, or null for every event of the category
     * @param shown  what to show for an event
     */
    private void section(StringBuilder text, String title, String category, String action,
            java.util.function.Function<Event, String> shown) {
        java.util.Set<String> lines = new java.util.LinkedHashSet<>();
        for (Event event : vm.events.events()) {
            if (!event.category().equals(category) || (action != null && !event.action().equals(action))) {
                continue;
            }
            // Sample-chosen text: kept to one line each, with nothing a terminal would act on.
            lines.add(Text.visible(shown.apply(event)));
        }
        lines(text, title, lines);
    }

    private static void list(StringBuilder text, String title, List<Map<String, Object>> entries,
            java.util.function.Function<Map<String, Object>, String> shown) {
        java.util.Set<String> lines = new java.util.LinkedHashSet<>();
        entries.forEach(entry -> lines.add(Text.visible(shown.apply(entry))));
        lines(text, title, lines);
    }

    private static String json(Object value) {
        try {
            return ConfigLoader.json().writer().without(com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT)
                    .writeValueAsString(value);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void lines(StringBuilder text, String title, java.util.Set<String> lines) {
        if (lines.isEmpty()) {
            return;
        }
        text.append('\n').append(title).append(" (").append(lines.size()).append(")\n");
        lines.stream().limit(SECTION_LIMIT).forEach(line -> text.append("  ").append(line).append('\n'));
        if (lines.size() > SECTION_LIMIT) {
            text.append("  ... ").append(lines.size() - SECTION_LIMIT).append(" more in report.json\n");
        }
    }
}
