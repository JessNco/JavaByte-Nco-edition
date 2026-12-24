package dev.javabyte;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.javabyte.config.ConfigLoader;
import dev.javabyte.config.EmulatorConfig;
import dev.javabyte.guest.sim.Handoff;
import dev.javabyte.report.Report;
import dev.javabyte.report.Steering;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code blockers[]} and {@code interventions[]}: a run that stops says why and what to try,
 * and the suggestion, pasted into the next run as it is, gets past that point.
 */
class SteeringTest {

    private static final String GAME = "dev/javabyte/guest/sim/AbsentGame";

    @TempDir
    Path temp;

    private Report run(String mode, Map<?, ?> extra) throws Exception {
        Path jar = Fixtures.jar(temp, Map.of(), Handoff.class);
        Map<String, Object> tree = new LinkedHashMap<>();
        extra.forEach((key, value) -> tree.put((String) key, value));
        tree.put("entryPoints", List.of(Map.of("type", "main", "class", "dev.javabyte.guest.sim.Handoff", "args", List.of(mode))));
        EmulatorConfig config = ConfigLoader.fromMap(tree);
        assertEquals(List.of(), ConfigLoader.problems(config), "a suggested config must be valid");
        config.sample = jar.toString();
        return Emulator.run(config, null);
    }

    private static List<?> blockers(Report report) {
        return (List<?>) report.toMap().get("blockers");
    }

    private static Map<?, ?> onlyBlocker(Report report) {
        assertEquals(1, blockers(report).size(), () -> "blockers: " + blockers(report));
        return (Map<?, ?>) blockers(report).get(0);
    }

    private static List<String> interventions(Report report) {
        return ((List<?>) report.toMap().get("interventions")).stream().map(entry -> (Map<?, ?>) entry)
                .map(entry -> entry.get("setting") + "|" + entry.get("what") + "|" + entry.get("count")).toList();
    }

    /** Runs a mode, checks what it says stopped it, then runs it again with its own suggestion. */
    private Report followSuggestion(String mode, String where, String why) throws Exception {
        Map<?, ?> blocker = onlyBlocker(run(mode, Map.of()));
        assertTrue(Pattern.compile(where).matcher((String) blocker.get("where")).find(), () -> "where: " + blocker);
        assertTrue(((String) blocker.get("why")).contains(why), () -> "why: " + blocker);
        Report steered = run(mode, (Map<?, ?>) blocker.get("try"));
        assertTrue(Fixtures.stdout(steered).contains("payload reached"), () -> Fixtures.stdout(steered) + Fixtures.outcomes(steered));
        assertEquals(List.of(), blockers(steered));
        return steered;
    }

    @Test
    void taskHandedToPlaceholderIsNamedAndTheSuggestedHookRunsIt() throws Exception {
        Report steered = followSuggestion("task", "Handoff\\.waitUntilReady:\\d+$",
                "after handing a Runnable to " + GAME + ".execute(Ljava/lang/Runnable;)V");
        assertTrue(interventions(steered).contains("hooks|" + GAME + ".execute(Ljava/lang/Runnable;)V run-argument|1"),
                () -> interventions(steered).toString());
        assertTrue(steered.toText().contains("Overrides in effect"), steered.toText());
    }

    @Test
    void waitOnAnotherThreadIsExplainedToo() throws Exception {
        Report steered = followSuggestion("thread", "Handoff\\.waitUntilReady", "after handing a Runnable to");
        assertEquals(List.of(), steered.events().byCategory("thread").stream()
                .filter(event -> event.action().equals("stopped")).toList());
    }

    @Test
    void answerOfPlaceholderCanBeSupplied() throws Exception {
        assertEquals("boolean", onlyBlocker(run("answer", Map.of())).get("returnType"));
        followSuggestion("answer", "Handoff\\.main", "returned zero where boolean was expected");
        followSuggestion("text", "Handoff\\.main", "returned null where java.lang.String was expected");
    }

    @Test
    void missingFileCanBeSupplied() throws Exception {
        Report steered = followSuggestion("file", "Handoff\\.main", "it was told that C:\\Users\\admin\\session.json does not exist");
        assertTrue(interventions(steered).stream().anyMatch(line -> line.startsWith("environment.files|C:\\Users\\admin\\session.json|")),
                () -> interventions(steered).toString());
    }

    @Test
    void emptyWebReplyCanBeSupplied() throws Exception {
        Report steered = followSuggestion("web", "Handoff\\.main", "a GET of https://c2.example:8443/a?b=1 got the default empty reply");
        assertTrue(interventions(steered).contains("network.http|^https://c2\\.example:8443([/?#]|$)|1"),
                () -> interventions(steered).toString());
    }

