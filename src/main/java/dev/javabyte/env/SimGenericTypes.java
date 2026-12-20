package dev.javabyte.env;

import dev.javabyte.model.GuestClass;
import dev.javabyte.model.GuestMethod;
import dev.javabyte.model.Mirrors;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.GenericDeclaration;
import java.lang.reflect.GenericSignatureFormatError;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.StringJoiner;

/**
 * The generic types of interpreted classes: what {@code getGenericSuperclass},
 * {@code getGenericType}, {@code getTypeParameters} and their relatives answer.
 *
 * <p>A class file keeps generics in {@code Signature} attributes, which only reflection reads.
 * The JDK's own reader works on real classes, so the attributes of the sample's classes are
 * parsed here and answered with objects that implement the real {@code java.lang.reflect}
 * interfaces. That matters because the usual reader is a library the sample bundles (Gson's
 * {@code TypeToken}, Jackson's {@code TypeReference}), which casts to those interfaces and
 * compares, hashes and prints what it gets. Text, equality and hash codes therefore follow the
 * JDK's own implementations, and one of these types equals a JDK-made one of the same shape.
 *
 * <p>A class inside a signature is its class object: a real {@code Class} for a JDK class, a
 * {@link GuestClass} for one of the sample's. One instance serves a run.
 */
public final class SimGenericTypes {

    /** What the parser needs from the rest of the emulator. */
    public interface Classes {

        /** The class object for an internal name, or for the descriptor of an array or primitive type. Never null. */
        Type named(String internalNameOrDescriptor);

        /** The class a member class is declared in, or null; the JDK gives it as a parameterized type's owner. */
        Type declaringClass(Type cls);

        /** The binary name of a class object, as {@code Class.getName()} gives it. */
        String nameOf(Type cls);

        /** The simple name of a class object, as {@code Class.getSimpleName()} gives it. */
        String simpleNameOf(Type cls);

        /** The declaration that encloses a class and whose type variables it can name, or null: its outer class or method. */
        Object enclosing(GuestClass cls);
    }

    private final Classes classes;
    /** Type parameters by what declares them: a {@link GuestClass} or a {@link GuestMethod}. */
    private final Map<Object, Variable[]> parameters = new IdentityHashMap<>();

    public SimGenericTypes(Classes classes) {
        this.classes = classes;
    }

    // ------------------------------------------------------------------ what reflection asks

    /** A class's type parameters; none without a signature. */
    public TypeVariable<?>[] typeParameters(GuestClass cls) {
        return variablesOf(cls).clone();
    }

    /** A method's or constructor's type parameters; none without a signature. */
    public TypeVariable<?>[] typeParameters(GuestMethod method) {
        return variablesOf(method).clone();
    }

    /** The generic superclass, or null if the class file states none (the caller then answers with the plain class). */
    public Type superclass(GuestClass cls) {
        if (cls.node.signature == null) {
            return null;
        }
        Parser parser = new Parser(cls.node.signature, cls);
        parser.skipFormalParameters();
        return parser.fieldType();
    }

    /** The generic interfaces in declaration order, or null if the class file states none. */
    public Type[] interfaces(GuestClass cls) {
        if (cls.node.signature == null) {
            return null;
        }
        Parser parser = new Parser(cls.node.signature, cls);
        parser.skipFormalParameters();
        parser.fieldType();
        List<Type> found = new ArrayList<>();
        while (!parser.atEnd()) {
            found.add(parser.fieldType());
        }
        return found.toArray(Type[]::new);
    }

    /** A field's generic type, or null without a signature. */
    public Type fieldType(GuestClass declaring, String signature) {
        return signature == null ? null : new Parser(signature, declaring).fieldType();
    }

    /**
     * The generic parts of a method or constructor.
     *
     * @param parameters the parameter types the signature lists; the compiler leaves out the
     *                   ones it adds itself (an inner class's outer instance), so there can be
     *                   fewer than the method takes
     * @param result     the return type
     * @param thrown     the exception types the signature lists; empty when none is generic
     */
    public record MethodTypes(Type[] parameters, Type result, Type[] thrown) {}

    /** A method's or constructor's generic signature, or null without one. */
    public MethodTypes methodTypes(GuestMethod method) {
        if (method.node.signature == null) {
            return null;
        }
        Parser parser = new Parser(method.node.signature, method);
        parser.skipFormalParameters();
        parser.expect('(');
        List<Type> taken = new ArrayList<>();
        while (parser.peek() != ')') {
            taken.add(parser.anyType());
        }
        parser.expect(')');
        Type result = parser.anyType();
        List<Type> thrown = new ArrayList<>();
        while (!parser.atEnd()) {
            parser.expect('^');
            thrown.add(parser.fieldType());
        }
        return new MethodTypes(taken.toArray(Type[]::new), result, thrown.toArray(Type[]::new));
    }

