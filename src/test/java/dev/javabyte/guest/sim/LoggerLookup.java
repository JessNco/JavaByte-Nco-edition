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

    /** A provider whose constructor fails; the lookup must report it and go on. */
    public static final class BrokenBackend implements Backend {
        public BrokenBackend() {
            throw new IllegalStateException("broken backend");
        }

        @Override
        public String name() {
            return "broken";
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
                    System.out.println("skipped: " + e.getMessage());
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
        System.out.println("providers listed: " + ServiceLoader.load(Backend.class).stream().count());
        System.out.println("installed: " + ServiceLoader.loadInstalled(Backend.class).findFirst().isPresent());
    }
}
