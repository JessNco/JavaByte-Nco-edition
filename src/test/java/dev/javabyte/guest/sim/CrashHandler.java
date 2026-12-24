package dev.javabyte.guest.sim;

/**
 * A sample that installs a crash handler and then dies: the handler reports the failure and
 * starts the sample again, so that it survives its own errors. What the handler does is the
 * behaviour to observe, on the main thread as on a worker.
 */
public final class CrashHandler {

    private CrashHandler() {}

    public static void main(String[] args) throws Exception {
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            System.out.println("crash in " + thread.getName() + ": " + error.getMessage());
            try {
                Runtime.getRuntime().exec(new String[] {"javaw", "-jar", "updater.jar", "--after-crash", thread.getName()});
            } catch (java.io.IOException failed) {
                System.out.println("relaunch failed");
            }
        });
        Thread worker = new Thread(() -> {
            throw new IllegalStateException("worker broke");
        }, "worker");
        worker.start();
        worker.join();
        Thread stopper = new Thread(() -> {
            try {
                Thread.currentThread().join(); // waits for ever, unless interrupted
            } catch (InterruptedException stopped) {
                System.out.println("stopper stopped");
            }
        }, "stopper");
        stopper.start();
        stopper.interrupt();
        stopper.join();
        throw new IllegalStateException("main broke");
    }
}
