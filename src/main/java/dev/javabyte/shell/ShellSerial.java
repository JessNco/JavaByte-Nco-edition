package dev.javabyte.shell;

import dev.javabyte.model.FieldRef;
import dev.javabyte.model.GuestClass;
import dev.javabyte.model.GuestMethod;
import dev.javabyte.model.InstanceState;
import dev.javabyte.vm.GuestThrow;
import dev.javabyte.vm.Values;
import dev.javabyte.vm.VirtualMachine;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.Externalizable;
import java.io.IOException;
import java.io.InvalidClassException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InnerClassNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Java serialization of guest objects, done by the JDK's own {@code ObjectOutputStream} and
 * {@code ObjectInputStream}.
 *
 * <p>The JDK works out how to write an object from its real class. A guest object's real class
 * is a generated shell, so {@link ShellFactory} gives the shell of a serializable guest class
 * the guest class's serialized form: real fields with the guest's field names, its
 * {@code serialVersionUID}, and the special methods ({@code writeObject} and the rest) wherever
 * the guest class has them. This class is the other half: it copies field values between the
 * guest state and those real fields, runs the guest's special methods when the generated ones
 * are called, and gives an object the JDK created while reading a guest state of its own.
 *
 * <p>What the stream is told about each class (its name and the declared types of its fields)
 * is the guest's, written by {@code dev.javabyte.env.SimObjectOutputStream}; reading maps the
 * name back to the shell in {@code dev.javabyte.env.SimObjectInputStream}. Nothing here lets a
 * stream create an object of a class the sample could not create itself: a shell is only ever
 * the sample's own class, and JDK classes in a stream are still judged by
 * {@code dev.javabyte.host.SerializationGuard}.
 */
public final class ShellSerial {

    private ShellSerial() {}

    private static final String WRITE_OBJECT_DESC = "(Ljava/io/ObjectOutputStream;)V";
    private static final String READ_OBJECT_DESC = "(Ljava/io/ObjectInputStream;)V";
    private static final String REPLACER_DESC = "()Ljava/lang/Object;";

    /** One serializable field of a guest class: where its value lives in the guest state. */
    public record SerialField(String name, String desc, int slot) {

        /** The descriptor of the shell's real field: the primitive type itself, or {@code Object}. */
        public String realDescriptor() {
            return desc.length() == 1 ? desc : "Ljava/lang/Object;";
        }
    }

    /** What one shell class holds for serialization: one level of a guest object's class hierarchy. */
    public static final class Level {

        private final GuestClass guest;
        private final boolean externalizable;
        private final long suid;
        /** Null if the class's fields cannot be given to a real class. */
        private final List<SerialField> fields;
        private final boolean writeObject;
        private final boolean readObject;
        private final boolean readObjectNoData;
        private final Map<String, Integer> replacers;
        /** The shell's real fields, in the order of {@link #fields}; found on first use. */
        private Field[] real;

        private Level(GuestClass guest, boolean externalizable, long suid, List<SerialField> fields,
                boolean writeObject, boolean readObject, boolean readObjectNoData, Map<String, Integer> replacers) {
            this.guest = guest;
            this.externalizable = externalizable;
            this.suid = suid;
            this.fields = fields;
            this.writeObject = writeObject;
            this.readObject = readObject;
            this.readObjectNoData = readObjectNoData;
            this.replacers = replacers;
        }

