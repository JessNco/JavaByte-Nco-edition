package dev.javabyte.guest;

import java.lang.annotation.Annotation;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.function.Supplier;

/**
 * What Kotlin's reflection library asks of the JVM to read a class's annotations, as Kotlin
 * mods do for every module they register: a {@link ClassValue} as a cache per class, where a
 * class is declared, and an annotation's members called through {@link Method#invoke}.
 * Harmless, so it also runs on the real JVM and the two outputs are compared.
 */
public final class ClassCaches {

    @Retention(RetentionPolicy.RUNTIME)
    @interface Info {
        String name();

        int[] keys() default {1, 2};
    }

    @Info(name = "module")
    static class Module {
        static final class Part {}
    }

    interface Greeter {
        String greet(String who);
    }

    sealed interface Shape permits Circle {}

    static final class Circle implements Shape {}

    /** Counts how often a value is computed; gives null for one class and fails for another. */
    static class Names extends ClassValue<String> {
        int computed;

        @Override
        protected String computeValue(Class<?> type) {
            computed++;
            if (type == int.class) {
                return null;
            }
            if (type == Runnable.class) {
                throw new IllegalStateException("no name");
            }
            return type.getSimpleName() + computed;
        }
    }

    /** Asks for the value it is computing: the inner call's value is stored first and wins. */
    static final class Nested extends ClassValue<String> {
        int depth;

        @Override
        protected String computeValue(Class<?> type) {
            int own = ++depth;
            if (own < 3) {
                get(type);
            }
            return "depth " + own;
        }
    }

    final Object fromConstructor;

    ClassCaches() {
        fromConstructor = new Object() {};
    }

    static final Object FROM_INITIALISER = new Object() {};

    static Object fromMethod(int unused) {
        class Local {
            final class Inside {}

            Object inside() {
                return new Inside();
            }
        }
        return unused == 0 ? new Local() : new Local().inside();
    }

    public static void main(String[] args) throws Exception {
        classValues();
        names();
        reflectiveCalls();
    }

    private static void classValues() {
        Names names = new Names();
        Names others = new Names();
        System.out.println(names.get(Module.class) + ' ' + names.get(String.class) + ' ' + names.get(Module.class));
        System.out.println(others.get(Module.class) + ' ' + names.computed + ' ' + others.computed);
        System.out.println(names.get(int.class) + ' ' + names.get(int.class) + ' ' + names.computed);
        for (int i = 0; i < 2; i++) {
            try {
                names.get(Runnable.class);
            } catch (IllegalStateException failed) {
                System.out.println(failed.getMessage() + ' ' + names.computed);
            }
        }
        names.remove(Module.class);
        names.remove(Thread.class);
        System.out.println(names.get(Module.class) + ' ' + names.get(String.class));
        System.out.println(new Nested().get(Module.class));
        try {
            names.get(null);
        } catch (NullPointerException expected) {
            System.out.println("null refused");
        }
        ClassValue<Object> anonymous = new ClassValue<>() {
            @Override
            protected Object computeValue(Class<?> type) {
                return new Object();
            }
        };
        System.out.println(anonymous.get(Module.class) == anonymous.get(Module.class));
    }

    private static void names() {
        Object[] samples = {new ClassCaches(), new Module(), new Module.Part(), new ClassCaches().fromConstructor,
            FROM_INITIALISER, fromMethod(0), fromMethod(1), new Circle()};
        for (Object sample : samples) {
            Class<?> type = sample.getClass();
            Method method = type.getEnclosingMethod();
            System.out.println(type.getName() + " | " + type.getCanonicalName() + " | " + (method == null ? null : method.getName())
                    + " | " + (type.getEnclosingConstructor() == null ? null : type.getEnclosingConstructor().getName()));
        }
        System.out.println(Shape.class.isSealed() + " " + Circle.class.isSealed() + " " + String.class.isSealed()
                + " " + String.class.getEnclosingConstructor());
    }

    private static void reflectiveCalls() throws Exception {
        Annotation info = Module.class.getAnnotations()[0];
        System.out.println(info.annotationType().getMethod("name").invoke(info));
        System.out.println(((int[]) info.annotationType().getDeclaredMethod("keys").invoke(info)).length);

        Method greet = Greeter.class.getMethod("greet", String.class);
        Greeter lambda = who -> "hello " + who;
        System.out.println(greet.invoke(lambda, "lambda"));
        Object proxy = Proxy.newProxyInstance(ClassCaches.class.getClassLoader(), new Class<?>[] {Greeter.class},
                (self, method, arguments) -> method.getName() + ' ' + arguments[0]);
        System.out.println(greet.invoke(proxy, "proxy"));
        Supplier<String> supplier = () -> "supplied";
        System.out.println(Supplier.class.getMethod("get").invoke(supplier));
    }
}
