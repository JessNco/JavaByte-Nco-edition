package dev.javabyte.report;

import dev.javabyte.config.EmulatorConfig;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.objectweb.asm.Type;

/**
 * What an analyst needs to take a run past the point where it stopped: the report's
 * {@code blockers[]} (what stopped, and a config fragment to try) and {@code interventions[]}
 * (which overrides took effect, so that a finding can name them).
 *
 * <p>The emulator answers some questions with a made-up value: a placeholder's null, an empty
 * web reply, "no such file". When a task stops soon after, that answer is the likely reason.
 * The last few such answers are kept here as they are given, because the event log keeps only
 * the first of each and cannot say which came last. A blocker is an inference from order, not
 * a proof, and one with nothing to go on has no {@code try}.
 *
 * <p>Names, paths and addresses in a {@code try} come from the sample. They are only ever put
 * where the config takes a literal, and are escaped where it takes a pattern.
 */
public final class Steering {

    /** What a {@code try} holds where only the analyst can supply the value. */
    public static final String REPLACE_ME = "REPLACE-ME";

    /** The JDK interfaces a task is handed over as, which the hook action {@code run-argument} can call. */
    public static final Set<String> TASK_TYPES = Set.of("java/lang/Runnable", "java/util/concurrent/Callable",
            "java/util/function/Supplier", "java/util/function/Consumer");

    /** Why something ended: a wait that nothing ended, or an exception. They have different likely causes. */
    public enum Ending { WAIT, FAILURE }

    private enum Kind { TASK, VALUE, FILE, HTTP }

    /**
     * One made-up answer.
     *
     * @param subject the method, path or address it was about
     * @param detail  for a task the interface it was handed over as, for a value its type
     */
    private record Suspect(Kind kind, String subject, String detail, Object task, long at) {}

    private static final int SUSPECTS_KEPT = 32;
    /** A failure this many instructions after a made-up answer is no longer put down to it. */
    private static final long FAILURE_REACH = 100_000;
    private static final int HOOKS_IN_ONE_TRY = 3;
    /** A sweep can fail in thousands of classes; the first ones say what there is to say. */
    private static final int BLOCKERS_KEPT = 100;

    private final Deque<Suspect> suspects = new ArrayDeque<>();
    private final Map<String, Map<String, Object>> blockers = new LinkedHashMap<>();
    private final Map<List<String>, Integer> used = new LinkedHashMap<>();
    private Supplier<Object> currentTask = () -> null;
    private LongSupplier clock = () -> 0;

