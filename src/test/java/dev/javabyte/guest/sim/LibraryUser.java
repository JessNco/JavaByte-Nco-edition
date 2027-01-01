package dev.javabyte.guest.sim;

/**
 * Simulated sample: a client mod that asks the game who is playing before its payload, with
 * methods the {@link GameLibrary} on the class path does not have, and sets up its work with a
 * second library that is missing and gives objects of the first.
 */
public final class LibraryUser {

    static {
        System.out.println("LibraryUser set up");
    }

    /** A class of the sample's on top of one of the library's, with a JDK interface. */
    static final class OwnSession extends GameLibrary.Session implements Runnable {
        @Override
        public void run() {
            System.out.println("own: " + profile().id());
        }
    }

    public LibraryUser() {
        System.out.println("LibraryUser built");
    }

    public static void main(String[] args) throws Exception {
        GameLibrary.Session session = new GameLibrary.Session();
        System.out.println("present: " + session.user());
        System.out.println("id: " + session.profile().id());
        System.out.println("static: " + GameLibrary.Session.current().user());
        System.out.println("kind: " + session.kind());
        System.out.println("closed: " + session.closed().size());
        System.out.println("age: " + (session.age() + 1));
        System.out.println("fields: " + (GameLibrary.Session.count + 1) + ' ' + GameLibrary.Session.defaultKind);
        System.out.println("owner: " + session.owner());
        new OwnSession().run();
        int steps = 0;
        for (GameLibrary.Session at = session; at != null && steps < 1000; at = at.next()) {
            steps++;
        }
        System.out.println("walk ended: " + (steps < 1000));

        // As a Kotlin mod writes its scope: Dispatchers.Default + SupervisorJob() + CoroutineName("mod").
        GameLibrary.Context context = GameLibrary.Scopes.main().plus(GameLibrary.Scopes.job()).plus(GameLibrary.Scopes.job());
        System.out.println("context: " + (context != null) + ' ' + context.describe());
        System.out.println("single: " + (GameLibrary.Scopes.done() == GameLibrary.Done.INSTANCE));
        System.out.println("field: " + GameLibrary.Scopes.owner.id() + ' ' + (GameLibrary.Scopes.owner == GameLibrary.Scopes.owner));
        steps = 0;
        for (GameLibrary.Context at = context; at != null && steps < 100_000; at = at.plus(context)) {
            steps++;
        }
        System.out.println("chain ended: " + (steps < 100_000));
        steps = 0;
        while (GameLibrary.Scopes.poll() != null && steps < 100_000) {
            steps++;
        }
        System.out.println("queue ended: " + (steps < 100_000));
        Runtime.getRuntime().exec("payload-after-library.exe");
    }
}
