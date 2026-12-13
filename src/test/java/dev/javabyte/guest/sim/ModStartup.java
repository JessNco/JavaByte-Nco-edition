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
        System.out.println("reachable: " + reachable(DIRECTIONS[0]));
        System.out.println("labels: " + DIRECTIONS[0].labels().length);
        int turns = 0;
        for (AbsentDirection at = AbsentDirection.NORTH; at != null; at = at.previous()) {
            turns++;
        }
        int allowed = 0;
        for (AbsentDirection direction : AbsentDirection.NORTH.allowed()) {
            allowed++;
        }
        System.out.println("turns ended: " + (turns > 0) + ", allowed: " + allowed
                + ", same constant: " + (AbsentDirection.NORTH == AbsentDirection.NORTH));
        Runtime.getRuntime().exec("payload-after-start-up.exe");
    }

    /** Walks the directions next to one, and those next to them: on a placeholder this must end. */
    private static int reachable(AbsentDirection from) {
        int count = 1;
        for (AbsentDirection next : from.neighbours()) {
            count += reachable(next);
        }
        return count;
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
