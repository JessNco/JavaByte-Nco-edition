package dev.javabyte.guest.sim;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/**
 * Stands for a native-memory library such as LWJGL's {@code MemoryUtil}, which a game brings
 * and the analysis lacks. Never packaged with {@link FontLoader}, so every call on it is a call
 * on a missing class.
 */
public final class AbsentMemory {

    private AbsentMemory() {}

    public static ByteBuffer allocate(int size) {
        return ByteBuffer.allocateDirect(size);
    }

    public static ByteBuffer allocateAligned(int alignment, int size) {
        return ByteBuffer.allocateDirect(size);
    }

    public static IntBuffer ints(int count) {
        return IntBuffer.allocate(count);
    }

    public static FloatBuffer floats(int count) {
        return FloatBuffer.allocate(count);
    }

    /** Names no size: the next piece of something, or null when there is none left. */
    public static ByteBuffer next() {
        return null;
    }

    public static void free(ByteBuffer buffer) {}
}