    @Test
    void unexplainedStopHasNoSuggestion() throws Exception {
        Map<?, ?> blocker = onlyBlocker(run("other", Map.of()));
        assertFalse(blocker.containsKey("try"), blocker.toString());
        assertTrue(((String) blocker.get("why")).contains("nothing the emulator made up"), blocker.toString());
    }

    @Test
    void runArgumentGivesBackWhatTheMethodCanReturn() throws Exception {
        List<Map<String, String>> hooks = java.util.stream.Stream.of("submit", "count", "each", "later")
                .map(name -> Map.of("method", GAME + '.' + name, "action", "run-argument")).collect(java.util.stream.Collectors.toList());
        hooks.add(Map.of("method", "nothing/Matches.this", "action", "skip"));
        Report report = run("results", Map.of("hooks", hooks));
        assertEquals(List.of("supplier: from the task", "callable: 7", "consumer: null", "declared as Object", "payload reached"),
                Fixtures.stdout(report), Fixtures.outcomes(report));
        assertTrue(interventions(report).stream().noneMatch(line -> line.contains("nothing/Matches")), "only hooks that fired");
    }

    @Test
    void runArgumentCanNameTheArgument() throws Exception {
        String submit = GAME + ".submit";
        Report right = run("results", Map.of("hooks", List.of(Map.of("method", submit, "action", "run-argument", "argument", 1))));
        assertTrue(Fixtures.stdout(right).contains("supplier: from the task"), Fixtures.outcomes(right));
        Report wrong = run("results", Map.of("hooks", List.of(Map.of("method", submit, "action", "run-argument", "argument", 0))));
        assertTrue(Fixtures.stdout(wrong).contains("supplier: null"), Fixtures.outcomes(wrong));
        assertTrue(wrong.events().byCategory("hook").stream().anyMatch(event -> String.valueOf(event.data().get("ran")).startsWith("nothing")));
    }

    @Test
    void hookRunsArgumentOfInterpretedMethodInstead() throws Exception {
        Path jar = Fixtures.jar(temp, Map.of(), Handoff.class, dev.javabyte.guest.sim.AbsentGame.class);
        EmulatorConfig config = ConfigLoader.fromMap(Map.of(
                "entryPoints", List.of(Map.of("type", "main", "class", "dev.javabyte.guest.sim.Handoff", "args", List.of("results"))),
                "hooks", List.of(Map.of("method", GAME + ".each", "action", "run-argument"))));
        config.sample = jar.toString();
        assertTrue(Fixtures.stdout(Emulator.run(config, null)).contains("consumer: null"), "the method itself would pass \"real\"");
    }

    @Test
    void limitsThatDifferAreListed() throws Exception {
        assertTrue(interventions(run("task", Map.of("limits", Map.of("maxSleeps", 5)))).contains("limits.maxSleeps|5 instead of 40|null"));
    }

    /** The sample chooses its names. They must stay names when they are put into a pattern. */
    @Test
    void namesFromTheSampleCannotWidenASuggestion() {
        Steering steering = new Steering();
        steering.placeholderAnswered("a/B.*(Ljava/lang/Runnable;)V", "(Ljava/lang/Runnable;)V", new Object[] {(Runnable) () -> {}}, null);
        steering.stopped("main", "a/C.m", Steering.Ending.WAIT, "waited");
        String hook = steering.blockers().get(0).get("try").toString();
        assertFalse(hook.contains("*"), hook);

        Steering web = new Steering();
        web.emptyReply("https://a.b|.*/x");
        web.stopped("main", "a/C.m", Steering.Ending.FAILURE, "failed");
        Map<?, ?> network = (Map<?, ?>) ((Map<?, ?>) web.blockers().get(0).get("try")).get("network");
        Pattern url = Pattern.compile((String) ((Map<?, ?>) ((List<?>) network.get("http")).get(0)).get("url"));
        assertTrue(url.matcher("https://a.b|.*/x").find());
        assertFalse(url.matcher("https://other.example/x").find(), url.pattern());
    }

    @Test
    void repeatsAreCountedAndTheListIsBounded() {
        Steering steering = new Steering();
        for (int i = 0; i < 1000; i++) {
            steering.stopped("clinit-sweep", "a/C" + i + ".<clinit>", Steering.Ending.FAILURE, "failed");
            steering.stopped("clinit-sweep", "a/C0.<clinit>", Steering.Ending.FAILURE, "failed");
        }
        assertEquals(100, steering.blockers().size());
        assertEquals(1001, steering.blockers().get(0).get("count"));
    }
}
