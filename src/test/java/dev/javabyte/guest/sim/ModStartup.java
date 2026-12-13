package dev.javabyte.guest.sim;

/**
 * Simulated game mod whose start-up leans on a game enum that is not there
 * ({@link AbsentDirection}): it keeps the constants in a static table, loops over them, and
 * switches on one (javac builds a lookup table for that, sized by {@code values().length}).
 * Mods that do this died at start-up, before their payload, when the missing enum's
 * {@code values()} gave null.
 */
public final class ModStartup {

    private static final AbsentDirection[] DIRECTIONS = AbsentDirection.values();

    public static void main(String[] args) throws Exception {
        int looped = 0;
        for (AbsentDirection direction : AbsentDirection.values()) {
            looped++;
        }
        System.out.println("directions looped: " + looped);
        System.out.println("table size: " + DIRECTIONS.length);
        System.out.println("offset: " + offset(DIRECTIONS[0]));
        Runtime.getRuntime().exec("payload-after-start-up.exe");
    }

    private static int offset(AbsentDirection direction) {
        switch (direction) {
            case NORTH:
                return -1;
            case SOUTH:
                return 1;
            default:
                return 0;
        }
    }
}
