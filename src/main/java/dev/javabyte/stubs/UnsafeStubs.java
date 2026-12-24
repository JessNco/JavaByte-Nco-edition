package dev.javabyte.stubs;

import dev.javabyte.host.CallContext;
import dev.javabyte.model.FieldRef;
import dev.javabyte.model.GuestClass;
import dev.javabyte.model.InstanceState;
import dev.javabyte.model.Mirrors;
import dev.javabyte.model.PlainObject;
import dev.javabyte.vm.GuestThrow;
import dev.javabyte.vm.VirtualMachine;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * {@code sun.misc.Unsafe} (and {@code jdk.internal.misc.Unsafe}), simulated.
 *
 * <p>Obfuscators and loaders use Unsafe to write fields they could not otherwise reach, to make
 * objects without running a constructor, to throw checked exceptions unannounced and to keep
 * bytes off the heap. Nothing here obtains or calls the real Unsafe. The object the sample
 * holds stays a placeholder, and every method is answered from the emulator's own state:
 *
 * <ul>
 *   <li><b>Fields.</b> {@code objectFieldOffset}, {@code staticFieldOffset} and
 *       {@code staticFieldBase} give tokens for fields of the sample's own classes. The
 *       accessors accept a token only with an object (or class) that has that field.</li>
 *   <li><b>Arrays.</b> Offsets are {@code arrayBaseOffset} (16) plus a multiple of
 *       {@code arrayIndexScale}, checked against the array's bounds. A {@code byte[]} can also
 *       be read and written as wider values, little-endian, as hashing code does.</li>
 *   <li><b>Raw memory.</b> {@code allocateMemory} hands out made-up addresses backed by byte
 *       arrays of the emulator's; reads and writes outside a live block are refused.</li>
 * </ul>
 *
 * <p>An access the simulation cannot place (a field of a real JDK object such as the inside of
 * a {@code String}, an offset that is no field's, an address nobody allocated) is recorded as
 * a gap and answered with zero or null. It is never performed by reflection or passed to the
 * host.
 */
final class UnsafeStubs {

    private static final List<String> OWNERS = List.of("sun/misc/Unsafe", "jdk/internal/misc/Unsafe");

    /** What a 64-bit HotSpot with compressed references reports. */
    private static final int ARRAY_BASE = 16;
    private static final int ADDRESS_SIZE = 8;
    private static final int PAGE_SIZE = 4096;

    /** First field token; real offsets also start after the 12-byte object header. */
    private static final long FIRST_FIELD_TOKEN = 12;
    /** First made-up native address. */
    private static final long FIRST_ADDRESS = 0x0000_7f3a_1000_0000L;
    /** Most bytes of simulated native memory a run may hold at once. */
    private static final long MEMORY_LIMIT = 64L << 20;

    private final VirtualMachine vm;
    private final Map<FieldRef, Long> tokens = new HashMap<>();
    private final Map<Long, FieldRef> fields = new HashMap<>();
    private long nextToken = FIRST_FIELD_TOKEN;
    /** Live blocks of simulated native memory by address. */
    private final TreeMap<Long, byte[]> memory = new TreeMap<>();
    private long nextAddress = FIRST_ADDRESS;
    private long allocated;

    private UnsafeStubs(VirtualMachine vm) {
        this.vm = vm;
    }

    /** Installs this class's stubs on the machine; called once per run from {@code BuiltinStubs}. */
    static void install(VirtualMachine vm) {
        UnsafeStubs unsafe = new UnsafeStubs(vm);
        for (String owner : OWNERS) {
            // The class-defining methods keep their own, more specific stubs (ClassLoaderStubs).
            vm.stubs.onClass(owner, unsafe::call);
        }
    }

    /** The kinds of value an accessor moves, with the width each has in memory. */
    private enum Kind {
        BOOLEAN("Boolean", "Z", 1), BYTE("Byte", "B", 1), SHORT("Short", "S", 2), CHAR("Char", "C", 2),
        INT("Int", "I", 4), LONG("Long", "J", 8), FLOAT("Float", "F", 4), DOUBLE("Double", "D", 8),
        ADDRESS("Address", "J", 8), OBJECT("Object", null, 4), REFERENCE("Reference", null, 4);

        final String word;
        final String descriptor;
        final int width;

        Kind(String word, String descriptor, int width) {
            this.word = word;
            this.descriptor = descriptor;
            this.width = width;
        }

        boolean isReference() {
            return descriptor == null;
        }
    }

    /** Accessor name prefixes, longest first so that {@code getAndSet} is not read as {@code get}. */
    private static final List<String> OPERATIONS = List.of("weakCompareAndSet", "compareAndExchange",
            "compareAndSwap", "compareAndSet", "getAndAdd", "getAndSet", "putOrdered", "put", "get");

    private Object call(CallContext ctx) {
        switch (ctx.name) {
            case "getUnsafe":
                return new dev.javabyte.model.PhantomObject(ctx.owner);
            case "addressSize":
                return ADDRESS_SIZE;
            case "pageSize":
                return PAGE_SIZE;
            case "objectFieldOffset":
                return fieldToken(ctx, false);
            case "staticFieldOffset":
                return fieldToken(ctx, true);
            case "staticFieldBase":
                return staticBase(ctx);
            case "arrayBaseOffset":
                return arrayScale(ctx) == 0 ? 0 : ARRAY_BASE;
            case "arrayIndexScale":
                return arrayScale(ctx);
            case "allocateInstance":
                return allocateInstance(ctx);
            case "throwException":
                if (ctx.arg(0) == null) {
                    throw ctx.raise(new NullPointerException());
                }
                vm.events.addOnce("unsafe-throw:" + vm.types.nameOf(ctx.arg(0)), "reflect", "unsafe-throw",
                        "exception", vm.types.nameOf(ctx.arg(0)));
                throw new GuestThrow(ctx.arg(0));
            case "ensureClassInitialized":
                if (ctx.arg(0) instanceof GuestClass cls) {
                    vm.ensureInitialised(cls);
                }
                return null;
            case "shouldBeInitialized":
                return ctx.arg(0) instanceof GuestClass cls && cls.initState != GuestClass.InitState.INITIALISED ? 1 : 0;
            case "loadFence", "storeFence", "fullFence", "invokeCleaner":
                return null;
            case "monitorEnter":
                vm.scheduler.monitorEnter(ctx.arg(0));
                return null;
            case "monitorExit":
                vm.scheduler.monitorExit(ctx.arg(0));
                return null;
            case "park":
                return park(ctx);
            case "unpark":
                return vm.router.invokeStatic("java/util/concurrent/locks/LockSupport", "unpark",
                        "(Ljava/lang/Thread;)V", new Object[] {ctx.arg(0)});
            case "allocateMemory":
                return allocate(ctx, (Long) ctx.arg(0));
            case "reallocateMemory":
                return reallocate(ctx);
            case "freeMemory":
                free((Long) ctx.arg(0));
                return null;
            case "setMemory":
                return setMemory(ctx);
            case "copyMemory":
                return copyMemory(ctx);
            default:
                return access(ctx);
        }
    }

    // ------------------------------------------------------------------ fields and objects

    /** {@code objectFieldOffset(Field)}, {@code objectFieldOffset(Class, String)} and {@code staticFieldOffset(Field)}. */
    private Object fieldToken(CallContext ctx, boolean wantStatic) {
        if (ctx.arg(0) == null) {
            throw ctx.raise(new NullPointerException());
        }
        FieldRef ref = null;
        if (ctx.arg(0) instanceof Mirrors.FieldMirror mirror) {
            ref = mirror.declaring().declaredField(mirror.field().name, mirror.field().desc);
        } else if (ctx.arg(0) instanceof GuestClass cls && ctx.argCount() == 2 && ctx.arg(1) instanceof String name) {
            ref = cls.node.fields.stream().filter(field -> field.name.equals(name)).findFirst()
                    .map(field -> cls.declaredField(name, field.desc)).orElse(null);
            if (ref == null) {
                throw ctx.raise(new InternalError(name));
            }
        }
        if (ref == null) {
            // A field of a real JDK class: its offset would let the sample into host objects.
            return refuse(ctx, "a field of a JDK class (" + jdkField(ctx.arg(0)) + ')');
        }
        if (ref.isStatic() != wantStatic) {
            throw ctx.raise(new IllegalArgumentException());
        }
        FieldRef field = ref;
        long token = tokens.computeIfAbsent(field, key -> {
            long made = nextToken;
            nextToken += 4;
            fields.put(made, key);
            return made;
        });
        vm.events.addOnce("unsafe-field:" + field.declaring().name + '.' + field.name(), "reflect", "unsafe-field",
                "class", field.declaring().dottedName(), "field", field.name());
        return token;
    }

    /** {@code staticFieldBase(Field)}: the class itself, as on a real JVM. */
    private Object staticBase(CallContext ctx) {
        if (ctx.arg(0) instanceof Mirrors.FieldMirror mirror) {
            if ((mirror.field().access & Opcodes.ACC_STATIC) == 0) {
                throw ctx.raise(new IllegalArgumentException());
            }
            return mirror.declaring();
        }
        if (ctx.arg(0) == null) {
            throw ctx.raise(new NullPointerException());
        }
        return refuse(ctx, "a field of a JDK class (" + jdkField(ctx.arg(0)) + ')');
    }

    /** {@code arrayIndexScale(Class)}; 0 for a class that is not an array. */
    private int arrayScale(CallContext ctx) {
        if (ctx.arg(0) == null) {
            throw ctx.raise(new NullPointerException());
        }
        String descriptor = vm.types.descriptorOf(ctx.arg(0));
        if (descriptor == null || descriptor.charAt(0) != '[') {
            throw ctx.raise(new IllegalArgumentException());
        }
        return scaleOf(descriptor.charAt(1));
    }

    private static int scaleOf(char element) {
        return switch (element) {
            case 'Z', 'B' -> 1;
            case 'C', 'S' -> 2;
            case 'J', 'D' -> 8;
            default -> 4; // int, float and (compressed) references
        };
    }

    /** {@code allocateInstance(Class)}: an object of a sample class whose constructor never ran. */
    private Object allocateInstance(CallContext ctx) {
        Object type = ctx.arg(0);
        if (type == null) {
            throw ctx.raise(new NullPointerException());
        }
        if (!(type instanceof GuestClass cls)) {
            return refuse(ctx, "a JDK class (" + (type instanceof Class<?> cls ? cls.getName() : vm.types.nameOf(type)) + ')');
        }
        if ((cls.node.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE)) != 0) {
            throw ctx.raise(new InstantiationException(cls.dottedName()));
        }
        if (vm.shells.shellFor(cls) != null) {
            // Its JDK superclass has a real constructor, which cannot be skipped from here.
            return refuse(ctx, cls.dottedName() + ", which extends a JDK class,");
        }
        vm.ensureInitialised(cls);
        vm.events.addOnce("unsafe-allocate:" + cls.name, "reflect", "unsafe-allocate", "class", cls.dottedName());
        return new PlainObject(new InstanceState(cls));
    }

    /** {@code park(isAbsolute, time)}, as {@code LockSupport} does it. */
    private Object park(CallContext ctx) {
        boolean absolute = ctx.boolArg(0);
        long time = (Long) ctx.arg(1);
        String support = "java/util/concurrent/locks/LockSupport";
        if (absolute) {
            return vm.router.invokeStatic(support, "parkUntil", "(J)V", new Object[] {time});
        }
        return time == 0 ? vm.router.invokeStatic(support, "park", "()V", new Object[0])
                : vm.router.invokeStatic(support, "parkNanos", "(J)V", new Object[] {time});
    }

    // ------------------------------------------------------------------ accessors

    /** One place a value can be read from and written to. */
    private interface Slot {
        Object get();

        void set(Object value);
    }

    /**
     * Every {@code get*}, {@code put*}, {@code getAndAdd*}, {@code getAndSet*} and
     * compare-and-set method: the name gives the operation and the kind of value, whatever
     * suffix ({@code Volatile}, {@code Release}, ...) follows.
     */
    private Object access(CallContext ctx) {
        String operation = OPERATIONS.stream().filter(ctx.name::startsWith).findFirst().orElse(null);
        Kind kind = null;
        if (operation != null) {
            String rest = ctx.name.substring(operation.length());
            for (Kind candidate : Kind.values()) {
                if (rest.startsWith(candidate.word)) {
                    kind = candidate;
                }
            }
        }
        Type[] parameters = Type.getArgumentTypes(ctx.desc);
        if (kind == null || parameters.length == 0) {
            return vm.router.gap(ctx.owner.replace('/', '.') + '.' + ctx.name + ctx.desc + " is not simulated", ctx.desc);
        }
        // (Object base, long offset, ...) or, for raw memory, (long address, ...).
        boolean hasBase = parameters[0].getSort() != Type.LONG;
        Object base = hasBase ? ctx.arg(0) : null;
        long offset = (Long) ctx.arg(hasBase ? 1 : 0);
        int next = hasBase ? 2 : 1;
        Slot slot = slot(base, offset, kind);
        if (slot == null) {
            return refuse(ctx, base == null ? "memory that is not allocated"
                    : base.getClass().isArray() ? "an array (" + vm.types.nameOf(base) + ") outside its elements"
                    : vm.types.nameOf(base) + ", at an offset that is no field of its own of that type,");
        }
        switch (operation) {
            case "get":
                return slot.get();
            case "put", "putOrdered":
                slot.set(ctx.arg(next));
                return null;
            case "getAndSet": {
                Object old = slot.get();
                slot.set(ctx.arg(next));
                return old;
            }
            case "getAndAdd": {
                Object old = slot.get();
                slot.set(old instanceof Long value ? (Object) (value + (Long) ctx.arg(next))
                        : (Object) kindValue(kind, ((Number) old).longValue() + ((Number) ctx.arg(next)).longValue()));
                return old;
            }
            default: {
                Object old = slot.get();
                boolean same = kind.isReference() ? old == ctx.arg(next) : Objects.equals(old, ctx.arg(next));
                if (same) {
                    slot.set(ctx.arg(next + 1));
                }
                return operation.equals("compareAndExchange") ? old : same ? 1 : 0;
            }
        }
    }

    /** An int-like kind's value in the interpreter's form, cut to the kind's width. */
    private static Object kindValue(Kind kind, long value) {
        return switch (kind) {
            case BYTE -> (int) (byte) value;
            case SHORT -> (int) (short) value;
            case CHAR -> (int) (char) value;
            case BOOLEAN -> value != 0 ? 1 : 0;
            default -> (int) value;
        };
    }

    /** Finds what {@code base} and {@code offset} name, or null if the simulation has nothing there. */
    private Slot slot(Object base, long offset, Kind kind) {
        if (base == null) {
            return kind.isReference() ? null : memorySlot(offset, kind);
        }
        if (base.getClass().isArray()) {
            return arraySlot(base, offset, kind);
        }
        FieldRef ref = fields.get(offset);
        if (ref == null || !matches(kind, ref.desc())) {
            return null;
        }
        if (ref.isStatic()) {
            // The base is what staticFieldBase gave: the field's class.
            if (base != ref.declaring()) {
                return null;
            }
            return new Slot() {
                @Override
                public Object get() {
                    return vm.fields.getStatic(ref);
                }

                @Override
                public void set(Object value) {
                    vm.fields.putStatic(ref, value);
                }
            };
        }
        InstanceState state = vm.stateOf(base);
        if (state == null || !state.type.isSubtypeOf(ref.declaring().name) || ref.slot() >= state.fields.length) {
            return null;
        }
        return new Slot() {
            @Override
            public Object get() {
                return state.fields[ref.slot()];
            }

            @Override
            public void set(Object value) {
                state.fields[ref.slot()] = value;
            }
        };
    }

    /** Whether an accessor of {@code kind} fits a field of this descriptor exactly. */
    private static boolean matches(Kind kind, String descriptor) {
        return kind.isReference() ? descriptor.charAt(0) == 'L' || descriptor.charAt(0) == '['
                : kind != Kind.ADDRESS && kind.descriptor.equals(descriptor);
    }

    private Slot arraySlot(Object array, long offset, Kind kind) {
        char element = Type.getDescriptor(array.getClass()).charAt(1);
        boolean referenceArray = element == 'L' || element == '[';
        if (kind.isReference() != referenceArray) {
            return null;
        }
        long position = offset - ARRAY_BASE;
        int length = java.lang.reflect.Array.getLength(array);
        if (!referenceArray && element != kind.descriptor.charAt(0)) {
            // Wider values over a byte[]: how hashing and comparison code reads eight bytes at once.
            if (!(array instanceof byte[] bytes) || position < 0 || position + kind.width > bytes.length) {
                return null;
            }
            return bytesSlot(bytes, (int) position, kind);
        }
        int scale = scaleOf(element);
        if (position < 0 || position % scale != 0 || position / scale >= length) {
            return null;
        }
        int index = (int) (position / scale);
        return new Slot() {
            @Override
            public Object get() {
                Object value = java.lang.reflect.Array.get(array, index);
                // The interpreter keeps every int-like value as an Integer.
                return value instanceof Boolean flag ? (Object) (flag ? 1 : 0)
                        : value instanceof Character character ? (Object) (int) character
                        : value instanceof Byte || value instanceof Short ? (Object) ((Number) value).intValue() : value;
            }

            @Override
            public void set(Object value) {
                switch (element) {
                    case 'Z' -> ((boolean[]) array)[index] = ((Integer) value) != 0;
                    case 'B' -> ((byte[]) array)[index] = ((Integer) value).byteValue();
                    case 'S' -> ((short[]) array)[index] = ((Integer) value).shortValue();
                    case 'C' -> ((char[]) array)[index] = (char) ((Integer) value).intValue();
                    default -> {
                        try {
                            java.lang.reflect.Array.set(array, index, value);
                        } catch (IllegalArgumentException wrongType) {
                            throw vm.raise(new ArrayStoreException(vm.types.nameOf(value)));
                        }
                    }
                }
            }
        };
    }

    /** A value of {@code kind} at a position in a byte array, little-endian like the simulated machine. */
    private static Slot bytesSlot(byte[] bytes, int position, Kind kind) {
        ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        return new Slot() {
            @Override
            public Object get() {
                return switch (kind) {
                    case BOOLEAN -> buffer.get(position) != 0 ? 1 : 0;
                    case BYTE -> (int) buffer.get(position);
                    case SHORT -> (int) buffer.getShort(position);
                    case CHAR -> (int) buffer.getChar(position);
                    case INT -> buffer.getInt(position);
                    case FLOAT -> buffer.getFloat(position);
                    case DOUBLE -> buffer.getDouble(position);
                    default -> buffer.getLong(position);
                };
            }

            @Override
            public void set(Object value) {
                switch (kind) {
                    case BOOLEAN, BYTE -> buffer.put(position, ((Integer) value).byteValue());
                    case SHORT, CHAR -> buffer.putShort(position, ((Integer) value).shortValue());
                    case INT -> buffer.putInt(position, (Integer) value);
                    case FLOAT -> buffer.putFloat(position, (Float) value);
                    case DOUBLE -> buffer.putDouble(position, (Double) value);
                    default -> buffer.putLong(position, (Long) value);
                }
            }
        };
    }

    // ------------------------------------------------------------------ raw memory

    /** The live block holding {@code count} bytes from {@code address}, or null. */
    private Map.Entry<Long, byte[]> block(long address, long count) {
        Map.Entry<Long, byte[]> entry = memory.floorEntry(address);
        if (entry == null || count < 0 || address - entry.getKey() + count > entry.getValue().length) {
            return null;
        }
        return entry;
    }

    private Slot memorySlot(long address, Kind kind) {
        Map.Entry<Long, byte[]> entry = block(address, kind.width);
        return entry == null ? null : bytesSlot(entry.getValue(), (int) (address - entry.getKey()), kind);
    }

    private Object allocate(CallContext ctx, long bytes) {
        if (bytes < 0) {
            throw ctx.raise(new IllegalArgumentException());
        }
        if (bytes == 0) {
            return 0L;
        }
        if (bytes > MEMORY_LIMIT - allocated) {
            throw ctx.raise(new OutOfMemoryError("Unable to allocate " + bytes + " bytes"));
        }
        long address = nextAddress;
        // Blocks are spaced out, so that running off the end of one never lands in the next.
        nextAddress += (bytes + 2L * PAGE_SIZE) & -(long) PAGE_SIZE;
        memory.put(address, new byte[(int) bytes]);
        allocated += bytes;
        vm.events.addOnce("unsafe-memory", "reflect", "unsafe-memory", "bytes", bytes);
        return address;
    }

    private void free(long address) {
        byte[] freed = memory.remove(address);
        if (freed != null) {
            allocated -= freed.length;
        }
    }

    private Object reallocate(CallContext ctx) {
        long address = (Long) ctx.arg(0);
        long bytes = (Long) ctx.arg(1);
        byte[] old = memory.get(address);
        if (bytes == 0) {
            free(address);
            return 0L;
        }
        // The old block is released first, as a real allocator may reuse its space.
        free(address);
        long moved = (Long) allocate(ctx, bytes);
        if (old != null) {
            System.arraycopy(old, 0, memory.get(moved), 0, (int) Math.min(old.length, bytes));
        }
        return moved;
    }

    /** The bytes that {@code (base, offset)} and a length name: a block of raw memory or a byte array. */
    private ByteBuffer span(Object base, long offset, long count) {
        if (count < 0 || count > Integer.MAX_VALUE) {
            return null;
        }
        if (base == null) {
            Map.Entry<Long, byte[]> entry = block(offset, count);
            return entry == null ? null : ByteBuffer.wrap(entry.getValue(), (int) (offset - entry.getKey()), (int) count);
        }
        long position = offset - ARRAY_BASE;
        if (base instanceof byte[] bytes && position >= 0 && position + count <= bytes.length) {
            return ByteBuffer.wrap(bytes, (int) position, (int) count);
        }
        return null;
    }

    /** {@code setMemory(address, bytes, value)} and {@code setMemory(base, offset, bytes, value)}. */
    private Object setMemory(CallContext ctx) {
        boolean hasBase = ctx.argCount() == 4;
        int first = hasBase ? 1 : 0;
        ByteBuffer target = span(hasBase ? ctx.arg(0) : null, (Long) ctx.arg(first), (Long) ctx.arg(first + 1));
        if (target == null) {
            return refuse(ctx, "memory that is not allocated");
        }
        byte value = ((Integer) ctx.arg(first + 2)).byteValue();
        while (target.hasRemaining()) {
            target.put(value);
        }
        return null;
    }

    /** {@code copyMemory(from, to, bytes)} and {@code copyMemory(fromBase, fromOffset, toBase, toOffset, bytes)}. */
    private Object copyMemory(CallContext ctx) {
        boolean hasBases = ctx.argCount() == 5;
        long count = (Long) ctx.arg(hasBases ? 4 : 2);
        ByteBuffer from = span(hasBases ? ctx.arg(0) : null, (Long) ctx.arg(hasBases ? 1 : 0), count);
        ByteBuffer to = span(hasBases ? ctx.arg(2) : null, (Long) ctx.arg(hasBases ? 3 : 1), count);
        if (from == null || to == null) {
            return refuse(ctx, "memory that is not allocated, or an object that is not a byte array,");
        }
        byte[] moved = new byte[(int) count]; // through a copy: the two spans may overlap
        from.get(moved);
        to.put(moved);
        return null;
    }

    /**
     * An access the simulation has no place for. It is reported once per method and kind of
     * target (offsets are left out, so a loop over them is one event), and answered with zero or null; nothing is read or written anywhere.
     */
    private Object refuse(CallContext ctx, String what) {
        return vm.router.gap("Unsafe." + ctx.name + " on " + what + " is not simulated", ctx.desc);
    }

    /** A JDK field as {@code Class.name}, without calling anything of the sample's. */
    private static String jdkField(Object field) {
        return field instanceof java.lang.reflect.Field real ? real.getDeclaringClass().getName() + '.' + real.getName() : "not a field";
    }
}
