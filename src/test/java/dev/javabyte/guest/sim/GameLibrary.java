package dev.javabyte.guest.sim;

import java.util.UUID;

/**
 * Stands for a game or its library on the class path. {@code LibraryVersionTest} takes members
 * out of {@link Session} before it packages this, as an older version or a stand-in written
 * with only some of the methods lacks them. A sample built against the whole class still
 * calls them.
 */
public final class GameLibrary {

    private GameLibrary() {}

    public static class Session {
        public static int count = 3;
        public static Kind defaultKind = Kind.SECOND;

        public String user() {
            return "user";
        }

        public Profile profile() {
            return new Profile();
        }

        public static Session current() {
            return new Session();
        }

        public Kind kind() {
            return Kind.SECOND;
        }

        public Closed closed() {
            return new Closed("made by the library");
        }

        public int age() {
            return 7;
        }

        public Session next() {
            return null;
        }

        /** Returns a type of the sample's own. */
        public LibraryUser owner() {
            return null;
        }
    }

    public static class Profile {
        public UUID id() {
            return new UUID(1, 2);
        }
    }

    public enum Kind { FIRST, SECOND }

    /** An interface of the library's that another library's classes return, as Kotlin's {@code CoroutineContext} is. */
    public interface Context {
        Context plus(Context other);

        String describe();
    }

    /** Has one instance, as a Kotlin {@code object} does. */
    public static final class Done {
        public static final Done INSTANCE = new Done();

        private Done() {}
    }

    /** From another library, which is missing altogether: never packaged. */
    public static class Scopes {
        public static Profile owner;

        public static Scopes main() {
            return new Scopes();
        }

        public Context plus(Context other) {
            return other;
        }

        public static Context job() {
            return null;
        }

        public static Done done() {
            return Done.INSTANCE;
        }

        /** The next waiting profile, or null when there is none. */
        public static Profile poll() {
            return null;
        }
    }

    /** Cannot be built without knowing what to pass. */
    public static class Closed {
        private final String label;

        public Closed(String label) {
            this.label = label;
        }

        public int size() {
            return label.length();
        }
    }
}
