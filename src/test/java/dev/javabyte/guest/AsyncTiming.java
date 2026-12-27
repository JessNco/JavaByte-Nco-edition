package dev.javabyte.guest;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Asynchronous tasks that wait for what their caller does next, and futures with timeouts: the
 * shape of "ask the server in the background, fall back to the backup if it does not answer".
 * Harmless, and run on the real JVM too, so that the emulator's answers can be compared. With
 * an argument it also prints what the worker thread looks like, which on a real JVM depends on
 * the number of processors and is therefore checked in the emulator only.
 */
public final class AsyncTiming {

    public static void main(String[] args) throws Exception {
        // The task waits for a latch the caller opens afterwards, and for a command queued later.
        CountDownLatch go = new CountDownLatch(1);
        BlockingQueue<String> commands = new LinkedBlockingQueue<>();
        CompletableFuture<String> waiting = CompletableFuture.supplyAsync(() -> {
            try {
                go.await();
                return "consumed " + commands.take();
            } catch (InterruptedException e) {
                return "interrupted";
            }
        });
        System.out.println("caller continues, done=" + waiting.isDone() + " now=" + waiting.getNow("not yet"));
        go.countDown();
        commands.put("cmd1");
        System.out.println(waiting.get());

        CompletableFuture<String> slow = CompletableFuture.supplyAsync(() -> pause(400, "slow"));
        CompletableFuture<String> fast = CompletableFuture.supplyAsync(() -> "fast");
        System.out.println("anyOf=" + CompletableFuture.anyOf(slow, fast).join());
        CompletableFuture.allOf(slow, fast).join();
        System.out.println("allOf then " + slow.join() + " " + fast.join());

        try {
            new CompletableFuture<String>().orTimeout(100, TimeUnit.MILLISECONDS).get();
            System.out.println("no timeout?!");
        } catch (ExecutionException e) {
            System.out.println("orTimeout -> " + e.getCause().getClass().getSimpleName());
        }
        System.out.println("orTimeout in time=" + CompletableFuture.supplyAsync(() -> pause(50, "answer")).orTimeout(2, TimeUnit.SECONDS).join());
        System.out.println("completeOnTimeout=" + CompletableFuture.supplyAsync(() -> pause(600, "late"))
                .completeOnTimeout("backup", 100, TimeUnit.MILLISECONDS).join());
        String chosen = CompletableFuture.supplyAsync(() -> pause(600, "primary"))
                .orTimeout(100, TimeUnit.MILLISECONDS)
                .exceptionally(failure -> "backup after " + failure.getClass().getSimpleName())
                .join();
        System.out.println("fallback=" + chosen);

        long start = System.nanoTime();
        Executor later = CompletableFuture.delayedExecutor(300, TimeUnit.MILLISECONDS);
        String delayed = CompletableFuture.supplyAsync(() -> "delayed", later).join();
        long waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        System.out.println(delayed + " >=300:" + (waited >= 300) + " <5000:" + (waited < 5000));

        StringBuilder order = new StringBuilder();
        Executor direct = Runnable::run;
        CompletableFuture<Void> onOwn = CompletableFuture.runAsync(() -> order.append("task "), direct);
        order.append("after");
        System.out.println("own executor: " + order + " done=" + onOwn.isDone());

        CompletableFuture<Integer> chain = CompletableFuture.supplyAsync(() -> pause(50, 20))
                .thenApplyAsync(value -> value + 1)
                .thenCombine(CompletableFuture.supplyAsync(() -> 21), Integer::sum);
        System.out.println("chain=" + chain.get(5, TimeUnit.SECONDS));
        try {
            CompletableFuture.supplyAsync(() -> pause(600, "never")).get(100, TimeUnit.MILLISECONDS);
            System.out.println("get did not time out");
        } catch (TimeoutException e) {
            System.out.println("get timed out");
        }
        try {
            CompletableFuture.supplyAsync(() -> {
                throw new IllegalStateException("task failed");
            }).join();
        } catch (CompletionException e) {
            System.out.println("failed: " + e.getCause());
        }
        CompletableFuture<String> completed = new CompletableFuture<String>().completeAsync(() -> "completed async");
        System.out.println(completed.join());

        if (args.length > 0) {
            System.out.println(CompletableFuture.supplyAsync(() -> "worker daemon=" + Thread.currentThread().isDaemon()
                    + " pool=" + Thread.currentThread().getName().startsWith("ForkJoinPool.commonPool-worker-")).join());
        }
    }

    private static <T> T pause(long millis, T value) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return value;
    }
}
