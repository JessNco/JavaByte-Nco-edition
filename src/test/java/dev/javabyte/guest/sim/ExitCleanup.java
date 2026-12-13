package dev.javabyte.guest.sim;

import java.io.File;
import java.io.FileOutputStream;

/**
 * Imitates an installer that leaves its real work to the JVM's shutdown: it registers hooks
 * that remove its traces and relaunch it, marks a temporary file for deletion, and then calls
 * {@code System.exit}. It finds its folders through environment variables written the way
 * Windows programs write them, in any case. With the argument {@code halt} it ends with
 * {@code Runtime.halt} instead, after which a real JVM runs none of it; with {@code thread}
 * the exit is called from a second thread, which changes nothing.
 */
public final class ExitCleanup {

    public static void main(String[] args) throws Exception {
        // Windows ignores case here; a sample that got null would build "null\..." paths.
        String roaming = System.getenv("AppData");
        String temp = System.getenv("temp");
        System.out.println("folders " + roaming + " " + temp + " " + System.getenv("NO_SUCH_VARIABLE_HERE"));
        System.out.println("exact keys only in the map " + System.getenv().containsKey("AppData") + " " + System.getenv().containsKey("APPDATA"));

        File marker = new File(temp, "install.lock");
        try (FileOutputStream out = new FileOutputStream(marker)) {
            out.write(1);
        }
        marker.deleteOnExit();

        Runtime runtime = Runtime.getRuntime();
        runtime.addShutdownHook(new Thread(() -> {
            try {
                System.out.println("melt hook ran, lock still there: " + marker.exists());
                runtime.exec(new String[] {"cmd", "/c", "del", "self.jar"});
            } catch (Exception e) {
                System.out.println("melt hook failed " + e);
            }
        }));
        Thread withdrawn = new Thread(() -> System.out.println("withdrawn hook ran"));
        runtime.addShutdownHook(withdrawn);
        System.out.println("withdrawn " + runtime.removeShutdownHook(withdrawn) + " " + runtime.removeShutdownHook(withdrawn));
        runtime.addShutdownHook(new Thread(() -> {
            System.out.println("exiting hook ran");
            // On a real JVM this call never returns, and the other hooks finish regardless.
            System.exit(9);
            System.out.println("unreachable after exit in a hook");
        }));

        Thread straggler = new Thread(() -> {
            try {
                Thread.sleep(60_000);
                runtime.exec("after-exit.exe");
            } catch (Exception e) {
                System.out.println("straggler failed " + e);
            }
        });
        straggler.start();

        if (args.length > 0 && args[0].equals("join")) {
            // A hook that waits for a thread still at work when exit is called: the JVM lets
            // that thread go on until the hooks are done.
            Thread worker = new Thread(() -> {
                try {
                    Thread.sleep(50);
                    System.out.println("worker finished");
                } catch (InterruptedException e) {
                    System.out.println("worker interrupted");
                }
            });
            worker.start();
            runtime.addShutdownHook(new Thread(() -> {
                try {
                    worker.join();
                    System.out.println("hook after join");
                } catch (InterruptedException e) {
                    System.out.println("hook interrupted");
                }
            }));
        }
        if (args.length > 0 && args[0].equals("halt")) {
            runtime.halt(4);
        }
        if (args.length > 0 && args[0].equals("thread")) {
            Thread exiter = new Thread(() -> System.exit(5));
            exiter.start();
            exiter.join();
            System.out.println("unreachable after another thread's exit");
        }
        System.exit(3);
        System.out.println("unreachable after exit");
    }
}
