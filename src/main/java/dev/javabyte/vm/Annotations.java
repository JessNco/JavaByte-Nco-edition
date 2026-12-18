package dev.javabyte.vm;

import dev.javabyte.model.FieldRef;
import dev.javabyte.model.GuestAnnotation;
import dev.javabyte.model.GuestClass;
import dev.javabyte.model.GuestMethod;
import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;

/**
 * Run-time annotations on interpreted classes: {@code Class.getAnnotation},
 * {@code isAnnotationPresent} and {@code getAnnotations}, and the calls the sample then makes
 * on the annotation it gets.
 *
 * <p>Mods register their modules this way: a base class reads its subclass's annotation for
 * the module's name and key, and throws when it finds none. Only annotations the class file
 * keeps for run time ({@code RetentionPolicy.RUNTIME}, ASM's visible annotations) are seen, as
 * on a JVM. A class's annotation of a type marked {@code @Inherited} is found on its
 * subclasses too. Member values are made when the sample asks for them, so reading an
 * annotation initialises no class that a JVM would not.
 */
public final class Annotations {

    private static final String INHERITED = "Ljava/lang/annotation/Inherited;";

    private Annotations() {}

    /**
     * The annotation of type {@code type} on {@code cls}, or null.
     *
     * @param type         the class mirror the sample passed
     * @param declaredOnly true for {@code getDeclaredAnnotation}, which ignores inheritance
     */
    public static Object find(VirtualMachine vm, GuestClass cls, Object type, boolean declaredOnly) {
        AnnotationNode node = locate(cls, type, declaredOnly);
        if (node == null) {
            return null;
        }
        if (type instanceof GuestClass annotationType) {
            return new GuestAnnotation(annotationType, node);
        }
        // A JDK annotation type (@Deprecated, say) on a sample class: the JDK would build the
        // object from its own class, which the emulator does not do. Reported, not silent.
        return vm.router.gap("annotation " + Type.getType(node.desc).getClassName() + " on interpreted class "
                + cls.dottedName(), "()Ljava/lang/Object;");
    }

    /** {@code isAnnotationPresent}: true for any run-time annotation the class has, of any type. */
    public static boolean present(GuestClass cls, Object type) {
        return locate(cls, type, false) != null;
    }

    private static AnnotationNode locate(GuestClass cls, Object type, boolean declaredOnly) {
        String desc;
        boolean inherited;
        if (type instanceof GuestClass annotationType) {
            desc = 'L' + annotationType.name + ';';
            inherited = marked(annotationType, INHERITED);
        } else if (type instanceof Class<?> host && host.isAnnotation()) {
            desc = Type.getDescriptor(host);
            inherited = host.isAnnotationPresent(java.lang.annotation.Inherited.class);
        } else {
            return null;
        }
        inherited &= !declaredOnly;
        for (GuestClass current = cls; current != null; current = inherited ? current.superClass() : null) {
            if (current.node.visibleAnnotations != null) {
                for (AnnotationNode node : current.node.visibleAnnotations) {
                    if (node.desc.equals(desc)) {
                        return node;
                    }
                }
            }
        }
        return null;
    }

    /**
     * Every run-time annotation on {@code cls} whose type is interpreted, for
     * {@code getAnnotations} ({@code declaredOnly} false, adding inherited ones the class does
     * not itself have) and {@code getDeclaredAnnotations}.
     */
    public static Object[] all(VirtualMachine vm, GuestClass cls, boolean declaredOnly) {
        List<Object> found = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        for (GuestClass current = cls; current != null; current = declaredOnly ? null : current.superClass()) {
            if (current.node.visibleAnnotations == null) {
                continue;
            }
            for (AnnotationNode node : current.node.visibleAnnotations) {
                String typeName = Type.getType(node.desc).getInternalName();
                GuestClass type = vm.classes.find(typeName);
                if (type == null) {
                    // A JVM leaves out an annotation whose type it cannot load, as here. One of
                    // the JDK's own types it would include; that is a gap.
                    if (current == cls && vm.host.findClass(typeName) != null) {
                        vm.router.gap("annotation " + typeName.replace('/', '.') + " on interpreted class "
                                + cls.dottedName(), "()V");
                    }
                    continue;
                }
                boolean applies = current == cls || marked(type, INHERITED);
                if (applies && !seen.contains(node.desc)) {
                    seen.add(node.desc);
                    found.add(new GuestAnnotation(type, node));
                }
            }
        }
        return found.isEmpty() ? new java.lang.annotation.Annotation[0] : found.toArray();
    }

