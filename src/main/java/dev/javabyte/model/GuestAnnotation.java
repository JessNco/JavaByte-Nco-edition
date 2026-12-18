package dev.javabyte.model;

import org.objectweb.asm.tree.AnnotationNode;

/**
 * A run-time annotation on an interpreted class, as {@code getAnnotation} hands it to the
 * sample. Its type is the sample's own annotation interface, for which the JDK has no class, so
 * the interpreter answers its methods itself ({@link dev.javabyte.vm.Annotations}).
 *
 * @param type the annotation interface
 * @param node the annotation as written in the class file; members left out take the
 *             interface's defaults
 */
public record GuestAnnotation(GuestClass type, AnnotationNode node) {

    // Identity, as for GuestProxy: the emulator's own collections hold these and must not run
    // sample code to compare them. A real annotation compares its members.
    @Override
    public boolean equals(Object other) {
        return this == other;
    }

    @Override
    public int hashCode() {
        return System.identityHashCode(this);
    }

    @Override
    public String toString() {
        return "@" + type.dottedName();
    }
}
