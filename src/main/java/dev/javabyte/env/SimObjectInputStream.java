package dev.javabyte.env;

import dev.javabyte.host.StandIn;
import dev.javabyte.model.GuestClass;
import dev.javabyte.shell.ShellSerial;
import dev.javabyte.vm.VirtualMachine;
import java.io.IOException;
import java.io.InputStream;
import java.io.InvalidClassException;
import java.io.ObjectInputStream;
import java.io.ObjectStreamClass;
import java.io.Serializable;

/**
 * What {@code new ObjectInputStream(in)} gives the sample: the JDK's stream, which also finds
 * the sample's own classes.
 *
 * <p>A class name in the stream that is one of the sample's (or of a library on its class
 * path) is answered with the generated class that stands for it, which the JDK then fills as it
 * would the real class (see {@link ShellSerial}). No constructor of a serializable class runs,
 * as on a real JVM. Every other name is resolved by the JDK as before, and every class, the
 * sample's included, still passes {@code dev.javabyte.host.SerializationGuard}.
 */
public class SimObjectInputStream extends ObjectInputStream implements StandIn {

    private final VirtualMachine vm = VirtualMachine.current();

    public SimObjectInputStream(InputStream in) throws IOException {
        super(in);
    }

    /** For a sample's subclass that reads everything itself ({@code readObjectOverride}). */
    protected SimObjectInputStream() throws IOException {
        super();
    }

    @Override
    public String standsFor() {
        return "java/io/ObjectInputStream";
    }

    @Override
    protected Class<?> resolveClass(ObjectStreamClass desc) throws IOException, ClassNotFoundException {
        String name = desc.getName();
        GuestClass guest = guestClass(name);
        if (guest == null) {
            Class<?> found = super.resolveClass(desc);
            ClassLoader own = SimObjectInputStream.class.getClassLoader();
            if (own != null && found.getClassLoader() == own) {
                // A class of the emulator or of a library it uses: the sample's world has none.
                throw new ClassNotFoundException(name);
            }
            return found;
        }
        Class<?> shell = vm.shells.shellFor(guest);
        if (shell == null || !Serializable.class.isAssignableFrom(shell)) {
            throw new InvalidClassException(name, "class invalid for deserialization");
        }
        return shell;
    }

    /**
     * An array of a guest class is an {@code Object[]} here, and the JDK binds an array
     * description only to an array class of the same name, so the description is exchanged
     * for the one of the array that will be created.
     */
    @Override
    protected ObjectStreamClass readClassDescriptor() throws IOException, ClassNotFoundException {
        ObjectStreamClass read = super.readClassDescriptor();
        String name = read.getName();
        int dimensions = name.lastIndexOf('[') + 1;
        if (dimensions > 0 && name.endsWith(";") && name.charAt(dimensions) == 'L'
                && guestClass(name.substring(dimensions + 1, name.length() - 1)) != null) {
            Class<?> array = Object.class;
            for (int i = 0; i < dimensions; i++) {
                array = array.arrayType();
            }
            return ObjectStreamClass.lookup(array);
        }
        return read;
    }

    @Override
    public void defaultReadObject() throws IOException, ClassNotFoundException {
        super.defaultReadObject();
        if (vm != null) {
            ShellSerial.afterDefaultRead(vm);
        }
    }

    private GuestClass guestClass(String dottedName) {
        if (vm == null || dottedName.startsWith("[")) {
            return null;
        }
        GuestClass guest = vm.classes.find(dottedName.replace('.', '/'));
        return guest == null || guest.isMissing() || guest.isAbsentJdkClass() ? null : guest;
    }
}
