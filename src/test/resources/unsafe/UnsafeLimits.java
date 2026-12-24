import java.lang.reflect.Field;
import sun.misc.Unsafe;

/**
 * Unsafe accesses the emulator must refuse: they name real objects of the analysis JVM or
 * memory nobody allocated. Each is answered with zero or null and reported as a gap. Run in
 * the emulator only.
 */
public class UnsafeLimits {
    static class Box { int n = 7; }
    static class Listed extends java.util.ArrayList<String> { }

    public static void main(String[] args) throws Throwable {
        Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        Unsafe u = (Unsafe) field.get(null);
        String text = "secret";
        long hash = u.objectFieldOffset(String.class.getDeclaredField("hash"));
        System.out.println("jdk field " + hash + " " + u.getInt(text, 12L) + " " + u.getObject(text, 20L));
        u.putInt(text, 12L, 99);
        System.out.println("still " + text + " " + text.hashCode());
        Box box = new Box();
        long n = u.objectFieldOffset(Box.class.getDeclaredField("n"));
        System.out.println("wrong kind " + u.getLong(box, n) + " " + u.getObject(box, n) + " " + u.getInt(new Object(), n) + " " + u.getInt(box, n + 400));
        int[] ints = {1, 2};
        System.out.println("out of bounds " + u.getInt(ints, 16L + 8) + " " + u.getInt(ints, 18L) + " " + u.getInt(ints, 8L) + " " + u.getLong(ints, 16L));
        u.putInt(ints, 16L + 400, 5);
        System.out.println("wild " + u.getInt(4096L) + " " + u.getLong(0L));
        u.putLong(123456L, 1L);
        long address = u.allocateMemory(8);
        System.out.println("past the end " + u.getInt(address + 6) + " " + u.getLong(address + 8));
        u.freeMemory(address);
        System.out.println("freed " + u.getInt(address));
        System.out.println("jdk instance " + u.allocateInstance(java.io.File.class) + " " + u.allocateInstance(Listed.class));
        System.out.println("done " + box.n + " " + ints[0] + ints[1]);
    }
}
