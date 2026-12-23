package dev.javabyte.guest.sim;

import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Stands for a game class the analysis does not have. Never packaged with {@link Handoff}. */
public class AbsentGame {

    public static AbsentGame instance() {
        return new AbsentGame();
    }

    public void execute(Runnable task) {
        task.run();
    }

    public <T> Object submit(String name, Supplier<T> task) {
        return task.get();
    }

    public int count(Callable<Integer> task) throws Exception {
        return task.call();
    }

    public void later(Object task) {
        ((Runnable) task).run();
    }

    public void each(Consumer<String> task) {
        task.accept("real");
    }

    public boolean ready() {
        return true;
    }

    public String version() {
        return "1.21";
    }
}
