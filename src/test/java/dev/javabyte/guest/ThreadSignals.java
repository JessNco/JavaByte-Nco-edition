package dev.javabyte.guest;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * Uncaught-exception handlers, {@code Thread.interrupt()} and monitor ownership: a harmless
 * program whose output does not depend on scheduling. Malware uses the first as a crash
 * handler that restarts or reports, and the second to stop its workers; each line here is one
 * case of them, printed the same by a real JVM and by the emulator.
 */
public final class ThreadSignals {
    static void say(String s) { System.out.println(s); }

    static class Group extends ThreadGroup {
        Group() { super("grp"); }
        @Override public void uncaughtException(Thread t, Throwable e) { say("group:" + t.getName() + ":" + e.getMessage()); }
    }
    static class Loud extends ThreadGroup {
        Loud() { super("loud"); }
        @Override public void uncaughtException(Thread t, Throwable e) { say("loud first"); super.uncaughtException(t, e); }
    }

    static void run(Thread t) throws InterruptedException { t.start(); t.join(); }

    public static void main(String[] args) throws Exception {
        // ---- uncaught-exception handlers
        say("default before " + Thread.getDefaultUncaughtExceptionHandler());
        Thread.UncaughtExceptionHandler dflt = (t, e) -> say("default:" + t.getName() + ":" + e.getMessage() + " " + (Thread.currentThread() == t));
        Thread.setDefaultUncaughtExceptionHandler(dflt);
        say("default set " + (Thread.getDefaultUncaughtExceptionHandler() == dflt));
        run(new Thread(() -> { throw new IllegalStateException("boom"); }, "w1"));
        Thread w2 = new Thread(() -> { throw new RuntimeException("boom2"); }, "w2");
        say("own before " + (w2.getUncaughtExceptionHandler() == w2.getThreadGroup()));
        Thread.UncaughtExceptionHandler own = (t, e) -> say("own:" + t.getName() + ":" + e.getMessage() + " alive=" + t.isAlive());
        w2.setUncaughtExceptionHandler(own);
        say("own set " + (w2.getUncaughtExceptionHandler() == own));
        run(w2);
        run(new Thread(new Group(), () -> { throw new RuntimeException("boom3"); }, "w3"));
        run(new Thread(new Loud(), () -> { throw new RuntimeException("boom4"); }, "w4"));
        Thread w5 = new Thread(() -> { throw new RuntimeException("boom5"); }, "w5");
        w5.setUncaughtExceptionHandler((t, e) -> { say("handler throws"); throw new Error("from handler"); });
        run(w5);
        say("after w5 " + w5.isAlive() + " " + w5.getState());
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<?> f = pool.submit(() -> { throw new IllegalArgumentException("in future"); });
        try { f.get(); } catch (ExecutionException e) { say("future:" + e.getCause().getMessage()); }
        CountDownLatch handled = new CountDownLatch(1);
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> { say("default:" + t.getName().startsWith("pool-") + ":" + e.getMessage()); handled.countDown(); });
        pool.execute(() -> { throw new IllegalArgumentException("executed"); });
        handled.await();
        pool.shutdown();
        say("pool done " + pool.awaitTermination(5, TimeUnit.SECONDS));
        Thread.setDefaultUncaughtExceptionHandler(null);
        say("default cleared " + Thread.getDefaultUncaughtExceptionHandler());

        // ---- interrupts
        Thread me = Thread.currentThread();
        say("flag " + me.isInterrupted());
        me.interrupt();
        say("flag " + me.isInterrupted() + " " + me.isInterrupted() + " " + Thread.interrupted() + " " + Thread.interrupted());
        me.interrupt();
        try { Thread.sleep(50); say("slept"); } catch (InterruptedException e) { say("sleep:" + e.getMessage() + " " + me.isInterrupted()); }

        Thread spinner = new Thread(() -> {
            long n = 0;
            while (!Thread.currentThread().isInterrupted()) { n++; Thread.yield(); }
            say("spinner out " + Thread.currentThread().isInterrupted());
        });
        spinner.start(); Thread.sleep(20); spinner.interrupt(); spinner.join();

