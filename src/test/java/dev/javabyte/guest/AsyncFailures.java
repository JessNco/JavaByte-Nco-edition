package dev.javabyte.guest;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/**
 * Asynchronous tasks that fail, errors included, as client mods start their work at load time:
 * a task whose class fails to initialise must fail its future, not the code that started it.
 * Harmless, so it also runs on the real JVM and the two outputs are compared.
 */
public final class AsyncFailures {

    /** A class whose initialiser fails, as one loading a missing resource does. */
    static final class Broken {
        static final int VALUE = Integer.parseInt("not a number");

        static int value() {
            return VALUE;
        }
    }

    public static void main(String[] args) throws Exception {
        CompletableFuture<Integer> first = CompletableFuture.supplyAsync(Broken::value);
        try {
            first.join();
        } catch (CompletionException failed) {
            System.out.println("join: " + failed.getCause().getClass().getName());
        }
        CompletableFuture<Integer> second = CompletableFuture.supplyAsync(Broken::value);
        try {
            second.get();
        } catch (ExecutionException failed) {
            System.out.println("get: " + failed.getCause().getClass().getName());
        }
        String handled = CompletableFuture.runAsync(() -> {
            throw new AssertionError("boom");
        }).handle((nothing, failure) -> failure == null ? "ok" : failure.getClass().getSimpleName() + "/" + failure.getCause().getMessage())
                .join();
        System.out.println("handled: " + handled);

        // Start the work, then say the loader is ready, which another thread waits for. If the
        // failed task took the loader down, the wait would never end.
        CompletableFuture<String> ready = new CompletableFuture<>();
        Thread loader = new Thread(() -> {
            CompletableFuture.supplyAsync(Broken::value);
            ready.complete("ready");
        });
        loader.start();
        System.out.println("waited: " + ready.join());
    }
}
