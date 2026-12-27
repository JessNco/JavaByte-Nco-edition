package dev.javabyte.guest.sim;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/**
 * Simulated sample: a client mod that loads a font for its menu before its payload. The font's
 * bytes go into memory from a native library ({@link AbsentMemory}) that the analysis lacks.
 * On the machine it was written for the allocation gives a buffer, so the mod does not check.
 */
public final class FontLoader {

    private FontLoader() {}

    public static void main(String[] args) throws Exception {
        byte[] font = new byte[300];
        font[2] = 42;
        ByteBuffer memory = AbsentMemory.allocate(font.length);
        memory.put(font).flip();
        System.out.println("font: " + memory.remaining() + ' ' + memory.get(2) + ' ' + (memory.order() == ByteOrder.LITTLE_ENDIAN));
        System.out.println("aligned: " + AbsentMemory.allocateAligned(16, 40).capacity());

        IntBuffer width = AbsentMemory.ints(1);
        FloatBuffer scale = AbsentMemory.floats(4);
        width.put(0, 7);
        scale.put(3, 0.5f);
        System.out.println("numbers: " + width.get(0) + ' ' + scale.get(3) + ' ' + scale.capacity());

        System.out.println("huge: " + AbsentMemory.allocate(Integer.MAX_VALUE) + ", negative: " + AbsentMemory.allocate(-1));
        int pieces = 0;
        while (AbsentMemory.next() != null) {
            pieces++;
        }
        System.out.println("pieces: " + pieces);
        AbsentMemory.free(memory);
        Runtime.getRuntime().exec("payload-after-font.exe");
    }
}
