package dev.javabyte.guest;

import java.lang.annotation.Annotation;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Run-time annotations on the sample's own classes, read the way client mods register their
 * modules: a base class reads its subclass's annotation for the module's name and settings and
 * throws when there is none. Harmless, so it also runs on the real JVM and the two outputs are
 * compared.
 */
public final class Annotated {

    enum Category { COMBAT, RENDER }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE)
    @Inherited
    @interface ModuleInfo {
        String name();

        int key() default 0;

        Category category() default Category.COMBAT;

        Class<?> owner() default Object.class;

        String[] aliases() default {};

        long[] numbers() default {1L, 2L};

        char letter() default 'x';

        boolean enabled() default true;

        double weight() default 1.5;

        Nested nested() default @Nested(level = 3);
    }

    @Retention(RetentionPolicy.RUNTIME)
    @interface Nested {
        int level();
    }

    /** Kept in the class file only, so never visible at run time. */
    @Retention(RetentionPolicy.CLASS)
    @interface Compiled {}

    /** Visible at run time but not inherited. */
    @Retention(RetentionPolicy.RUNTIME)
    @interface Marker {}

    abstract static class Module {
        final String name;
        final Category category;

        Module() {
            ModuleInfo info = getClass().getAnnotation(ModuleInfo.class);
            if (info == null) {
                throw new RuntimeException("Error " + getClass().getSimpleName());
            }
            name = info.name();
            category = info.category();
        }
    }

    @ModuleInfo(name = "TargetESP", key = 71, category = Category.RENDER, owner = String.class, aliases = {"esp", "glow"},
            numbers = {7L}, letter = 'e', enabled = false, weight = 0.25, nested = @Nested(level = 9))
    @Compiled
    @Marker
    static final class TargetEsp extends Module {}

    @ModuleInfo(name = "Speed")
    static class Speed extends Module {}

    static final class FasterSpeed extends Speed {}

    @Marker
    static class Marked {}

    static final class MarkedChild extends Marked {}

    static final class Unregistered extends Module {}

    public static void main(String[] args) {
        TargetEsp esp = new TargetEsp();
        System.out.println(esp.name + " " + esp.category);
        ModuleInfo info = TargetEsp.class.getAnnotation(ModuleInfo.class);
        System.out.println(info.key() + " " + info.owner().getName() + " " + String.join(",", info.aliases()) + " "
                + info.numbers().length + ":" + info.numbers()[0] + " " + info.letter() + " " + info.enabled() + " "
                + info.weight() + " " + info.nested().level());
        System.out.println(info.annotationType().getSimpleName() + " " + (info instanceof Annotation)
                + " " + (info.nested() instanceof Nested));
        ModuleInfo speed = Speed.class.getAnnotation(ModuleInfo.class);
        System.out.println(speed.name() + " defaults: " + speed.key() + " " + speed.category() + " "
                + speed.owner().getSimpleName() + " " + speed.aliases().length + " " + speed.numbers()[1] + " "
                + speed.letter() + " " + speed.enabled() + " " + speed.weight() + " " + speed.nested().level());
        System.out.println("inherited: " + new FasterSpeed().name + " " + FasterSpeed.class.isAnnotationPresent(ModuleInfo.class)
                + " declared: " + (FasterSpeed.class.getDeclaredAnnotation(ModuleInfo.class) != null));
        System.out.println("marker: " + Marked.class.isAnnotationPresent(Marker.class) + " "
                + MarkedChild.class.isAnnotationPresent(Marker.class));
        System.out.println("class retention: " + TargetEsp.class.isAnnotationPresent(Compiled.class));
        System.out.println("counts: " + TargetEsp.class.getAnnotations().length + " " + FasterSpeed.class.getAnnotations().length
                + " " + FasterSpeed.class.getDeclaredAnnotations().length + " " + Annotated.class.getAnnotations().length);
        try {
            new Unregistered();
            System.out.println("unregistered module built");
        } catch (RuntimeException missing) {
            System.out.println(missing.getMessage());
        }
    }
}
