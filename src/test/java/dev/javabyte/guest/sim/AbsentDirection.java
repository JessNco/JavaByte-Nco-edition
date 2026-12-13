package dev.javabyte.guest.sim;

/**
 * Stands for a game enum (Minecraft's {@code Direction}, say) that a mod uses and the analysis
 * does not have. Never packaged with {@link ModStartup}, so every use of it is a missing class.
 */
public enum AbsentDirection {
    NORTH, SOUTH, EAST, WEST
}
