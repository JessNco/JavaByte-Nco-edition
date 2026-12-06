package dev.javabyte.guest.sim;

/**
 * Simulated library that finds its back end the way SLF4J 1.7 does: it names a class that only
 * a back end ships, and takes the {@code NoClassDefFoundError} as "none installed". The class
 * here is {@link Payload}, which is never packaged with this fixture.
 */
public final class LegacyLoggerLookup {

    /** Prepared for the class being absent: must get the error, as on a real JVM. */
    private static String bind() {
        try {
            return new Payload().run("binder");
        } catch (NoClassDefFoundError absent) {
            System.out.println("no back end: " + absent.getMessage());
            return "no-op";
        } catch (Exception failed) {
            return "failed";
        }
    }

    /** Not prepared for it, only wrapped the way obfuscated code wraps everything. */
    private static String wrapped() {
        try {
            return String.valueOf(new Payload().run("wrapped"));
        } catch (Throwable anything) {
            return "caught " + anything.getClass().getSimpleName();
        }
    }

    public static void main(String[] args) {
        System.out.println("logger back end: " + bind());
        System.out.println("wrapped: " + wrapped());
    }
}