    /**
     * What {@code TypeVariable.getGenericDeclaration()} gives for one of these variables, in the
     * form guest code holds it: the class object, or the mirror of the method or constructor.
     */
    public static Object declarationOf(Object variable) {
        if (!(variable instanceof Variable made)) {
            return null;
        }
        if (made.declaration instanceof GuestMethod method) {
            return method.name.equals("<init>") ? new Mirrors.ConstructorMirror(method) : new Mirrors.MethodMirror(method);
        }
        return made.declaration;
    }

    /** True for a type variable made here, whose declaration {@link #declarationOf} answers. */
    public static boolean isVariable(Object value) {
        return value instanceof Variable;
    }

    // ------------------------------------------------------------------ type parameters and scope

    private Variable[] variablesOf(Object declaration) {
        Variable[] known = parameters.get(declaration);
        if (known == null) {
            String signature = declaration instanceof GuestClass cls ? cls.node.signature : ((GuestMethod) declaration).node.signature;
            known = signature == null ? new Variable[0] : new Parser(signature, declaration).formalParameters();
            parameters.put(declaration, known);
        }
        return known;
    }

    /** The variable a name means at a declaration: its own, else one of an enclosing declaration's. */
    private Type variable(String name, Object declaration) {
        // A chain of enclosing declarations is as deep as the source nests; the bound guards
        // against a class file that names itself as its own outer class.
        Object current = declaration;
        for (int depth = 0; current != null && depth < 64; depth++) {
            for (Variable candidate : variablesOf(current)) {
                if (candidate.name.equals(name)) {
                    return candidate;
                }
            }
            current = current instanceof GuestMethod method ? method.owner : classes.enclosing((GuestClass) current);
        }
        // The JDK throws for a variable nothing declares; so does this.
        throw new TypeNotPresentException(name, null);
    }

    // ------------------------------------------------------------------ signature parser

    /** A recursive-descent parser for the signature grammar of the class file format (JVMS 4.7.9.1). */
    private final class Parser {
        private final String text;
        private final Object declaration;
        private int at;

        Parser(String text, Object declaration) {
            this.text = text;
            this.declaration = declaration;
        }

        boolean atEnd() {
            return at >= text.length();
        }

        char peek() {
            if (atEnd()) {
                throw malformed();
            }
            return text.charAt(at);
        }

        void expect(char c) {
            if (peek() != c) {
                throw malformed();
            }
            at++;
        }

        GenericSignatureFormatError malformed() {
            return new GenericSignatureFormatError("Signature Parse error: unexpected input at " + at + " in " + text);
        }

        private String identifier(String stops) {
            int start = at;
            while (!atEnd() && stops.indexOf(text.charAt(at)) < 0) {
                at++;
            }
            if (at == start) {
                throw malformed();
            }
            return text.substring(start, at);
        }

        /** {@code <T:bound:bound...>}: the variables, with their bounds left unparsed until asked for. */
        Variable[] formalParameters() {
            if (atEnd() || text.charAt(at) != '<') {
                return new Variable[0];
            }
            at++;
            List<Variable> found = new ArrayList<>();
            while (peek() != '>') {
                String name = identifier(":");
                List<String> bounds = new ArrayList<>();
                while (!atEnd() && text.charAt(at) == ':') {
                    at++;
                    // An empty class bound, "T::Ljava/lang/Comparable;", means only interfaces bound it.
                    if (peek() != ':') {
                        int start = at;
                        skipFieldType();
                        bounds.add(text.substring(start, at));
                    }
                }
                found.add(new Variable(SimGenericTypes.this, declaration, name, bounds));
            }
            at++;
            return found.toArray(Variable[]::new);
        }

        void skipFormalParameters() {
            if (!atEnd() && text.charAt(at) == '<') {
                at++;
                while (peek() != '>') {
                    identifier(":");
                    while (!atEnd() && text.charAt(at) == ':') {
                        at++;
                        if (peek() != ':') {
                            skipFieldType();
                        }
                    }
                }
                at++;
            }
        }

