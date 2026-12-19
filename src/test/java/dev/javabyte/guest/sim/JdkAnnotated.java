package dev.javabyte.guest.sim;

/**
 * A sample class carrying a JDK annotation ({@code @Deprecated}). Its presence is answered as
 * a JVM answers it; the annotation object is not built, and that is reported as a gap rather
 * than left as a silent null.
 */
public final class JdkAnnotated {

    @Deprecated
    static final class Old {}

    public static void main(String[] args) {
        System.out.println("present: " + Old.class.isAnnotationPresent(Deprecated.class));
        System.out.println("object: " + Old.class.getAnnotation(Deprecated.class));
        System.out.println("count: " + Old.class.getAnnotations().length);
    }
}
