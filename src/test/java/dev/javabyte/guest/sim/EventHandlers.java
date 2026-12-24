package dev.javabyte.guest.sim;

import java.util.Objects;

/**
 * Handlers that a mod's event bus calls with an event object, each run as an entry point of
 * its own. The event classes are the mod's own, and the handlers begin as compiled Kotlin does:
 * with a check that the parameter is not null.
 */
public final class EventHandlers {

    /** An event the bus can build with nothing: its own code must run. */
    public static final class Loaded {
        private final String profile = "default";

        public String profile() {
            return profile;
        }
    }

    /** An event with no constructor that can be called without knowing its values. */
    public static final class Joined {
        private final String server;

        public Joined(String server) {
            this.server = server;
        }

        public String server() {
            return server;
        }
    }

    /** An event that is only a contract. */
    public interface Ticked {
        int count();
    }

    /** An event that cannot be built here: its constructor needs the running game. */
    public static final class Rendered {
        public Rendered() {
            throw new IllegalStateException("no game");
        }

        public int frame() {
            return 7;
        }
    }

    public void onLoad(Loaded event) {
        Objects.requireNonNull(event, "parameter event");
        System.out.println("loaded " + event.profile());
    }

    public void onJoin(Joined event) {
        Objects.requireNonNull(event, "parameter event");
        System.out.println("joined " + event.server());
    }

    public void onTick(Ticked event, int phase, String name) {
        Objects.requireNonNull(event, "parameter event");
        System.out.println("tick " + event.count() + ' ' + phase + ' ' + name);
    }

    public void onRender(Rendered event) {
        Objects.requireNonNull(event, "parameter event");
        System.out.println("frame " + event.frame());
    }
}