        /**
         * Reads a guest class's serialized form from its class file.
         *
         * @param parent the class the shell will extend: a JDK class or the shell of the guest superclass
         */
        static Level plan(GuestClass guest, Class<?> parent, boolean externalizable) {
            List<SerialField> fields = new ArrayList<>();
            Set<String> names = new HashSet<>();
            boolean supported = true;
            for (FieldNode field : guest.node.fields) {
                if (field.name.equals("serialPersistentFields") && (field.access & Opcodes.ACC_STATIC) != 0) {
                    supported = false; // the class lists its fields itself: a form of its own choosing
                }
                if ((field.access & (Opcodes.ACC_STATIC | Opcodes.ACC_TRANSIENT)) != 0) {
                    continue;
                }
                FieldRef ref = guest.declaredField(field.name, field.desc);
                // Two fields of one name (legal in a class file, and something obfuscators do),
                // or a name the shell uses itself, cannot both be real fields.
                if (ref == null || ref.isStatic() || !names.add(field.name) || field.name.startsWith("javabyte$")
                        || field.name.equals("serialVersionUID") || field.name.equals("serialPersistentFields")) {
                    supported = false;
                    continue;
                }
                fields.add(new SerialField(field.name, field.desc, ref.slot()));
            }
            if (externalizable) {
                fields.clear(); // readExternal and writeExternal move the data themselves
                supported = true;
            }
            Map<String, Integer> replacers = new LinkedHashMap<>();
            for (String name : List.of("writeReplace", "readResolve")) {
                GuestMethod method = guest.declared(name, REPLACER_DESC);
                if (method == null || method.isStatic || method.isAbstract || finalIn(parent, name)) {
                    continue;
                }
                int access = method.node.access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_PRIVATE);
                // Shells do not share the guest's packages, so "package" becomes "protected".
                replacers.put(name, access == 0 ? Opcodes.ACC_PROTECTED : access);
            }
            return new Level(guest, externalizable, serialVersionUid(guest), supported ? List.copyOf(fields) : null,
                    special(guest, "writeObject", WRITE_OBJECT_DESC), special(guest, "readObject", READ_OBJECT_DESC),
                    special(guest, "readObjectNoData", "()V"), replacers);
        }

        /** True if the guest class declares this private instance method, which is what makes it special. */
        private static boolean special(GuestClass guest, String name, String desc) {
            GuestMethod method = guest.declared(name, desc);
            return method != null && !method.isStatic && (method.node.access & Opcodes.ACC_PRIVATE) != 0;
        }

        /** True if a class in the chain declares a final no-argument method of this name, which no shell may override. */
        private static boolean finalIn(Class<?> start, String name) {
            for (Class<?> current = start; current != null; current = current.getSuperclass()) {
                try {
                    int modifiers = current.getDeclaredMethod(name).getModifiers();
                    if (Modifier.isFinal(modifiers) && !Modifier.isPrivate(modifiers)) {
                        return true;
                    }
                } catch (NoSuchMethodException | LinkageError absent) {
                    // not declared here
                }
            }
            return false;
        }

        public GuestClass guest() {
            return guest;
        }

        /** False if this class's fields could not be given to the shell: its objects cannot be serialized. */
        public boolean supported() {
            return fields != null;
        }

        public boolean externalizable() {
            return externalizable;
        }

        public Long suid() {
            return suid;
        }

        public List<SerialField> fields() {
            return fields;
        }

        public boolean writeObject() {
            return writeObject;
        }

        public boolean readObjectNoData() {
            return readObjectNoData;
        }

        public Map<String, Integer> replacers() {
            return replacers;
        }

        /** The type the guest class declares for a field, as a descriptor; null if it has no such field. */
        public String declaredType(String field) {
            if (fields != null) {
                for (SerialField candidate : fields) {
                    if (candidate.name().equals(field)) {
                        return candidate.desc();
                    }
                }
            }
            return null;
        }

        private Field[] real(Class<?> shell) {
            if (real == null) {
                Field[] found = new Field[fields.size()];
                for (int i = 0; i < found.length; i++) {
                    try {
                        found[i] = shell.getDeclaredField(fields.get(i).name());
                        found[i].setAccessible(true);
                    } catch (ReflectiveOperationException e) {
                        throw new IllegalStateException("Shell " + shell.getName() + " lacks " + fields.get(i).name(), e);
                    }
                }
                real = found;
            }
            return real;
        }

        /** Copies this level's field values from the guest state into the shell's real fields. */
        void copyOut(Object shell, Class<?> shellClass, InstanceState state) {
            Field[] targets = real(shellClass);
            try {
                for (int i = 0; i < targets.length; i++) {
                    targets[i].set(shell, Values.toHost(state.fields[fields.get(i).slot()], targets[i].getType()));
                }
            } catch (IllegalAccessException | IllegalArgumentException e) {
                throw new IllegalStateException("Cannot fill " + shellClass.getName(), e);
            }
        }

