package dev.javabyte;

import dev.javabyte.vm.EmulationAbort;
import dev.javabyte.vm.VirtualMachine;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.TimeUnit;

/**
 * Links a running emulation with whoever started it: listeners that watch it, and a way to stop
 * it early while keeping everything gathered so far.
 *
 * <p>One control belongs to one run. Stopping is cooperative: the request is noticed at the
 * emulator's next checkpoint (every few thousand instructions, where the time and instruction
 * limits are checked), so asking costs the running code nothing.
 */
public final class RunControl {

    /** How often progress is reported while guest code runs. */
    public static final long PROGRESS_INTERVAL_MILLIS = 500;

    private final List<RunListener> listeners = new ArrayList<>();
    private final CountDownLatch finished = new CountDownLatch(1);
    private volatile boolean stopRequested;
    private volatile VirtualMachine vm;
    private long startedNanos;
    private long lastProgressNanos;
    private String currentEntry = "";
    private volatile boolean answersQuestions;
    /** Questions waiting for an answer, by their number. */
    private final Map<Integer, CompletableFuture<Boolean>> pending = new ConcurrentHashMap<>();
    private int questions;
    /** When the question now waiting was asked, or 0; and the time all earlier ones took. */
    private volatile long waitingSince;
    private volatile long waitedNanos;

    public RunControl listen(RunListener listener) {
        listeners.add(listener);
        return this;
    }

    /**
     * Ends the run as soon as possible with outcome {@code stopped}. The report is still
     * written. Safe to call from any thread, any number of times, before or during the run.
     */
    public void requestStop() {
        stopRequested = true;
        VirtualMachine running = vm;
        if (running != null) {
            running.cancel(EmulationAbort.Reason.STOPPED);
        }
    }

    public boolean stopRequested() {
        return stopRequested;
    }

    /**
     * Says that somebody will answer the run's questions with {@link #answer}. Without this
     * call no question is asked, and an option set to {@code ask} behaves as if it were off:
     * a run nobody watches must not wait for an answer that cannot come.
     */
    public RunControl answerQuestions() {
        answersQuestions = true;
        return this;
    }

    /**
     * Answers a question sent to {@link RunListener#question}. Safe to call from any thread.
     * An answer to a question that is not waiting (already answered, or never asked) does
     * nothing.
     */
    public void answer(int id, boolean allow) {
        CompletableFuture<Boolean> waiting = pending.get(id);
        if (waiting != null) {
            waiting.complete(allow);
        }
    }

    /**
     * How long the run has spent waiting for answers so far. The time limit does not count
     * it: the limit is for the sample, not for the person reading the question.
     */
    public long waitedNanos() {
        long since = waitingSince;
        return waitedNanos + (since == 0 ? 0 : System.nanoTime() - since);
    }

    /** Waits until the run has finished and its report is complete. */
    public boolean awaitFinished(long timeout, TimeUnit unit) throws InterruptedException {
        return finished.await(timeout, unit);
    }

    // ------------------------------------------------------------------ called by the emulator

    /**
     * Connects this control to the run's machine, so that events and progress reach the listeners
     * and a stop request reaches the run.
     */
    void attach(VirtualMachine machine) {
        this.vm = machine;
        startedNanos = System.nanoTime();
        lastProgressNanos = startedNanos;
        if (stopRequested) {
            machine.cancel(EmulationAbort.Reason.STOPPED);
        }
        machine.setCheckpointHook(this::checkpoint);
        machine.setAsker(this::ask);
        machine.events.setListener(event -> listeners.forEach(l -> l.event(event)));
    }

    /**
     * Puts a question to the listeners and waits for the answer. Runs on the emulator thread.
     * The wait ends without an answer when the run is stopped.
     *
     * @return the answer, or null if nobody answers questions or the run is ending
     */
    private Boolean ask(String kind, String subject) {
        VirtualMachine machine = vm;
        if (!answersQuestions || stopRequested || machine == null || machine.cancelled()) {
            return null;
        }
        RunListener.Question question = new RunListener.Question(++questions, kind, subject);
        CompletableFuture<Boolean> answer = new CompletableFuture<>();
        pending.put(question.id(), answer);
        waitingSince = System.nanoTime();
        try {
            listeners.forEach(l -> l.question(question));
            while (true) {
                try {
                    return answer.get(100, TimeUnit.MILLISECONDS);
                } catch (TimeoutException notYet) {
                    if (stopRequested || machine.cancelled()) {
                        return null;
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException impossible) {
            return null;
        } finally {
            pending.remove(question.id());
            waitedNanos += System.nanoTime() - waitingSince;
            waitingSince = 0;
        }
    }

    void entryStarted(String label) {
        currentEntry = label;
    }

    /** Runs on the emulator thread at every limit check. */
    private void checkpoint() {
        long now = System.nanoTime();
        if (now - lastProgressNanos >= TimeUnit.MILLISECONDS.toNanos(PROGRESS_INTERVAL_MILLIS)) {
            lastProgressNanos = now;
            sendProgress(now);
        }
    }

    /** A last progress report with the final counts, sent just before the run finishes. */
    void finalProgress() {
        sendProgress(System.nanoTime());
    }

    private void sendProgress(long now) {
        VirtualMachine machine = vm;
        if (machine == null || listeners.isEmpty()) {
            return;
        }
        Map<String, Integer> counts = Map.copyOf(machine.events.counts());
        long total = counts.values().stream().mapToLong(Integer::longValue).sum();
        RunListener.Progress progress = new RunListener.Progress(
                TimeUnit.NANOSECONDS.toMillis(now - startedNanos), machine.instructionCount(), currentEntry, total, counts);
        listeners.forEach(l -> l.progress(progress));
    }

    void started(dev.javabyte.report.Report report) {
        listeners.forEach(l -> l.started(report));
    }

    void entryFinished(dev.javabyte.report.Report.Run run) {
        listeners.forEach(l -> l.entryFinished(run));
    }

    void markFinished() {
        finished.countDown();
    }
}
