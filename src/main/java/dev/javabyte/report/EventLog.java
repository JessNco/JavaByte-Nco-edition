package dev.javabyte.report;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Collects {@link Event}s for the report and mirrors them to a text trace as they happen.
 *
 * <p>Events are streamed to the trace immediately so that a run which is killed, or which hangs
 * inside a real JDK call, still leaves evidence of everything up to that point.
 */
public final class EventLog {

    private final List<Event> events = new ArrayList<>();
    private final Map<String, Integer> counts = new LinkedHashMap<>();
    private final Set<String> seen = new HashSet<>();
    private final int maxPerCategory;
    private final Writer trace;
    private Supplier<String> callerSupplier = () -> null;
    private java.util.function.Consumer<Event> listener = event -> {};
    private long seq;
    private final Steering steering = new Steering();
    /** Every event recorded, including those only counted because their category was full. */
    private long activity;

    /**
     * @param maxPerCategory events stored per category before further ones are only counted
     * @param trace          text sink for the live trace, or null for none
     */
    public EventLog(int maxPerCategory, Writer trace) {
        this.maxPerCategory = maxPerCategory;
        this.trace = trace;
    }

    /** Receives each stored event as it is recorded, for live displays. */
    public void setListener(java.util.function.Consumer<Event> listener) {
        this.listener = listener;
    }

    /** Supplies the current guest location; set once the interpreter exists. */
    public void setCallerSupplier(Supplier<String> supplier) {
        this.callerSupplier = supplier;
    }

    /** Records an event. {@code keyValues} alternates keys and values. */
    public void add(String category, String action, Object... keyValues) {
        record(category, action, toMap(keyValues));
    }

    /**
     * Records an event only the first time a given {@code dedupeKey} is seen.
     *
     * <p>String decryptors and polling loops repeat the same fact thousands of times. Keeping one
     * copy keeps the report readable and stops a hot loop from exhausting the category budget.
     *
     * @return true if the event was stored: it was not a repeat and its category had room
     */
    public boolean addOnce(String dedupeKey, String category, String action, Object... keyValues) {
        if (counts.getOrDefault(category, 0) >= maxPerCategory) {
            // The category is full, so the event would not be stored anyway. Skipping the
            // "seen" set here keeps memory bounded on runs that produce endless new values.
            counts.merge(category, 1, Integer::sum);
            return false;
        }
        if (seen.add(category + '\u0000' + dedupeKey)) {
            record(category, action, toMap(keyValues));
            return true;
        }
        return false;
    }

    private void record(String category, String action, Map<String, Object> data) {
        activity++;
        int count = counts.merge(category, 1, Integer::sum);
        if (count > maxPerCategory) {
            return; // counted in the summary, but not stored
        }
        Event event = new Event(seq++, category, action, callerSupplier.get(), data);
        events.add(event);
        writeLine(event.toLine()); // already made visible by toLine()
        // Each event reaches the file before the next one is recorded, so a run that is killed
        // or hangs still leaves its evidence on disk. Events are rare next to instructions, so
        // this costs little; the measurement is in docs/TESTING.md.
        flush();
        listener.accept(event);
    }

    /**
     * How many events have been recorded so far, counting those a full category only counted.
     * A repeat that {@link #addOnce} skipped is not counted. The interpreter compares this
     * number over time to notice a loop that does nothing the report could show.
     */
    public long activity() {
        return activity;
    }

    /**
     * Writes a free-form line to the trace only (method and instruction tracing). The line
     * holds the sample's own names and values, so it is made visible first ({@link Text}).
     */
    public void writeTrace(String line) {
        writeLine(Text.visible(line));
    }

    private void writeLine(String line) {
        if (trace == null) {
            return;
        }
        try {
            trace.write(line);
            trace.write('\n');
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Pushes the trace to disk, so a run that is killed still leaves what it recorded. */
    public void flush() {
        if (trace == null) {
            return;
        }
        try {
            trace.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** What stopped the run and which overrides took effect; beside the events, since the same code reports both. */
    public Steering steering() {
        return steering;
    }

    public List<Event> events() {
        return events;
    }

    /** Total events observed per category, including those dropped by the per-category cap. */
    public Map<String, Integer> counts() {
        return counts;
    }

    /**
     * Events per category that were counted but not stored because the category was full.
     * Empty for most runs; a non-empty map tells a reader that {@link #events()} is incomplete
     * without making them compare counts.
     */
    public Map<String, Integer> dropped() {
        Map<String, Integer> dropped = new java.util.TreeMap<>();
        counts.forEach((category, count) -> {
            if (count > maxPerCategory) {
                dropped.put(category, count - maxPerCategory);
            }
        });
        return dropped;
    }

    public List<Event> byCategory(String category) {
        return events.stream().filter(event -> event.category().equals(category)).toList();
    }

    private static Map<String, Object> toMap(Object[] keyValues) {
        Map<String, Object> data = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            if (keyValues[i + 1] != null) {
                data.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
            }
        }
        return data;
    }
}
