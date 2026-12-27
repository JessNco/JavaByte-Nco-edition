package dev.javabyte.model;

import org.objectweb.asm.tree.FieldNode;

/**
 * Stand-ins for the reflection objects of interpreted classes.
 *
 * <p>{@code java.lang.reflect.Method} and friends are final and cannot be created for classes the
 * host JVM never loaded, so these records take their place. The interpreter does not check
 * static types, which lets a mirror flow through guest code wherever the real type is declared;
 * the reflection stubs recognise mirrors by their runtime class.
 */
public final class Mirrors {

    private Mirrors() {}

    /** A method of an interpreted class, where guest code expects a {@code java.lang.reflect.Method}. */
    public record MethodMirror(GuestMethod method) {
        @Override
        public String toString() {
            return method.id;
        }
    }

    /** A constructor of an interpreted class, in place of a {@code java.lang.reflect.Constructor}. */
    public record ConstructorMirror(GuestMethod method) {
        @Override
        public String toString() {
            return method.id;
        }
    }

    /** A field of an interpreted class, in place of a {@code java.lang.reflect.Field}. */
    public record FieldMirror(GuestClass declaring, FieldNode field) {
        @Override
        public String toString() {
            return declaring.name + '.' + field.name;
        }
    }

    /**
     * A method type that names an interpreted class, in place of a {@code MethodType}. A real
     * one can only name classes the analysis JVM has loaded, so there the sample's classes
     * become {@code Object} and two overloads that differ in them look alike. This keeps the
     * exact descriptor for lookups and for what the sample reads back, and the erased real
     * type for JDK code, which is given that whenever it is handed one of these.
     *
     * @param text what {@code toString} gives, with the simple names of the classes
     */
    public record MethodTypeMirror(String descriptor, java.lang.invoke.MethodType erased, String text)
            implements dev.javabyte.host.StandIn {
        @Override
        public String standsFor() {
            return "java/lang/invoke/MethodType";
        }

        /** As {@code MethodType.toString}: {@code (A,int)String}. JDK code that prints the object calls this. */
        @Override
        public String toString() {
            return text;
        }
    }

    /** Stand-in for {@code MethodHandles.Lookup}; remembers which class asked for it. */
    public record LookupMirror(String lookupClass) {}
}