        Thread sleeper = new Thread(() -> {
            try { Thread.sleep(60_000); say("slept"); } catch (InterruptedException e) { say("sleeper:" + e.getMessage() + " " + Thread.currentThread().isInterrupted()); }
        });
        sleeper.start(); Thread.sleep(20); sleeper.interrupt(); sleeper.join();

        Object lock = new Object();
        Thread waiter = new Thread(() -> {
            synchronized (lock) {
                try { lock.wait(); say("notified"); } catch (InterruptedException e) { say("waiter:" + e.getMessage() + " " + Thread.holdsLock(lock)); }
            }
        });
        waiter.start(); Thread.sleep(20); waiter.interrupt(); waiter.join();

        BlockingQueue<String> queue = new LinkedBlockingQueue<>();
        Thread taker = new Thread(() -> {
            try { say("took " + queue.take()); } catch (InterruptedException e) { say("taker interrupted"); }
        });
        taker.start(); Thread.sleep(20); taker.interrupt(); taker.join();

        Thread joiner = new Thread(() -> {
            try { me.join(); say("joined"); } catch (InterruptedException e) { say("joiner interrupted"); }
        });
        joiner.start(); Thread.sleep(20); joiner.interrupt(); joiner.join();

        CountDownLatch latch = new CountDownLatch(1);
        Thread latched = new Thread(() -> {
            try { latch.await(); say("latch open"); } catch (InterruptedException e) { say("latch interrupted"); }
        });
        latched.start(); Thread.sleep(20); latched.interrupt(); latched.join();

        Thread parked = new Thread(() -> {
            int parks = 0;
            while (!Thread.currentThread().isInterrupted()) { LockSupport.park(); parks++; }
            say("unparked " + (parks > 0) + " " + Thread.interrupted() + " " + Thread.currentThread().isInterrupted());
        });
        parked.start(); Thread.sleep(20); parked.interrupt(); parked.join();

        ExecutorService workers = Executors.newFixedThreadPool(2);
        CountDownLatch started = new CountDownLatch(1);
        Future<String> stuck = workers.submit(() -> {
            started.countDown();
            try { Thread.sleep(60_000); return "finished"; } catch (InterruptedException e) { say("task interrupted"); return "stopped"; }
        });
        started.await();
        say("shutdownNow " + workers.shutdownNow().size() + " " + stuck.get() + " " + workers.awaitTermination(5, TimeUnit.SECONDS));

        ExecutorService more = Executors.newSingleThreadExecutor();
        CountDownLatch going = new CountDownLatch(1);
        CountDownLatch gone = new CountDownLatch(1);
        Future<?> cancelled = more.submit(() -> {
            going.countDown();
            try { Thread.sleep(60_000); say("not cancelled"); } catch (InterruptedException e) { say("cancel interrupted"); }
            gone.countDown();
        });
        going.await();
        boolean wasCancelled = cancelled.cancel(true);
        gone.await();
        say("cancel " + wasCancelled + " " + cancelled.isCancelled() + " " + cancelled.isDone());
        try { cancelled.get(); say("got"); } catch (java.util.concurrent.CancellationException e) { say("get cancelled"); }
        more.shutdown();
        say("more done " + more.awaitTermination(5, TimeUnit.SECONDS));

        // ---- monitors and thread state
        Object free = new Object();
        say("holdsLock " + Thread.holdsLock(free));
        synchronized (free) { say("holdsLock " + Thread.holdsLock(free)); }
        try { free.notify(); say("no IMSE"); } catch (IllegalMonitorStateException e) { say("notify IMSE"); }
        try { free.notifyAll(); say("no IMSE"); } catch (IllegalMonitorStateException e) { say("notifyAll IMSE"); }
        try { free.wait(10); say("no IMSE"); } catch (IllegalMonitorStateException e) { say("wait IMSE"); }
        Thread once = new Thread(() -> { });
        once.start(); once.join();
        try { once.start(); say("second start ok"); } catch (IllegalThreadStateException e) { say("second start refused"); }
        Thread live = new Thread(() -> { try { Thread.sleep(30); } catch (InterruptedException e) { } });
        live.start();
        try { live.start(); say("second start ok"); } catch (IllegalThreadStateException e) { say("second start refused"); }
        live.join();
        say("done");
    }
}