        /** Moves past one field type without making anything of it. */
        private void skipFieldType() {
            switch (peek()) {
                case 'T':
                    identifier(";");
                    expect(';');
                    break;
                case '[':
                    at++;
                    if ("BCDFIJSZ".indexOf(peek()) >= 0) {
                        at++;
                    } else {
                        skipFieldType();
                    }
                    break;
                case 'L': {
                    int depth = 0;
                    for (;; at++) {
                        char c = peek();
                        if (c == '<') {
                            depth++;
                        } else if (c == '>') {
                            depth--;
                        } else if (c == ';' && depth == 0) {
                            at++;
                            return;
                        }
                    }
                }
                default:
                    throw malformed();
            }
        }

        /** A field type, a primitive type or {@code V}. */
        Type anyType() {
            char c = peek();
            if ("BCDFIJSZV".indexOf(c) >= 0) {
                at++;
                return classes.named(String.valueOf(c));
            }
            return fieldType();
        }

        /** A class type, an array type or a type variable. */
        Type fieldType() {
            switch (peek()) {
                case 'T': {
                    at++;
                    String name = identifier(";");
                    expect(';');
                    return variable(name, declaration);
                }
                case '[': {
                    int start = at;
                    at++;
                    Type component = anyType();
                    // An array of plain classes is itself a class; only one whose component is
                    // generic needs a type of its own. An array of a class of the sample's has
                    // no class object that knows its element type, so it too is given as an
                    // array type around its component, which keeps the element class.
                    return component instanceof Class<?>
                            ? classes.named(text.substring(start, at))
                            : new ArrayOf(component);
                }
                case 'L':
                    return classType();
                default:
                    throw malformed();
            }
        }

        /** {@code Lpkg/Outer<args>.Inner<args>;} */
        private Type classType() {
            expect('L');
            StringBuilder name = new StringBuilder(identifier("<.;"));
            Type current = null;
            boolean generic = false;
            while (true) {
                Type raw = classes.named(name.toString());
                Type[] arguments = null;
                if (peek() == '<') {
                    arguments = typeArguments();
                    generic = true;
                }
                // Once an outer class has arguments, each class inside it is a parameterized
                // type owned by it, with or without arguments of its own.
                current = generic
                        ? new Parameterized(classes, raw, arguments == null ? new Type[0] : arguments,
                                current != null ? current : classes.declaringClass(raw))
                        : raw;
                if (peek() == ';') {
                    at++;
                    return current;
                }
                expect('.');
                name.append('$').append(identifier("<.;"));
            }
        }

        private Type[] typeArguments() {
            expect('<');
            List<Type> arguments = new ArrayList<>();
            while (peek() != '>') {
                char c = peek();
                if (c == '*') {
                    at++;
                    arguments.add(new Wildcard(new Type[] {Object.class}, new Type[0]));
                } else if (c == '+') {
                    at++;
                    arguments.add(new Wildcard(new Type[] {fieldType()}, new Type[0]));
                } else if (c == '-') {
                    at++;
                    arguments.add(new Wildcard(new Type[] {Object.class}, new Type[] {fieldType()}));
                } else {
                    arguments.add(fieldType());
                }
            }
            at++;
            if (arguments.isEmpty()) {
                throw malformed();
            }
            return arguments.toArray(Type[]::new);
        }
    }

    // ------------------------------------------------------------------ the types

    /** {@code List<String>}; as {@code sun.reflect.generics.reflectiveObjects.ParameterizedTypeImpl}. */
    private static final class Parameterized implements ParameterizedType {
        private final Classes classes;
        private final Type raw;
        private final Type[] arguments;
        private final Type owner;

        Parameterized(Classes classes, Type raw, Type[] arguments, Type owner) {
            this.classes = classes;
            this.raw = raw;
            this.arguments = arguments;
            this.owner = owner;
        }

        @Override public Type[] getActualTypeArguments() { return arguments.clone(); }
        @Override public Type getRawType() { return raw; }
        @Override public Type getOwnerType() { return owner; }
        @Override public String getTypeName() { return toString(); }

        @Override
        public boolean equals(Object other) {
            return other instanceof ParameterizedType that
                    && (this == that || (Objects.equals(owner, that.getOwnerType()) && Objects.equals(raw, that.getRawType())
                            && Arrays.equals(arguments, that.getActualTypeArguments())));
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(arguments) ^ Objects.hashCode(owner) ^ Objects.hashCode(raw);
        }

        @Override
        public String toString() {
            StringBuilder text = new StringBuilder();
            if (owner == null) {
                text.append(classes.nameOf(raw));
            } else {
                text.append(owner.getTypeName()).append('$');
                // Inside a parameterized owner the JDK takes the owner's name off the front of
                // the nested class's; otherwise it uses the simple name.
                text.append(owner instanceof Parameterized outer
                        ? classes.nameOf(raw).replace(classes.nameOf(outer.raw) + "$", "")
                        : classes.simpleNameOf(raw));
            }
            StringJoiner joined = new StringJoiner(", ", "<", ">");
            joined.setEmptyValue("");
            for (Type argument : arguments) {
                joined.add(argument.getTypeName());
            }
            return text.append(joined).toString();
        }
    }