    /** A call the sample makes on one of its annotations. */
    static Object call(VirtualMachine vm, GuestAnnotation annotation, String name, String desc, Object[] args) {
        if (desc.startsWith("()")) {
            if (name.equals("annotationType")) {
                return annotation.type();
            }
            if (name.equals("toString")) {
                return describe(annotation);
            }
            GuestMethod member = annotation.type().declared(name, desc);
            if (member != null) {
                return value(vm, memberValue(annotation, member), member.returnType);
            }
        }
        if (name.equals("hashCode") && desc.equals("()I")) {
            return System.identityHashCode(annotation);
        }
        if (name.equals("equals") && desc.equals("(Ljava/lang/Object;)Z")) {
            return annotation == args[0] ? 1 : 0;
        }
        return vm.router.hostCall("java/lang/Object", name, desc, annotation, args, false);
    }

    /** The value written for a member, or the annotation type's default for it. */
    private static Object memberValue(GuestAnnotation annotation, GuestMethod member) {
        List<Object> values = annotation.node().values;
        if (values != null) {
            for (int i = 0; i + 1 < values.size(); i += 2) {
                if (member.name.equals(values.get(i))) {
                    return values.get(i + 1);
                }
            }
        }
        return member.node.annotationDefault;
    }

    /**
     * An annotation value in interpreter form. ASM gives primitives and strings boxed, a class
     * as a {@code Type}, an enum constant as {descriptor, name}, a nested annotation as an
     * {@code AnnotationNode} and an array as a list.
     */
    private static Object value(VirtualMachine vm, Object raw, Type type) {
        if (raw == null) {
            // A member with neither a value nor a default; a JVM throws
            // IncompleteAnnotationException. Reported rather than imitated.
            return vm.router.gap("annotation member without a value", "()" + type.getDescriptor());
        }
        if (type.getSort() == Type.ARRAY) {
            List<?> items = raw instanceof List<?> list ? list : List.of(raw);
            Type element = type.getElementType();
            if (element.getSort() != Type.OBJECT) {
                Object array = Array.newInstance(vm.types.primitiveClass(element), items.size());
                for (int i = 0; i < items.size(); i++) {
                    Array.set(array, i, items.get(i));
                }
                return array;
            }
            Object[] array = (Object[]) Arrays.newReference(vm, element.getInternalName(), items.size());
            for (int i = 0; i < items.size(); i++) {
                array[i] = value(vm, items.get(i), element);
            }
            return array;
        }
        if (raw instanceof Type literal) {
            return vm.indy.loadConstant(null, literal);
        }
        if (raw instanceof String[] constant && constant.length == 2) {
            return enumConstant(vm, Type.getType(constant[0]).getInternalName(), constant[1], constant[0]);
        }
        if (raw instanceof AnnotationNode nested) {
            GuestClass nestedType = vm.classes.find(Type.getType(nested.desc).getInternalName());
            return nestedType == null ? null : new GuestAnnotation(nestedType, nested);
        }
        return Values.unbox(raw, type);
    }

    /** An enum constant, read as the {@code getstatic} for it would read it. */
    private static Object enumConstant(VirtualMachine vm, String owner, String name, String desc) {
        GuestClass guest = vm.classes.find(owner);
        if (guest != null) {
            FieldRef field = guest.resolveField(name, desc);
            return field == null ? null : vm.fields.getStatic(field);
        }
        return vm.fields.getHostStatic(owner, name, desc);
    }

    private static boolean marked(GuestClass type, String annotationDesc) {
        if (type == null || type.node.visibleAnnotations == null) {
            return false;
        }
        for (AnnotationNode node : type.node.visibleAnnotations) {
            if (node.desc.equals(annotationDesc)) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@code toString} as the JDK writes it, {@code @pkg.Name(member=value, ...)}, from the
     * class file alone, so that no sample code runs to describe a value.
     */
    private static String describe(GuestAnnotation annotation) {
        StringBuilder text = new StringBuilder("@").append(annotation.type().dottedName()).append('(');
        boolean first = true;
        for (org.objectweb.asm.tree.MethodNode method : annotation.type().node.methods) {
            GuestMethod member = annotation.type().declared(method.name, method.desc);
            if (member == null || member.isStatic || !method.desc.startsWith("()")) {
                continue;
            }
            text.append(first ? "" : ", ").append(method.name).append('=').append(literal(memberValue(annotation, member)));
            first = false;
        }
        return text.append(')').toString();
    }

    private static String literal(Object raw) {
        if (raw instanceof String text) {
            return '"' + text.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
        }
        if (raw instanceof Character c) {
            return "'" + c + "'";
        }
        if (raw instanceof Long l) {
            return l + "L";
        }
        if (raw instanceof Float f) {
            return f + "f";
        }
        if (raw instanceof Type literal) {
            return literal.getClassName() + ".class";
        }
        if (raw instanceof String[] constant && constant.length == 2) {
            return constant[1];
        }
        if (raw instanceof AnnotationNode nested) {
            return "@" + Type.getType(nested.desc).getClassName() + "(...)";
        }
        if (raw instanceof List<?> items) {
            StringBuilder text = new StringBuilder("{");
            for (int i = 0; i < items.size(); i++) {
                text.append(i == 0 ? "" : ", ").append(literal(items.get(i)));
            }
            return text.append('}').toString();
        }
        return String.valueOf(raw);
    }
}
