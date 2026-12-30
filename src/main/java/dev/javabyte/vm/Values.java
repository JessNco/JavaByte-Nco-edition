package dev.javabyte.vm;

import dev.javabyte.model.GuestClass;
import dev.javabyte.model.GuestInstance;
import dev.javabyte.model.PendingInstance;
import dev.javabyte.model.PhantomObject;
import dev.javabyte.model.PlainObject;
import java.lang.reflect.Array;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import org.objectweb.asm.Type;

/**
 * Conversions between the interpreter's value representation and the host JVM's.
 *
 * <p>Inside the interpreter every {@code boolean}, {@code byte}, {@code char}, {@code short} and
 * {@code int} is an {@link Integer}, exactly as the JVM treats them all as {@code int} on its
 * operand stack. Real JDK methods are called through reflection, which insists on the precise
 * primitive type, so values are narrowed on the way out and widened on the way back.
 */
public final class Values {

    private Values() {}

    /** Converts an interpreter value into what reflection expects for a parameter of {@code target} type. */
    public static Object toHost(Object value, Class<?> target) {
        if (value instanceof PendingInstance pending && pending.resolved != null) {
            value = pending.resolved;
        }
        if (target.isPrimitive()) {
            if (value instanceof Integer i) {
                if (target == boolean.class) {
                    return i != 0;
                }
                if (target == char.class) {
                    return (char) i.intValue();
                }
                if (target == byte.class) {
                    return (byte) i.intValue();
                }
                if (target == short.class) {
                    return (short) i.intValue();
                }
            }
            return value;
        }
        if (value instanceof Object[] array && target.isArray() && !target.isInstance(value)) {
            // Arrays of guest types are plain Object[]; a JDK method declared with, say,
            // Runnable[] needs a correctly typed copy.
            try {
                Object typed = Array.newInstance(target.getComponentType(), array.length);
                System.arraycopy(array, 0, typed, 0, array.length);
                return typed;
            } catch (ArrayStoreException e) {
                // An element has no real counterpart (a class mirror, for example). Pass the
                // array through; the call then fails cleanly and is reported as a gap.
                return value;
            }
        }
        return value;
    }

    /** Converts a reflective result of declared type {@code declared} into the interpreter representation. */
    public static Object fromHost(Object value, Class<?> declared) {
        if (!declared.isPrimitive() || value == null) {
            // Boxed objects such as Boolean stay as they are: to the guest they are references.
            return value;
        }
        if (value instanceof Boolean b) {
            return b ? 1 : 0;
        }
        if (value instanceof Character c) {
            return (int) c;
        }
        if (value instanceof Byte || value instanceof Short) {
            return ((Number) value).intValue();
        }
        return value;
    }

    /**
     * Converts a boxed value (as passed to {@code Method.invoke} or a proxy) into the interpreter
     * representation for a parameter of the given JVM type.
     */
    public static Object unbox(Object boxed, Type type) {
        switch (type.getSort()) {
            case Type.BOOLEAN:
                return boxed instanceof Boolean b ? (Object) (b ? 1 : 0) : boxed;
            case Type.CHAR:
                return boxed instanceof Character c ? (Object) (int) c : boxed;
            case Type.BYTE, Type.SHORT, Type.INT:
                return boxed instanceof Number n ? (Object) n.intValue() : boxed;
            case Type.LONG:
                return boxed instanceof Number n ? (Object) n.longValue() : boxed;
            case Type.FLOAT:
                return boxed instanceof Number n ? (Object) n.floatValue() : boxed;
            case Type.DOUBLE:
                return boxed instanceof Number n ? (Object) n.doubleValue() : boxed;
            default:
                return boxed;
        }
    }

    /** The reverse of {@link #unbox}: boxes an interpreter value as reflection would return it. */
    public static Object box(Object value, Type type) {
        if (!(value instanceof Integer i)) {
            return type.getSort() == Type.VOID ? null : value;
        }
        return switch (type.getSort()) {
            case Type.BOOLEAN -> i != 0;
            case Type.CHAR -> (char) i.intValue();
            case Type.BYTE -> (byte) i.intValue();
            case Type.SHORT -> (short) i.intValue();
            default -> value;
        };
    }