        /**
         * Copies this level's field values from the shell's real fields into the guest state,
         * and lets go of them. The real fields take any object, so the check a JVM makes when
         * it stores what a stream holds into a typed field is made here.
         */
        void copyIn(VirtualMachine vm, Object shell, Class<?> shellClass, InstanceState state) {
            Field[] sources = real(shellClass);
            try {
                Object[] values = new Object[sources.length];
                // In the order of the names, which is the order the JDK checks them in.
                Integer[] order = new Integer[sources.length];
                for (int i = 0; i < order.length; i++) {
                    order[i] = i;
                }
                java.util.Arrays.sort(order, Comparator.comparing(index -> fields.get(index).name()));
                for (int i : order) {
                    Class<?> type = sources[i].getType();
                    values[i] = Values.fromHost(sources[i].get(shell), type);
                    if (!type.isPrimitive()) {
                        sources[i].set(shell, null);
                        Type declared = Type.getType(fields.get(i).desc());
                        String wanted = declared.getSort() == Type.ARRAY ? declared.getDescriptor() : declared.getInternalName();
                        if (values[i] != null && !vm.types.isInstance(values[i], wanted)) {
                            throw new ClassCastException("cannot assign instance of " + vm.types.nameOf(values[i]).replace('/', '.')
                                    + " to field " + guest.dottedName() + '.' + fields.get(i).name() + " of type "
                                    + declared.getClassName() + " in instance of " + state.type.dottedName());
                        }
                    }
                }
                for (int i = 0; i < values.length; i++) {
                    state.fields[fields.get(i).slot()] = values[i];
                }
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("Cannot read " + shellClass.getName(), e);
            }
        }
    }

    // ------------------------------------------------------------------ what the streams call

    /**
     * Makes a guest object ready to be written: its field values go into the real fields the
     * JDK reads.
     *
     * @return false if the object's class, or one above it, cannot be serialized here
     */
    public static boolean prepareWrite(VirtualMachine vm, Object shell) {
        InstanceState state = ((ShellInstance) shell).javabyte$state();
        boolean complete = true;
        for (Class<?> current = shell.getClass(); ShellInstance.class.isAssignableFrom(current); current = current.getSuperclass()) {
            Level level = vm.shells.serialLevel(current);
            if (level == null) {
                continue;
            }
            if (!level.supported()) {
                complete = false;
            } else if (state != null) {
                level.copyOut(shell, current, state);
            }
        }
        return complete;
    }

    /** One guest object whose own class level is being written or read, innermost first. */
    private record Active(Object shell, Class<?> level, boolean guestMethod) {}

    private static final ThreadLocal<Deque<Active>> ACTIVE = ThreadLocal.withInitial(ArrayDeque::new);

    /**
     * Called as a guest {@code writeObject} asks for the default fields: the method may have
     * changed fields since the object was made ready.
     */
    public static void beforeDefaultWrite(VirtualMachine vm) {
        Active active = ACTIVE.get().peek();
        if (active != null) {
            prepareWrite(vm, active.shell());
        }
    }

    /** Called when a guest {@code readObject} has had the default fields read: they are now in the real fields. */
    public static void afterDefaultRead(VirtualMachine vm) {
        Active active = ACTIVE.get().peek();
        if (active != null && active.guestMethod()) {
            copyIn(vm, active.shell(), active.level());
        }
    }

    private static void copyIn(VirtualMachine vm, Object shell, Class<?> shellClass) {
        Level level = vm.shells.serialLevel(shellClass);
        InstanceState state = ((ShellInstance) shell).javabyte$state();
        if (level != null && level.supported() && state != null) {
            level.copyIn(vm, shell, shellClass, state);
        }
    }

    // ------------------------------------------------------------------ called from generated shells

    /** The shell's {@code writeObject}: runs the guest class's. */
    public static void writeObject(Object self, ObjectOutputStream out, Class<?> level) {
        callSpecial(self, level, "writeObject", WRITE_OBJECT_DESC, new Object[] {out});
    }

    /**
     * The shell's {@code readObject}: runs the guest class's, or reads the default fields as
     * the JDK would have without this method, and takes them into the guest state.
     */
    public static void readObject(Object self, ObjectInputStream in, Class<?> level) throws IOException, ClassNotFoundException {
        VirtualMachine vm = VirtualMachine.current();
        Level plan = vm == null ? null : vm.shells.serialLevel(level);
        if (plan != null && plan.readObject) {
            callSpecial(self, level, "readObject", READ_OBJECT_DESC, new Object[] {in});
            return;
        }
        ((ShellInstance) self).javabyte$state(); // gives the object its state before any field arrives
        Deque<Active> active = ACTIVE.get();
        active.push(new Active(self, level, false));
        try {
            in.defaultReadObject();
        } finally {
            active.pop();
        }
        if (vm != null) {
            copyIn(vm, self, level);
        }
    }

    /** The shell's {@code readObjectNoData}: runs the guest class's. */
    public static void readObjectNoData(Object self, Class<?> level) {
        callSpecial(self, level, "readObjectNoData", "()V", new Object[0]);
    }

    /** The shell's {@code writeReplace} or {@code readResolve}: runs the guest class's and returns its answer. */
    public static Object replace(Object self, Class<?> level, String name) {
        return callSpecial(self, level, name, REPLACER_DESC, new Object[0]);
    }

    private static Object callSpecial(Object self, Class<?> level, String name, String desc, Object[] args) {
        VirtualMachine vm = VirtualMachine.current();
        GuestClass guest = vm == null ? null : vm.shells.guestFor(level);
        GuestMethod method = guest == null ? null : guest.declared(name, desc);
        if (method == null || ((ShellInstance) self).javabyte$state() == null) {
            // Not on an emulator thread: behave as a class without the method would, as
            // ShellDispatch.hasGuestImpl does. A replacer then answers the object itself.
            return self;
        }
        Deque<Active> active = ACTIVE.get();
        active.push(new Active(self, level, true));
        try {
            return vm.router.callGuest(method, self, args);
        } catch (GuestThrow thrown) {
            throw ShellDispatch.sneakyThrow(vm.markGuestOrigin(thrown.asThrowable()));
        } finally {
            active.pop();
        }
    }

    /**
     * Gives a state to a shell that has none and is not under construction: an object the
     * JDK's deserialization created. As on a real JVM, no constructor of a serializable class
     * runs; the no-argument constructor of the nearest superclass that is not serializable
     * does (for an {@code Externalizable} class, its own public one), and a class without it
     * cannot be read.
     *
     * @return the new state, or null if the object is not a serializable guest object
     */
    static InstanceState adopt(Object self) {
        VirtualMachine vm = VirtualMachine.current();
        if (vm == null || !(self instanceof ShellInstance shell) || !(self instanceof Serializable) || self instanceof Enum) {
            return null;
        }
        GuestClass guest = vm.shells.guestFor(self.getClass());
        if (guest == null) {
            return null;
        }
        InstanceState state = new InstanceState(guest);
        shell.javabyte$bind(state);
        try {
            vm.ensureInitialised(guest);
            GuestClass owner = guest;
            if (!(self instanceof Externalizable)) {
                while (owner != null && isSerializable(vm, owner)) {
                    owner = owner.superClass();
                }
            }
            if (owner != null) {
                GuestMethod constructor = owner.declared("<init>", "()V");
                if (constructor == null || !constructorUsable(constructor, guest, self instanceof Externalizable)) {
                    throw ShellDispatch.sneakyThrow(new InvalidClassException(guest.dottedName(), "no valid constructor"));
                }
                vm.router.callGuest(constructor, self, new Object[0]);
            }
        } catch (GuestThrow thrown) {
            throw ShellDispatch.sneakyThrow(vm.markGuestOrigin(thrown.asThrowable()));
        }
        return state;
    }

    private static boolean isSerializable(VirtualMachine vm, GuestClass guest) {
        Class<?> shell = vm.shells.shellFor(guest);
        return shell != null && Serializable.class.isAssignableFrom(shell);
    }

    /** The JDK's rule: public for an Externalizable class; otherwise not private, and package access only from the same package. */
    private static boolean constructorUsable(GuestMethod constructor, GuestClass leaf, boolean externalizable) {
        int access = constructor.node.access;
        if (externalizable) {
            return (access & Opcodes.ACC_PUBLIC) != 0;
        }
        if ((access & Opcodes.ACC_PRIVATE) != 0) {
            return false;
        }
        return (access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED)) != 0
                || packageOf(constructor.owner.name).equals(packageOf(leaf.name));
    }

    private static String packageOf(String internalName) {
        int slash = internalName.lastIndexOf('/');
        return slash < 0 ? "" : internalName.substring(0, slash);
    }

    // ------------------------------------------------------------------ serialVersionUID

    /**
     * A guest class's {@code serialVersionUID}: the constant it declares, or the one the JDK
     * computes for a class that declares none (Java Object Serialization Specification, 4.6),
     * here from the class file instead of a loaded class.
     */
    public static long serialVersionUid(GuestClass guest) {
        for (FieldNode field : guest.node.fields) {
            int constant = Opcodes.ACC_STATIC | Opcodes.ACC_FINAL;
            if (field.name.equals("serialVersionUID") && field.desc.equals("J") && (field.access & constant) == constant) {
                if (field.value instanceof Long declared) {
                    return declared;
                }
                // Assigned in the static initialiser: readable once that has run.
                FieldRef ref = guest.declaredField(field.name, field.desc);
                if (guest.initState == GuestClass.InitState.INITIALISED && ref != null
                        && guest.statics()[ref.slot()] instanceof Long assigned) {
                    return assigned;
                }
            }
        }
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeUTF(guest.dottedName());
            int classAccess = guest.node.access;
            for (InnerClassNode inner : guest.node.innerClasses) {
                if (inner.name.equals(guest.name)) {
                    classAccess = inner.access; // what Class.getModifiers() reports for a nested class
                }
            }
            int classMods = classAccess & (Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT);
            boolean hasMethods = guest.node.methods.stream().anyMatch(method -> !method.name.startsWith("<"));
            if ((classMods & Opcodes.ACC_INTERFACE) != 0) {
                classMods = hasMethods ? classMods | Opcodes.ACC_ABSTRACT : classMods & ~Opcodes.ACC_ABSTRACT;
            }
            out.writeInt(classMods);
            List<String> interfaces = new ArrayList<>();
            for (String name : guest.node.interfaces) {
                interfaces.add(name.replace('/', '.'));
            }
            interfaces.sort(Comparator.naturalOrder());
            for (String name : interfaces) {
                out.writeUTF(name);
            }
            List<FieldNode> fields = new ArrayList<>(guest.node.fields);
            fields.sort(Comparator.comparing(field -> field.name));
            for (FieldNode field : fields) {
                int mods = field.access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED | Opcodes.ACC_STATIC
                        | Opcodes.ACC_FINAL | Opcodes.ACC_VOLATILE | Opcodes.ACC_TRANSIENT);
                if ((mods & Opcodes.ACC_PRIVATE) == 0 || (mods & (Opcodes.ACC_STATIC | Opcodes.ACC_TRANSIENT)) == 0) {
                    out.writeUTF(field.name);
                    out.writeInt(mods);
                    out.writeUTF(field.desc);
                }
            }
            if (guest.node.methods.stream().anyMatch(method -> method.name.equals("<clinit>"))) {
                out.writeUTF("<clinit>");
                out.writeInt(Opcodes.ACC_STATIC);
                out.writeUTF("()V");
            }
            int methodMask = Opcodes.ACC_PUBLIC | Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL
                    | Opcodes.ACC_SYNCHRONIZED | Opcodes.ACC_NATIVE | Opcodes.ACC_ABSTRACT | Opcodes.ACC_STRICT;
            List<MethodNode> constructors = new ArrayList<>();
            List<MethodNode> methods = new ArrayList<>();
            for (MethodNode method : guest.node.methods) {
                if (method.name.equals("<init>")) {
                    constructors.add(method);
                } else if (!method.name.equals("<clinit>")) {
                    methods.add(method);
                }
            }
            constructors.sort(Comparator.comparing(method -> method.desc));
            methods.sort(Comparator.comparing((MethodNode method) -> method.name).thenComparing(method -> method.desc));
            for (List<MethodNode> group : List.of(constructors, methods)) {
                for (MethodNode method : group) {
                    int mods = method.access & methodMask;
                    if ((mods & Opcodes.ACC_PRIVATE) == 0) {
                        out.writeUTF(method.name);
                        out.writeInt(mods);
                        out.writeUTF(method.desc.replace('/', '.'));
                    }
                }
            }
            out.flush();
            byte[] hash = MessageDigest.getInstance("SHA").digest(bytes.toByteArray());
            long suid = 0;
            for (int i = Math.min(hash.length, 8) - 1; i >= 0; i--) {
                suid = (suid << 8) | (hash[i] & 0xFF);
            }
            return suid;
        } catch (IOException | java.security.NoSuchAlgorithmException | RuntimeException e) {
            return 0L; // a name too long to hash or a damaged class file: any constant will do
        }
    }
}
