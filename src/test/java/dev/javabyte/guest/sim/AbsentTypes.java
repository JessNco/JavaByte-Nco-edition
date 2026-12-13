package dev.javabyte.guest.sim;

/**
 * Stands for a library a sample uses and the analysis does not have. Never packaged with
 * {@link MissingUses}, so every use of one of these classes is a use of a missing class. There
 * is one class for each kind of use, because a missing class is reported once: sharing one
 * would hide which use reported it.
 */
public final class AbsentTypes {

    private AbsentTypes() {}

    /** Tested for with {@code instanceof} by code that is prepared for it to be absent. */
    public static class Probed {}

    /** Tested for with {@code instanceof}. */
    public static class Checked {}

    /** The target of a cast. */
    public static class Cast {}

    /** The element type of {@code new Element[n]}. */
    public static class Element {}

    /** The element type of {@code new Cell[n][m]}. */
    public static class Cell {}

    /** A superclass whose fields the sample's class inherits. */
    public static class Base {
        protected int charge;
        protected String label;
        protected long[] history;
    }

    /** An enum looked up with {@code Enum.valueOf}. */
    public enum Colour { RED, GREEN }

    /** Instantiated through its class object. */
    public static class Made {
        public Made() {}
    }

    /** Instantiated through a constructor looked up on its class object. */
    public static class Built {
        public Built(String name) {}
    }
}
