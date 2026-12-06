package dev.javabyte.guest.sim;

import java.util.Iterator;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;

/**
 * Simulated mod that finds its logging back end the way SLF4J 2 does: through
 * {@code ServiceLoader} in a static initialiser, falling back to a no-operation logger when
 * there is none. If the lookup fails, the initialiser fails and the entry point never runs.
 */
public final class LoggerLookup {

    /** The service: a logging back end. */
    public interface Backend {
        String name();
    }

    /** A provider that works. */
    public static final class PlainBackend implements Backend {
        @Override
        public String name() {
            return "plain";
        }
    }

    /** The sample's own exception class, thrown by a provider; it must arrive as the cause. */
    public static final class BackendFailure extends RuntimeException {
        public BackendFailure(String message) {
            super(message);
        }
    }

    /** A provider whose constructor fails; the lookup must report it and go on. */
    public static final class BrokenBackend implements Backend {
        public BrokenBackend() {
            throw new BackendFailure("broken backend");
        }

        @Override
        public String name() {
            return "broken";
        }
    }

    /** Listed as a provider but not a back end: a real loader refuses it without building it. */
    public static final class NotABackend {
        public NotABackend() {
            System.out.println("NotABackend constructed");
        }
    }

    /** Neither the class nor its constructor is public: refused without being built. */
    static final class HiddenBackend implements Backend {
        private HiddenBackend() {
            System.out.println("HiddenBackend constructed");
        }

        @Override
        public String name() {
            return "hidden";
        }
    }

    /** Holds the back end chosen once, as a logger factory does. */
    static final class Factory {
        static final Backend BACKEND = bind();

        private static Backend bind() {
            Backend chosen = null;
            Iterator<Backend> providers = ServiceLoader.load(Backend.class, Factory.class.getClassLoader()).iterator();
            while (providers.hasNext()) {
                try {
                    Backend backend = providers.next();
                    if (chosen == null) {
                        chosen = backend;
                    }
                } catch (ServiceConfigurationError e) {
                    Throwable cause = e.getCause();
                    System.out.println("skipped: " + e.getMessage()
                            + (cause == null ? "" : " (cause " + cause.getClass().getSimpleName() + ": " + cause.getMessage() + ")"));
                }
            }
            if (chosen == null) {
                System.out.println("no back end found, using no-op");
                return () -> "no-op";
            }
            return chosen;
        }
    }

    public static void main(String[] args) {
        System.out.println("logger back end: " + Factory.BACKEND.name());
        try {
            ServiceLoader.load(Backend.class).stream()
                    .forEach(provider -> System.out.println("stream type: " + provider.type().getSimpleName()));
        } catch (ServiceConfigurationError e) {
            System.out.println("stream stopped: " + e.getMessage());
        }
        // A library may look up on every call; the report needs it only once.
        for (int i = 0; i < 50; i++) {
            ServiceLoader.load(Backend.class);
        }
        System.out.println("installed: " + ServiceLoader.loadInstalled(Backend.class).findFirst().isPresent());
    }
}
