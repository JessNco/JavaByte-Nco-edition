package dev.javabyte.guest;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * Method handle lookups among overloads that differ only in the sample's own classes, as an
 * obfuscator makes them (many methods called {@code a}), and lookups that must fail. Harmless,
 * and run on the real JVM too, so that the emulator's answers can be compared.
 */
public final class HandleOverloads {

    static class A {}

    static class B extends A {}

    interface I {}

    static class C implements I {}

    static String ov(A a) {
        return "ovA";
    }

    static String ov(B b) {
        return "ovB";
    }

    static String ov(I i) {
        return "ovI";
    }

    static String ov(Object o) {
        return "ovO";
    }

    static String a(C c, int n) {
        return "aC" + n;
    }

    static String a(B b, int n) {
        return "aB" + n;
    }

    String same(A a) {
        return "sameA";
    }

    String same(B b) {
        return "sameB";
    }

    HandleOverloads() {}

    HandleOverloads(B b) {
        System.out.println("built from B");
    }

    public static void main(String[] args) throws Throwable {
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        Class<?> here = HandleOverloads.class;
        MethodHandle handle = lookup.findStatic(here, "ov", MethodType.methodType(String.class, A.class));
        System.out.println("A " + (String) handle.invoke(new A()));
        handle = lookup.findStatic(here, "ov", MethodType.methodType(String.class, B.class));
        System.out.println("B " + (String) handle.invoke(new B()));
        handle = lookup.findStatic(here, "ov", MethodType.methodType(String.class, I.class));
        System.out.println("I " + (String) handle.invoke((I) new C()));
        handle = lookup.findStatic(here, "ov", MethodType.methodType(String.class, Object.class));
        System.out.println("Object " + (String) handle.invoke((Object) "x"));

        MethodType decrypted = MethodType.fromMethodDescriptorString(
                "(L" + here.getName().replace('.', '/') + "$B;I)Ljava/lang/String;", here.getClassLoader());
        System.out.println("descriptor " + (String) lookup.findStatic(here, "a", decrypted).invoke(new B(), 7));
        System.out.println("reads back " + decrypted.toMethodDescriptorString().endsWith("$B;I)Ljava/lang/String;")
                + " " + decrypted.parameterType(0).getSimpleName() + " " + decrypted.parameterCount() + " " + decrypted.returnType().getSimpleName());
        handle = lookup.findVirtual(here, "same", MethodType.methodType(String.class, B.class));
        System.out.println("virtual " + (String) handle.invoke(new HandleOverloads(), new B()));
        lookup.findConstructor(here, MethodType.methodType(void.class, B.class)).invoke(new B());

        System.out.println("no ov(C): " + fails(() -> lookup.findStatic(here, "ov", MethodType.methodType(String.class, C.class))));
        System.out.println("no such name: " + fails(() -> lookup.findStatic(here, "nosuch", MethodType.methodType(String.class))));
        System.out.println("no such virtual: " + fails(() -> lookup.findVirtual(here, "nosuch", MethodType.methodType(void.class))));
        System.out.println("no such constructor: " + fails(() -> lookup.findConstructor(here, MethodType.methodType(void.class, int.class))));
        System.out.println("no String.nosuch: " + fails(() -> lookup.findVirtual(String.class, "nosuch", MethodType.methodType(int.class))));
        System.out.println("inherited toString: " + (String) lookup.findVirtual(A.class, "hashCode", MethodType.methodType(int.class))
                .type().toMethodDescriptorString().replaceAll("\\(L.*;\\)", "(*)"));
        System.out.println("String.length: " + (int) lookup.findVirtual(String.class, "length", MethodType.methodType(int.class)).invoke("four"));

        // The idiom the lookups exist for: try the new name, fall back to the old one.
        MethodHandle found;
        try {
            found = lookup.findStatic(here, "renamed", MethodType.methodType(String.class, Object.class));
        } catch (NoSuchMethodException absent) {
            found = lookup.findStatic(here, "ov", MethodType.methodType(String.class, Object.class));
        }
        System.out.println("fallback " + (String) found.invoke((Object) "x"));

        MethodType ofA = MethodType.methodType(String.class, A.class);
        MethodType ofB = MethodType.methodType(String.class, B.class);
        System.out.println("types equal: " + ofA.equals(ofB) + " " + ofA.equals(MethodType.methodType(String.class, A.class))
                + " " + (ofA.hashCode() == MethodType.methodType(String.class, A.class).hashCode()));
        System.out.println("text " + ofA + " " + ofB.changeReturnType(void.class) + " " + ofA.appendParameterTypes(int.class, B.class)
                + " " + ofA.insertParameterTypes(0, C.class) + " " + ofA.dropParameterTypes(0, 1) + " " + ofB.changeParameterType(0, I.class)
                + " " + MethodType.methodType(void.class, ofB) + " " + ofA.parameterList().size() + " " + ofA.erase() + " " + ofA.generic());
        System.out.println("built up " + (String) lookup.findStatic(here, "a",
                MethodType.methodType(String.class).appendParameterTypes(C.class, int.class)).invoke(new C(), 3));
        System.out.println("as type " + (String) lookup.findStatic(here, "ov", ofB)
                .asType(MethodType.methodType(Object.class, B.class)).invoke(new B()));
    }

    interface Lookup {
        MethodHandle find() throws ReflectiveOperationException;
    }

    private static String fails(Lookup lookup) {
        try {
            lookup.find();
            return "found";
        } catch (ReflectiveOperationException expected) {
            return expected.getClass().getSimpleName();
        }
    }
}
