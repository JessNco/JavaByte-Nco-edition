package dev.javabyte.guest;

/**
 * Classes whose static initialisers fail, and what each later use of them gets. Obfuscated
 * samples hang their string tables on such initialisers, so one failure stops many classes.
 * Harmless, so it also runs on the real JVM and the two outputs are compared.
 */
public final class FailedInitialisers {

    /** Fails as an obfuscator's key class does: the first exception wrapped in another of its kind. */
    static final class Keys {
        static final int[] TABLE;

        static {
            try {
                TABLE = build();
            } catch (Throwable failure) {
                throw new IllegalStateException(failure);
            }
        }

        private static int[] build() {
            if (System.nanoTime() != 0) {
                throw new IllegalStateException();
            }
            return new int[1];
        }
    }

    /** Fails because it uses {@link Keys}. */
    static final class Module {
        static final int KEY = Keys.TABLE[0];

        static int key() {
            return KEY;
        }
    }

    static class Base {
        static int value;

        static {
            if (value == 0) {
                throw new NumberFormatException("not a number");
            }
        }
    }

    /** Has nothing wrong of its own, but cannot be used either. */
    static final class Derived extends Base {
        static int own = System.getProperty("java.version").length();
    }

    static final class Refuses {
        static int value;

        static {
            if (value == 0) {
                throw new AssertionError("refused");
            }
        }
    }

    /** Its message method is not the message a JVM keeps: that is the text given to the constructor. */
    static final class Talkative extends RuntimeException {
        Talkative() {
            super((String) null);
        }

        @Override
        public String getMessage() {
            return "computed";
        }
    }

    static final class ThrowsOwn {
        static int value;

        static {
            if (value == 0) {
                throw new Talkative();
            }
        }
    }

    public static void main(String[] args) {
        for (int round = 1; round <= 3; round++) {
            System.out.println("round " + round);
            attempt("module", Module::key);
            attempt("keys", () -> Keys.TABLE[0]++);
            attempt("derived", () -> Derived.own++);
            attempt("base", () -> Base.value++);
            attempt("refuses", () -> Refuses.value++);
            attempt("own", () -> ThrowsOwn.value++);
        }
        System.out.println("one cause for all uses: " + (causeOf() == causeOf()));
    }

    private static Throwable causeOf() {
        try {
            Refuses.value++;
            return null;
        } catch (NoClassDefFoundError error) {
            return error.getCause();
        }
    }

    private static void attempt(String label, Runnable use) {
        try {
            use.run();
            System.out.println(label + " worked");
        } catch (Throwable thrown) {
            for (Throwable current = thrown; current != null; current = current.getCause()) {
                String message = current instanceof Talkative ? "(own)" : current.getMessage();
                StackTraceElement[] trace = current.getStackTrace();
                StringBuilder ours = new StringBuilder();
                for (StackTraceElement frame : trace) {
                    // The lambda's name and what called main differ, and the emulator shows the constructor
                    // of an exception class of the sample's own (docs/GAPS.md, 55); the rest must match.
                    if (frame.getClassName().startsWith("dev.javabyte.guest.") && !frame.getMethodName().startsWith("lambda$")
                            && !frame.getMethodName().equals("<init>")) {
                        ours.append(' ').append(frame.getMethodName()).append(':').append(frame.getLineNumber());
                    }
                }
                System.out.println(label + " " + current.getClass().getName() + " | " + message + " |" + ours);
            }
        }
    }
}
