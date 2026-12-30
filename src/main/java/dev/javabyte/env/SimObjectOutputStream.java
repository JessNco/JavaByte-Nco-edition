package dev.javabyte.env;

import dev.javabyte.host.StandIn;
import dev.javabyte.model.GuestClass;
import dev.javabyte.model.GuestInstance;
import dev.javabyte.model.InstanceState;
import dev.javabyte.shell.ShellInstance;
import dev.javabyte.shell.ShellSerial;
import dev.javabyte.vm.VirtualMachine;
import java.io.Externalizable;
import java.io.IOException;
import java.io.NotSerializableException;
import java.io.ObjectOutputStream;
import java.io.ObjectStreamClass;
import java.io.ObjectStreamConstants;
import java.io.ObjectStreamField;
import java.io.OutputStream;
import java.io.Serializable;

/**
 * What {@code new ObjectOutputStream(out)} gives the sample: the JDK's stream, which writes the
 * sample's own objects as a real JVM does.
 *
 * <p>The JDK's stream does nearly all of it, because the generated class behind a guest object
 * carries the guest class's serialized form (see {@link ShellSerial}). Two things are added
 * here. Just before an object is written its field values are copied to where the JDK reads
 * them. And the description of a guest class in the stream is written with the guest class's
 * name and its fields' declared types, where the JDK would write the generated class's.
 */
public class SimObjectOutputStream extends ObjectOutputStream implements StandIn {

    private final VirtualMachine vm = VirtualMachine.current();

    public SimObjectOutputStream(OutputStream out) throws IOException {
        super(out);
        enableReplaceObject(true);
    }

    /** For a sample's subclass that writes everything itself ({@code writeObjectOverride}). */
    protected SimObjectOutputStream() throws IOException {
        super();
    }

    @Override
    public String standsFor() {
        return "java/io/ObjectOutputStream";
    }

    /**
     * Called by the JDK for every object on its way into the stream, after the object's own
     * {@code writeReplace}. Nothing is replaced: a guest object is made ready, and one that a
     * real JVM would refuse is refused under the sample's class name.
     */
    @Override
    protected Object replaceObject(Object obj) throws IOException {
        if (vm == null || !(obj instanceof GuestInstance guest)) {
            return obj;
        }
        InstanceState state = guest.javabyte$state();
        if (state == null) {
            return obj;
        }
        if (!(obj instanceof Serializable)) {
            throw new NotSerializableException(state.type.dottedName());
        }
        if (obj instanceof ShellInstance && !(obj instanceof Enum) && !ShellSerial.prepareWrite(vm, obj)) {
            vm.events.addOnce("serial-unsupported:" + state.type.name, "gap", "unsupported",
                    "detail", "serialization of " + state.type.dottedName()
                            + ": its fields cannot be laid out (serialPersistentFields, or two fields of one name)");
            throw new NotSerializableException(state.type.dottedName());
        }
        return obj;
    }

    @Override
    public void defaultWriteObject() throws IOException {
        if (vm != null) {
            ShellSerial.beforeDefaultWrite(vm);
        }
        super.defaultWriteObject();
    }

    /**
     * Writes a class's description. For a guest class this is its own name, its
     * {@code serialVersionUID}, and its serializable fields with the types it declares, in the
     * layout of the Java Object Serialization Specification, 6.4.
     */
    @Override
    protected void writeClassDescriptor(ObjectStreamClass desc) throws IOException {
        Class<?> cls = desc.forClass();
        GuestClass guest = vm == null || cls == null ? null : vm.shells.guestFor(cls);
        if (guest == null) {
            super.writeClassDescriptor(desc);
            return;
        }
        ShellSerial.Level level = vm.shells.serialLevel(cls);
        writeUTF(guest.dottedName());
        writeLong(desc.getSerialVersionUID());
        int flags;
        if (Enum.class.isAssignableFrom(cls)) {
            flags = ObjectStreamConstants.SC_SERIALIZABLE | ObjectStreamConstants.SC_ENUM;
        } else if (Externalizable.class.isAssignableFrom(cls)) {
            flags = ObjectStreamConstants.SC_EXTERNALIZABLE | ObjectStreamConstants.SC_BLOCK_DATA;
        } else {
            flags = ObjectStreamConstants.SC_SERIALIZABLE
                    | (level != null && level.writeObject() ? ObjectStreamConstants.SC_WRITE_METHOD : 0);
        }
        writeByte(flags);
        ObjectStreamField[] fields = desc.getFields();
        writeShort(fields.length);
        for (ObjectStreamField field : fields) {
            String declared = level == null ? null : level.declaredType(field.getName());
            if (field.isPrimitive()) {
                writeByte(field.getTypeCode());
                writeUTF(field.getName());
            } else {
                String type = declared == null ? field.getTypeString() : declared;
                writeByte(type.charAt(0));
                writeUTF(field.getName());
                // A type is written as a string object, once per stream and by reference after
                // that; the JDK finds its own earlier ones by identity and interns them all.
                writeObject(type.intern());
            }
        }
    }
}
