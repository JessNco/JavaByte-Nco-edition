import java.lang.reflect.Field;
import sun.misc.Unsafe;

/**
 * What obfuscators and loaders do with {@code sun.misc.Unsafe}: fields written by offset,
 * objects made without a constructor, arrays and off-heap memory read and written directly,
 * a checked exception thrown unannounced. It prints the same on a real JVM and in the emulator.
 *
 * <p>The build compiles with {@code --release}, which hides {@code sun.misc}, so this file is a
 * test resource that {@code ModernJdkTest} compiles itself, against the JDK running the tests.
 */
public class UnsafeTricks {
    static class Box { int n = 7; long big = 5L; Object ref = "r"; volatile int v = 1; boolean flag; byte b = 3; short s = 4; char c = 'x'; float f = 1.5f; double d = 2.5; }
    static class Sub extends Box { int extra = 11; }
    static class NoCtor { int f = 42; String s = "init"; NoCtor() { throw new IllegalStateException("ctor ran"); } }
    static int counter = 3;
    static String label = "L";

    public static void main(String[] args) throws Throwable {
        Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        Unsafe u = (Unsafe) field.get(null);
        System.out.println("got " + (u != null) + " " + u.getClass().getName());
        System.out.println("sizes " + u.addressSize() + " " + u.pageSize());

        Box box = new Box();
        long n = u.objectFieldOffset(Box.class.getDeclaredField("n"));
        System.out.println("read " + u.getInt(box, n));
        u.putInt(box, n, 9);
        System.out.println("write " + box.n);
        System.out.println("cas " + u.compareAndSwapInt(box, n, 9, 10) + " " + u.compareAndSwapInt(box, n, 9, 11) + " " + box.n);
        System.out.println("add " + u.getAndAddInt(box, n, 5) + " " + box.n + " " + u.getAndSetInt(box, n, 1) + " " + box.n);
        long big = u.objectFieldOffset(Box.class.getDeclaredField("big"));
        u.putLong(box, big, 1L << 40);
        System.out.println("long " + box.big + " " + u.getLong(box, big) + " " + u.compareAndSwapLong(box, big, 1L << 40, 6L) + " " + u.getAndAddLong(box, big, 2L) + " " + box.big);
        long ref = u.objectFieldOffset(Box.class.getDeclaredField("ref"));
        System.out.println("ref " + u.getObject(box, ref) + " " + u.compareAndSwapObject(box, ref, "r", "s") + " " + box.ref + " " + u.getAndSetObject(box, ref, "t") + " " + u.getObjectVolatile(box, ref));
        long v = u.objectFieldOffset(Box.class.getDeclaredField("v"));
        u.putIntVolatile(box, v, 21);
        u.putOrderedInt(box, v, u.getIntVolatile(box, v) + 1);
        System.out.println("volatile " + box.v);
        u.putBoolean(box, u.objectFieldOffset(Box.class.getDeclaredField("flag")), true);
        u.putByte(box, u.objectFieldOffset(Box.class.getDeclaredField("b")), (byte) -2);
        u.putShort(box, u.objectFieldOffset(Box.class.getDeclaredField("s")), (short) 300);
        u.putChar(box, u.objectFieldOffset(Box.class.getDeclaredField("c")), 'y');
        u.putFloat(box, u.objectFieldOffset(Box.class.getDeclaredField("f")), 3.25f);
        u.putDouble(box, u.objectFieldOffset(Box.class.getDeclaredField("d")), 4.75);
        System.out.println("small " + box.flag + " " + box.b + " " + box.s + " " + box.c + " " + box.f + " " + box.d
                + " " + u.getBoolean(box, u.objectFieldOffset(Box.class.getDeclaredField("flag")))
                + " " + u.getByte(box, u.objectFieldOffset(Box.class.getDeclaredField("b")))
                + " " + u.getChar(box, u.objectFieldOffset(Box.class.getDeclaredField("c")))
                + " " + u.getDouble(box, u.objectFieldOffset(Box.class.getDeclaredField("d"))));

        Sub sub = new Sub();
        u.putInt(sub, n, 70);
        u.putInt(sub, u.objectFieldOffset(Sub.class.getDeclaredField("extra")), 71);
        System.out.println("inherited " + sub.n + " " + sub.extra);

        Field counterField = UnsafeTricks.class.getDeclaredField("counter");
        Object base = u.staticFieldBase(counterField);
        long counterOffset = u.staticFieldOffset(counterField);
        u.putInt(base, counterOffset, u.getInt(base, counterOffset) + 4);
        Field labelField = UnsafeTricks.class.getDeclaredField("label");
        u.putObject(u.staticFieldBase(labelField), u.staticFieldOffset(labelField), "M");
        System.out.println("static " + counter + " " + label + " " + u.getObject(u.staticFieldBase(labelField), u.staticFieldOffset(labelField)));

        NoCtor made = (NoCtor) u.allocateInstance(NoCtor.class);
        System.out.println("allocate " + made.f + " " + made.s + " " + made.getClass().getSimpleName());

        int[] ints = {1, 2, 3};
        long intBase = u.arrayBaseOffset(int[].class);
        int intScale = u.arrayIndexScale(int[].class);
        u.putInt(ints, intBase + 2L * intScale, 30);
        System.out.println("ints " + intScale + " " + u.getInt(ints, intBase + intScale) + " " + ints[2] + " " + u.compareAndSwapInt(ints, intBase, 1, 10) + " " + ints[0]);
        long[] longs = {5L, 6L};
        u.putLong(longs, u.arrayBaseOffset(long[].class) + (long) u.arrayIndexScale(long[].class), 60L);
        System.out.println("longs " + u.arrayIndexScale(long[].class) + " " + longs[1] + " " + u.getLong(longs, (long) u.arrayBaseOffset(long[].class)));
        byte[] bytes = {1, 2, 3, 4};
        u.putByte(bytes, u.arrayBaseOffset(byte[].class) + 3L, (byte) 40);
        System.out.println("bytes " + u.arrayIndexScale(byte[].class) + " " + bytes[3] + " " + u.getByte(bytes, u.arrayBaseOffset(byte[].class) + 1L));
        Object[] objects = {"a", "b"};
        long objectBase = u.arrayBaseOffset(Object[].class);
        int objectScale = u.arrayIndexScale(Object[].class);
        u.putObject(objects, objectBase + objectScale, "B");
        System.out.println("objects " + objects[1] + " " + u.getObject(objects, objectBase) + " " + u.compareAndSwapObject(objects, objectBase, "a", "A") + " " + objects[0]);
        char[] chars = {'a', 'b'};
        u.putChar(chars, u.arrayBaseOffset(char[].class) + (long) u.arrayIndexScale(char[].class), 'z');
        System.out.println("chars " + new String(chars));

        try {
            u.throwException(new java.io.IOException("sneaky"));
            System.out.println("throw none");
        } catch (Throwable thrown) {
            System.out.println("throw " + thrown);
        }
        long address = u.allocateMemory(32);
        u.setMemory(address, 32, (byte) 0);
        u.putInt(address, 0x11223344);
        u.putLong(address + 8, 0x0102030405060708L);
        u.putByte(address + 16, (byte) 0x7f);
        u.putChar(address + 18, 'k');
        u.putDouble(address + 24, 6.5);
        System.out.println("memory " + (address != 0) + " " + Integer.toHexString(u.getInt(address)) + " " + u.getByte(address) + " "
                + Long.toHexString(u.getLong(address + 8)) + " " + u.getByte(address + 15) + " " + u.getByte(address + 16) + " "
                + u.getChar(address + 18) + " " + u.getDouble(address + 24) + " " + u.getShort(address + 2));
        byte[] packed = {1, 2, 3, 4, 5, 6, 7, 8, 9};
        long byteBase = u.arrayBaseOffset(byte[].class);
        System.out.println("wide " + Long.toHexString(u.getLong(packed, byteBase)) + " " + Integer.toHexString(u.getInt(packed, byteBase + 5)));
        u.putInt(packed, byteBase + 1, 0x0a0b0c0d);
        u.copyMemory(packed, byteBase, null, address, 9);
        long bigger = u.reallocateMemory(address, 64);
        byte[] back = new byte[9];
        u.copyMemory(null, bigger, back, byteBase, 9);
        u.copyMemory(bigger, bigger + 32, 4);
        System.out.println("copy " + java.util.Arrays.toString(back) + " " + Integer.toHexString(u.getInt(bigger + 32)));
        u.freeMemory(bigger);

        java.lang.reflect.Method putInt = Unsafe.class.getMethod("putInt", Object.class, long.class, int.class);
        putInt.invoke(u, box, n, 123);
        System.out.println("reflective " + box.n + " " + Unsafe.class.getMethod("getInt", Object.class, long.class).invoke(u, box, n));
        u.loadFence(); u.storeFence(); u.fullFence();
        System.out.println("done");
    }
}
