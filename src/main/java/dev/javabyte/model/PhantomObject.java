package dev.javabyte.model;

/**
 * Stand-in for an instance of a class the sample may not really use: one the policy blocks
 * (for example {@code java.awt.Robot}) or one that is not available at all.
 *
 * <p>Calls on a phantom are recorded ({@code policy.phantom-call}) and answered with neutral
 * values: zero, null, another phantom where the result's class is unavailable too, and for an
 * array result an array, never null. That is usually more informative than stopping, because
 * the sample carries on and reveals what it does next.
 *
 * <p>The class <em>object</em> of a missing class is not a phantom; see
 * {@link GuestClass#missing}.
 */
public final class PhantomObject {

    /** Internal name of the class this object pretends to be. */
    public final String type;

    /**
     * True for the single element of an array that a call into a missing class returned. Such
     * an element answers its own array-returning calls with an empty array, so that code
     * walking a tree of them ends after one step.
     */
    public final boolean arrayElement;

    /**
     * How many calls returning the placeholder's own type lie between this one and the first:
     * {@code root.parent().parent()} is depth 2. A walk along such a chain is ended once it is
     * deeper than any chain of calls a program writes out by hand.
     */
    public final int depth;

    public PhantomObject(String type) {
        this(type, false, 0);
    }

    /** @param arrayElement see {@link #arrayElement} */
    public PhantomObject(String type, boolean arrayElement) {
        this(type, arrayElement, 0);
    }

    /**
     * @param arrayElement see {@link #arrayElement}
     * @param depth        see {@link #depth}
     */
    public PhantomObject(String type, boolean arrayElement, int depth) {
        this.type = type;
        this.arrayElement = arrayElement;
        this.depth = depth;
    }

    /**
     * What the sample sees if it prints the object: the form {@code Object.toString} gives an
     * instance of the class, not a word of the emulator's. Reports mark a placeholder
     * themselves ({@link #describe}).
     */
    @Override
    public String toString() {
        return type.replace('/', '.') + '@' + Integer.toHexString(0x1b6d3586 ^ type.hashCode());
    }

    /** The placeholder as a report shows it: {@code phantom:} and the class it stands for. */
    public String describe() {
        return "phantom:" + type;
    }
}
