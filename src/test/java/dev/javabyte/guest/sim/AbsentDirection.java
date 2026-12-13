package dev.javabyte.guest.sim;

/**
 * Stands for a game enum (Minecraft's {@code Direction}, say) that a mod uses and the analysis
 * does not have. Never packaged with {@link ModStartup}, so every use of it is a missing class.
 */
public enum AbsentDirection {
    NORTH, SOUTH, EAST, WEST;

    /** The directions next to this one, as a game enum offers them. */
    public AbsentDirection[] neighbours() {
        return values();
    }

    /** Names for this direction in several languages. */
    public String[] labels() {
        return new String[] {name()};
    }
}