    /** The JVM zero value for a type; null for references and void. */
    public static Object zero(Type type) {
        return type.getSort() == Type.VOID ? null : GuestClass.defaultValue(type.getDescriptor());
    }

    /** True for values that take two operand-stack slots in the class-file model. */
    static boolean isWide(Object value) {
        return value instanceof Long || value instanceof Double;
    }

    /**
     * Short, safe rendering of any value for logs and reports.
     *
     * <p>It must never call {@code toString()} on a guest object, because that would run guest
     * code as a side effect of logging.
     */
    public static String describe(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof String s) {
            return '"' + truncate(s, 200) + '"';
        }
        if (PLAIN_NUMBERS.contains(value.getClass()) || value instanceof Boolean || value instanceof Character) {
            // By exact class: Number is open to subclasses, and a sample's own would run here.
            return value.toString();
        }
        if (value instanceof PlainObject plain) {
            return plain.identityString();
        }
        if (value instanceof PhantomObject phantom) {
            return phantom.describe();
        }
        if (value instanceof GuestInstance guest) {
            return guest.javabyte$state().type.dottedName() + '@'
                    + Integer.toHexString(System.identityHashCode(value));
        }
        if (value instanceof byte[] bytes) {
            // 64 bytes: room for a 256-bit key with its IV, or a SHA-512 digest, uncut.
            return "byte[" + bytes.length + "]{" + HexFormat.of().formatHex(bytes, 0, Math.min(bytes.length, 64))
                    + (bytes.length > 64 ? "..." : "") + '}';
        }
        if (value instanceof char[] chars) {
            return "char[" + chars.length + "]\"" + truncate(new String(chars), 80) + '"';
        }
        if (value.getClass().isArray()) {
            return value.getClass().getComponentType().getSimpleName() + '[' + Array.getLength(value) + ']';
        }
        if (value instanceof GuestClass || value instanceof Class<?> || value instanceof PendingInstance) {
            return value.toString();
        }
        return value.getClass().getName() + '@' + Integer.toHexString(System.identityHashCode(value));
    }

    /**
     * The arguments of a call that was not carried out, for its event: what the sample asked
     * for is the finding (the address it wanted opened, the text it put on the clipboard), and
     * the call itself returns nothing that would show it.
     *
     * <p>Like {@link #describe}, this never runs guest code. Text and the few JDK value types
     * whose {@code toString()} only formats what they hold are shown in full up to
     * {@code max} characters; everything else by its class.
     *
     * @return null when there are no arguments
     */
    public static String describeArguments(Object[] args, int max) {
        if (args == null || args.length == 0) {
            return null;
        }
        StringBuilder text = new StringBuilder();
        for (Object arg : args) {
            text.append(text.length() == 0 ? "" : ", ").append(describeArgument(arg, max));
        }
        return truncate(text.toString(), max);
    }

    private static String describeArgument(Object value, int max) {
        if (value instanceof String s) {
            return '"' + truncate(s, max) + '"';
        }
        if (value instanceof StringBuilder || value instanceof StringBuffer
                || value instanceof java.net.URI || value instanceof java.net.URL
                || value instanceof dev.javabyte.env.SimFile || value instanceof dev.javabyte.env.SimPath) {
            // Final JDK classes and the emulator's own: no sample code behind toString().
            return truncate(value.toString(), max);
        }
        if (value instanceof Enum<?> constant) {
            return constant.name();
        }
        if (value instanceof byte[] bytes) {
            return "byte[" + bytes.length + "]{" + preview(bytes, Math.min(max, 256)) + '}';
        }
        if (value instanceof char[] chars) {
            return "char[" + chars.length + "]\"" + truncate(new String(chars), max) + '"';
        }
        String network = describeNetworkValue(value, max);
        return network != null ? network : describe(value);
    }

    /**
     * Where a refused network call was to go and what it was to carry: addresses, socket
     * addresses, datagrams and byte buffers, or null for anything else. Only objects of the
     * JDK's own final classes are read, and only through accessors that return what the object
     * holds: never a name lookup ({@code getHostName}), never code of the sample.
     */
    private static String describeNetworkValue(Object value, int max) {
        if (value instanceof java.net.InetAddress address
                && (value.getClass() == java.net.Inet4Address.class || value.getClass() == java.net.Inet6Address.class)) {
            String name = dev.javabyte.env.NetworkSimulator.nameOf(address);
            String literal = address.getHostAddress();
            return truncate(name.equals(literal) ? literal : name + '/' + literal, max);
        }
        if (value != null && value.getClass() == java.net.InetSocketAddress.class) {
            java.net.InetSocketAddress socket = (java.net.InetSocketAddress) value;
            return truncate(socket.getHostString() + ':' + socket.getPort(), max);
        }
        if (value instanceof java.net.DatagramPacket packet) {
            byte[] data = packet.getData();
            int offset = Math.min(packet.getOffset(), data.length);
            int length = Math.min(packet.getLength(), data.length - offset);
            java.net.InetAddress to = packet.getAddress();
            return "DatagramPacket{" + (to == null ? "" : "to " + describeNetworkValue(to, max) + ':' + packet.getPort() + ", ")
                    + describeArgument(java.util.Arrays.copyOfRange(data, offset, offset + length), max) + '}';
        }
        if (value instanceof java.nio.ByteBuffer buffer) {
            // A copy through a duplicate: the buffer's own position is the sample's to move.
            java.nio.ByteBuffer view = buffer.duplicate();
            byte[] bytes = new byte[Math.min(view.remaining(), Math.min(max, 256))];
            view.get(bytes);
            String content = preview(bytes, bytes.length);
            return "ByteBuffer[" + buffer.remaining() + "]{" + content + (buffer.remaining() > bytes.length ? "..." : "") + '}';
        }
        return null;
    }

    /** The JDK's number classes whose {@code toString()} is known to be the JDK's own. */
    private static final java.util.Set<Class<?>> PLAIN_NUMBERS = java.util.Set.of(Integer.class, Long.class, Short.class,
            Byte.class, Float.class, Double.class, java.math.BigInteger.class, java.math.BigDecimal.class,
            java.util.concurrent.atomic.AtomicInteger.class, java.util.concurrent.atomic.AtomicLong.class);

    public static String truncate(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max) + "...(" + text.length() + " chars)";
    }

    /**
     * Renders the start of some bytes for a report.
     *
     * <p>Plain text is shown as text. Data that is mostly text with a few binary bytes, such as
     * a length-prefixed protocol frame, is shown as text with {@code \xNN} escapes, because the
     * readable parts are what an analyst is looking for. Anything else is shown as hex.
     */
    public static String preview(byte[] data, int max) {
        int length = Math.min(data.length, max);
        int printable = 0;
        for (int i = 0; i < length; i++) {
            if (isPrintable(data[i] & 0xFF)) {
                printable++;
            }
        }
        String body;
        if (printable == length) {
            body = new String(data, 0, length, StandardCharsets.US_ASCII);
        } else if (printable * 2 >= length) {
            StringBuilder escaped = new StringBuilder();
            for (int i = 0; i < length; i++) {
                int b = data[i] & 0xFF;
                escaped.append(isPrintable(b) && b != '\\' ? String.valueOf((char) b) : String.format("\\x%02x", b));
            }
            body = escaped.toString();
        } else {
            body = "hex:" + HexFormat.of().formatHex(data, 0, length);
        }
        return data.length > max ? body + "...(" + data.length + " bytes)" : body;
    }

    private static boolean isPrintable(int b) {
        return b == '\n' || b == '\r' || b == '\t' || (b >= 0x20 && b < 0x7F);
    }
}
