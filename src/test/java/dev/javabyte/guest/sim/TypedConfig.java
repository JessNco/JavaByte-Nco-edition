package dev.javabyte.guest.sim;

import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.net.Socket;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Simulated sample that reads its settings the way programs with a bundled JSON library do:
 * it states the type it wants with an anonymous subclass ({@code new TypeRef<List<Server>>() {}})
 * and a small binder builds the objects by reading generic types through reflection, as Gson's
 * {@code TypeToken} and Jackson's {@code TypeReference} do. Without generic signatures the
 * first cast to {@code ParameterizedType} fails and the server list is never read.
 */
public final class TypedConfig {

    /** Captures {@code T} from the generic superclass of an anonymous subclass. */
    abstract static class TypeRef<T> {
        final Type type;

        TypeRef() {
            this.type = ((ParameterizedType) getClass().getGenericSuperclass()).getActualTypeArguments()[0];
        }
    }

    static class Server {
        String host;
        List<Integer> ports;
        Map<String, ? extends CharSequence> labels;
    }

    static class Box<T extends Comparable<T>> {
        T value;
    }

    public static void main(String[] args) throws Exception {
        Type wanted = new TypeRef<List<Server>>() { }.type;
        System.out.println("wanted " + wanted);
        List<Server> servers = cast(bind(wanted, "host=typed.config.test,ports=8443|9001;host=backup.config.test,ports=443"));
        System.out.println("servers " + servers.size() + " " + servers.get(1).host + " " + servers.get(0).ports);

        Field labels = Server.class.getDeclaredField("labels");
        WildcardType wildcard = (WildcardType) ((ParameterizedType) labels.getGenericType()).getActualTypeArguments()[1];
        TypeVariable<?> variable = Box.class.getTypeParameters()[0];
        System.out.println("labels " + labels.getGenericType() + " " + wildcard.getUpperBounds()[0]
                + " " + variable + " " + variable.getBounds()[0] + " " + (variable.getGenericDeclaration() == Box.class)
                + " " + Box.class.getDeclaredField("value").getGenericType().equals(variable));
        // A cache keyed by type, as binders keep: two readings of one type are one key.
        Map<Type, String> seen = new LinkedHashMap<>();
        seen.put(new TypeRef<List<Server>>() { }.type, "first");
        seen.put(wanted, "second");
        System.out.println("cache " + seen.size() + " " + seen.get(wanted));

        Server first = servers.get(0);
        try (Socket socket = new Socket(first.host, first.ports.get(0))) {
            socket.getOutputStream().write("READY".getBytes("US-ASCII"));
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T cast(Object value) {
        return (T) value;
    }

    /** Builds a value of the given type from text: a list by its element type, an object field by field. */
    private static Object bind(Type type, String text) throws Exception {
        if (type instanceof ParameterizedType) {
            ParameterizedType generic = (ParameterizedType) type;
            if (generic.getRawType() == List.class) {
                List<Object> list = new ArrayList<>();
                boolean objects = generic.getActualTypeArguments()[0] == Server.class;
                for (String part : text.split(objects ? ";" : "\\|")) {
                    list.add(bind(generic.getActualTypeArguments()[0], part));
                }
                return list;
            }
            throw new IllegalArgumentException("cannot bind " + type);
        }
        Class<?> cls = (Class<?>) type;
        if (cls == Integer.class) {
            return Integer.valueOf(text);
        }
        if (cls == String.class) {
            return text;
        }
        Object made = cls.getDeclaredConstructor().newInstance();
        for (String pair : text.split(",")) {
            String[] keyValue = pair.split("=", 2);
            Field field = cls.getDeclaredField(keyValue[0]);
            field.set(made, bind(field.getGenericType(), keyValue[1]));
        }
        return made;
    }
}