    /**
     * Connects the running machine.
     *
     * @param currentTask an object that is the same for as long as one guest thread runs
     * @param clock       instructions executed so far
     */
    public void bind(Supplier<Object> currentTask, LongSupplier clock) {
        this.currentTask = currentTask;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ made-up answers

    /** A new entry point starts: what an earlier one was told does not explain how this one ends. */
    public void newEntry() {
        suspects.clear();
    }

    /**
     * A call was answered by a placeholder.
     *
     * @param method {@code owner.name(descriptor)}
     * @param result the answer, in interpreter form
     */
    public void placeholderAnswered(String method, String desc, Object[] args, Object result) {
        Type[] types = Type.getArgumentTypes(desc);
        for (int i = 0; i < types.length && args != null && i < args.length; i++) {
            if (args[i] != null && types[i].getSort() == Type.OBJECT && TASK_TYPES.contains(types[i].getInternalName())) {
                suspect(Kind.TASK, method, types[i].getInternalName());
                return;
            }
        }
        Type type = Type.getReturnType(desc);
        boolean zero = result instanceof Number number && number.doubleValue() == 0;
        if (type.getSort() != Type.VOID && (result == null || zero)) {
            suspect(Kind.VALUE, method, type.getClassName());
        }
    }

    /** The sample was told that a file is not there. */
    public void fileMissing(String path) {
        suspect(Kind.FILE, path, null);
    }

    /** A GET that no {@code network.http} rule matched got the default empty reply. */
    public void emptyReply(String url) {
        suspect(Kind.HTTP, url, null);
    }

    private void suspect(Kind kind, String subject, String detail) {
        Object task = currentTask.get();
        // A polling loop asks one thing over and over; it must not push out everything else.
        suspects.removeIf(known -> known.kind == kind && known.subject.equals(subject) && known.task == task);
        suspects.addLast(new Suspect(kind, subject, detail, task, clock.getAsLong()));
        if (suspects.size() > SUSPECTS_KEPT) {
            suspects.removeFirst();
        }
    }

    // ------------------------------------------------------------------ blockers

    /**
     * Records that an entry point, a task or a static initialiser ended early.
     *
     * @param run     the entry point or task, as the report names it
     * @param where   the guest location, or null if unknown
     * @param ending  whether it was waiting or failed
     * @param outcome how it ended, as a phrase that completes "It ...", from the emulator
     */
    public void stopped(String run, String where, Ending ending, String outcome) {
        List<Suspect> causes = ending == Ending.WAIT ? waitCauses() : failureCauses();
        Map<String, Object> blocker = new LinkedHashMap<>();
        blocker.put("run", run);
        blocker.put("where", where == null ? "unknown" : where);
        blocker.put("why", "It " + outcome + because(causes));
        if (!causes.isEmpty()) {
            Map<String, Object> fragment = fragment(causes);
            if (causes.get(0).kind == Kind.VALUE) {
                blocker.put("returnType", causes.get(0).detail);
            }
            if (fragment != null) {
                blocker.put("try", fragment);
            }
        }
        String key = blocker.get("where") + "\n" + blocker.get("why");
        Map<String, Object> known = blockers.get(key);
        if (known != null) {
            known.merge("count", 1, (a, b) -> (Integer) a + (Integer) b);
        } else if (blockers.size() < BLOCKERS_KEPT) {
            blocker.put("count", 1);
            blockers.put(key, blocker);
        }
    }

    /** Whoever was told something may be a different thread from the one left waiting, so all count. */
    private List<Suspect> waitCauses() {
        List<Suspect> newestFirst = newestFirst();
        List<Suspect> tasks = new ArrayList<>();
        Set<String> methods = new LinkedHashSet<>();
        for (Suspect suspect : newestFirst) {
            if (suspect.kind == Kind.TASK && tasks.size() < HOOKS_IN_ONE_TRY && methods.add(suspect.subject)) {
                tasks.add(suspect);
            }
        }
        if (!tasks.isEmpty()) {
            return tasks;
        }
        // Samples look for many files that are not meant to be there, so a file comes last.
        return newestFirst.stream().filter(suspect -> suspect.kind != Kind.FILE).findFirst()
                .or(() -> newestFirst.stream().findFirst()).map(List::of).orElse(List.of());
    }

    private List<Suspect> failureCauses() {
        Object task = currentTask.get();
        long now = clock.getAsLong();
        return newestFirst().stream().filter(suspect -> suspect.kind != Kind.TASK && suspect.task == task
                && now - suspect.at <= FAILURE_REACH).findFirst().map(List::of).orElse(List.of());
    }

    private List<Suspect> newestFirst() {
        List<Suspect> list = new ArrayList<>();
        suspects.descendingIterator().forEachRemaining(list::add);
        return list;
    }

    private static String because(List<Suspect> causes) {
        if (causes.isEmpty()) {
            return "; nothing the emulator made up shortly before points to a cause.";
        }
        Suspect cause = causes.get(0);
        return switch (cause.kind) {
            case TASK -> " after handing a " + simpleName(cause.detail) + " to " + cause.subject
                    + ", a placeholder that never ran it.";
            case VALUE -> " after " + cause.subject + ", a placeholder, returned "
                    + (isPrimitive(cause.detail) ? "zero" : "null") + " where " + cause.detail + " was expected.";
            case FILE -> " after it was told that " + cause.subject + " does not exist.";
            case HTTP -> " after a GET of " + cause.subject + " got the default empty reply.";
        };
    }

    /** The config that answers differently next time, or null where a config cannot give the value. */
    private static Map<String, Object> fragment(List<Suspect> causes) {
        Suspect cause = causes.get(0);
        switch (cause.kind) {
            case TASK:
                return Map.of("hooks", causes.stream().map(task -> ordered("method", literalGlob(task.subject),
                        "action", "run-argument")).toList());
            case VALUE: {
                Object value = exampleValue(cause.detail);
                return value == null ? null : Map.of("hooks",
                        List.of(ordered("method", literalGlob(cause.subject), "action", "return", "value", value)));
            }
            case FILE:
                return Map.of("environment", Map.of("files", List.of(ordered("path", cause.subject, "text", REPLACE_ME))));
            default:
                return Map.of("network", Map.of("http", List.of(ordered("url", hostPattern(cause.subject), "body", REPLACE_ME))));
        }
    }

    /** A value of the type that differs from what was returned, or null if a hook cannot make one. */
    private static Object exampleValue(String type) {
        return switch (type) {
            case "boolean", "java.lang.Boolean" -> true;
            case "byte", "short", "int", "long", "float", "double", "java.lang.Integer" -> 1;
            case "char" -> "A";
            case "java.lang.String" -> REPLACE_ME;
            default -> null;
        };
    }

    /**
     * A hook pattern for exactly this method. A class file may name a method {@code *}, which
     * as a pattern would hook everything; {@code ?} matches the one character it stands for.
     */
    private static String literalGlob(String method) {
        return method.replace('*', '?');
    }

    /** A {@code network.http} pattern for the address's scheme, host and port. */
    private static String hostPattern(String url) {
        int host = url.indexOf("://");
        int end = host < 0 ? url.length() : host + 3;
        while (end < url.length() && "/?#".indexOf(url.charAt(end)) < 0) {
            end++;
        }
        return "^" + url.substring(0, end).replaceAll("[\\\\.\\[\\]{}()*+?^$|]", "\\\\$0") + "([/?#]|$)";
    }

    private static String simpleName(String internalName) {
        return internalName.substring(internalName.lastIndexOf('/') + 1);
    }

    private static boolean isPrimitive(String type) {
        return type.indexOf('.') < 0 && !type.endsWith("]") && Character.isLowerCase(type.charAt(0));
    }

    private static Map<String, Object> ordered(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    /** What stopped, in order, each different one once with how often it happened. */
    public List<Map<String, Object>> blockers() {
        return new ArrayList<>(blockers.values());
    }

    // ------------------------------------------------------------------ interventions

    /**
     * An override from the config changed what the sample saw.
     *
     * @param setting the config key it is under
     * @param what    which entry
     */
    public void took(String setting, String what) {
        used.merge(List.of(setting, what), 1, Integer::sum);
    }

    /**
     * Every override that took effect, with how often, then the entry points and limits that
     * are not the defaults.
     */
    public List<Map<String, Object>> interventions(EmulatorConfig config) {
        List<Map<String, Object>> list = new ArrayList<>();
        used.forEach((key, count) -> list.add(ordered("setting", key.get(0), "what", key.get(1), "count", count)));
        for (EmulatorConfig.EntryPoint entry : config.entryPoints) {
            boolean usual = "main".equals(entry.type) && entry.className == null && entry.args.isEmpty();
            if (!usual) {
                list.add(ordered("setting", "entryPoints", "what", entry.type
                        + (entry.className == null ? "" : " " + entry.className + (entry.method == null ? "" : "." + entry.method))
                        + (entry.args.isEmpty() ? "" : " with arguments " + entry.args)));
            }
        }
        EmulatorConfig.Limits usual = new EmulatorConfig.Limits();
        for (java.lang.reflect.Field field : EmulatorConfig.Limits.class.getFields()) {
            try {
                if (!field.get(config.limits).equals(field.get(usual))) {
                    list.add(ordered("setting", "limits." + field.getName(),
                            "what", field.get(config.limits) + " instead of " + field.get(usual)));
                }
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e); // getFields gives public fields only
            }
        }
        return list;
    }
}