    /** {@code ? extends Number}; as the JDK's {@code WildcardTypeImpl}. */
    private static final class Wildcard implements WildcardType {
        private final Type[] upper;
        private final Type[] lower;

        Wildcard(Type[] upper, Type[] lower) {
            this.upper = upper;
            this.lower = lower;
        }

        @Override public Type[] getUpperBounds() { return upper.clone(); }
        @Override public Type[] getLowerBounds() { return lower.clone(); }
        @Override public String getTypeName() { return toString(); }

        @Override
        public boolean equals(Object other) {
            return other instanceof WildcardType that
                    && Arrays.equals(lower, that.getLowerBounds()) && Arrays.equals(upper, that.getUpperBounds());
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(lower) ^ Arrays.hashCode(upper);
        }

        @Override
        public String toString() {
            Type[] bounds = lower;
            String prefix = "? super ";
            if (lower.length == 0) {
                if (upper.length == 0 || upper[0] == Object.class) {
                    return "?";
                }
                bounds = upper;
                prefix = "? extends ";
            }
            StringJoiner joined = new StringJoiner(" & ", prefix, "");
            for (Type bound : bounds) {
                joined.add(bound.getTypeName());
            }
            return joined.toString();
        }
    }

    /** {@code T[]} or {@code List<String>[]}; as the JDK's {@code GenericArrayTypeImpl}. */
    private static final class ArrayOf implements GenericArrayType {
        private final Type component;

        ArrayOf(Type component) {
            this.component = component;
        }

        @Override public Type getGenericComponentType() { return component; }
        @Override public String getTypeName() { return toString(); }

        @Override
        public boolean equals(Object other) {
            return other instanceof GenericArrayType that && Objects.equals(component, that.getGenericComponentType());
        }

        @Override
        public int hashCode() {
            return Objects.hashCode(component);
        }

        @Override
        public String toString() {
            return component.getTypeName() + "[]";
        }
    }

    /**
     * A type variable; as the JDK's {@code TypeVariableImpl}. Its bounds are parsed when first
     * asked for, because a bound can name the variable itself ({@code T extends Comparable<T>}).
     */
    private static final class Variable implements TypeVariable<GenericDeclaration> {
        private final SimGenericTypes owner;
        /** The {@link GuestClass} or {@link GuestMethod} that declares the variable. */
        private final Object declaration;
        private final String name;
        private final List<String> boundSignatures;
        private Type[] bounds;

        Variable(SimGenericTypes owner, Object declaration, String name, List<String> boundSignatures) {
            this.owner = owner;
            this.declaration = declaration;
            this.name = name;
            this.boundSignatures = boundSignatures;
        }

        @Override
        public Type[] getBounds() {
            if (bounds == null) {
                Type[] parsed = new Type[boundSignatures.size()];
                for (int i = 0; i < parsed.length; i++) {
                    parsed[i] = owner.new Parser(boundSignatures.get(i), declaration).fieldType();
                }
                bounds = parsed.length == 0 ? new Type[] {Object.class} : parsed;
            }
            return bounds.clone();
        }

        /**
         * Not answered here: the declaration is a class or method of the sample, which is not a
         * real {@code GenericDeclaration}. Guest code gets it from {@link #declarationOf}
         * through a stub.
         */
        @Override
        public GenericDeclaration getGenericDeclaration() {
            throw new UnsupportedOperationException("the declaration of " + name + " is an interpreted class or method");
        }

        @Override public String getName() { return name; }
        @Override public String getTypeName() { return name; }
        @Override public AnnotatedType[] getAnnotatedBounds() { return new AnnotatedType[0]; }
        @Override public <T extends Annotation> T getAnnotation(Class<T> type) { return null; }
        @Override public Annotation[] getAnnotations() { return new Annotation[0]; }
        @Override public Annotation[] getDeclaredAnnotations() { return new Annotation[0]; }

        @Override
        public boolean equals(Object other) {
            return other instanceof Variable that && declaration == that.declaration && name.equals(that.name);
        }

        @Override
        public int hashCode() {
            // The same in every run, unlike an identity hash, since guest code can see it.
            String declared = declaration instanceof GuestClass cls ? cls.name : ((GuestMethod) declaration).id;
            return declared.hashCode() ^ name.hashCode();
        }

        @Override
        public String toString() {
            return name;
        }
    }
}
