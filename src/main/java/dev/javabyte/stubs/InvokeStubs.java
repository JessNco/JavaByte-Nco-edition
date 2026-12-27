package dev.javabyte.stubs;

import dev.javabyte.host.CallContext;
import dev.javabyte.host.StubRegistry;
import dev.javabyte.model.GuestClass;
import dev.javabyte.model.GuestMethod;
import dev.javabyte.model.Mirrors.ConstructorMirror;
import dev.javabyte.model.Mirrors.FieldMirror;
import dev.javabyte.model.Mirrors.LookupMirror;
import dev.javabyte.model.Mirrors.MethodMirror;
import dev.javabyte.model.Mirrors.MethodTypeMirror;
import dev.javabyte.vm.EmulationAbort;
import dev.javabyte.vm.GuestThrow;
import dev.javabyte.vm.VirtualMachine;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * {@code java.lang.invoke}: lookups, method handles and method types.
 *
 * <p>Guest code never receives a handle that points straight at a JDK method. Every lookup
 * produces a handle built by {@link dev.javabyte.vm.IndyLinker#handleFor}, whose invocation
 * re-enters the router. Combinators such as {@code bindTo} or {@code asType} run for real on
 * top of those, which is safe because the leaves are always the emulator's own.
 */
final class InvokeStubs {

    private InvokeStubs() {}

    /** Installs this class's stubs on the machine; called once per run from {@code BuiltinStubs}. */
    static void install(VirtualMachine vm) {
        StubRegistry stubs = vm.stubs;
        String handles = "java/lang/invoke/MethodHandles";
        stubs.on(handles, "lookup", ctx -> new LookupMirror(vm.currentMethod().owner.name));
        stubs.on(handles, "publicLookup", ctx -> new LookupMirror("java/lang/Object"));
        stubs.on(handles, "privateLookupIn", ctx -> new LookupMirror(vm.types.internalNameOf(ctx.arg(0))));
        stubs.onClass("java/lang/invoke/MethodHandles$Lookup", ctx -> lookupOperation(vm, ctx));

        // invoke and invokeExact are signature-polymorphic: the arguments arrive exactly as the
        // call site pushed them.
        stubs.on("java/lang/invoke/MethodHandle", "invoke", ctx -> vm.indy.invokeMethodHandle((MethodHandle) ctx.receiver, ctx.args, ctx.desc));
        stubs.on("java/lang/invoke/MethodHandle", "invokeExact", ctx -> vm.indy.invokeMethodHandle((MethodHandle) ctx.receiver, ctx.args, ctx.desc));
        stubs.on("java/lang/invoke/MethodHandle", "invokeWithArguments", ctx -> {
            Object[] boxed = ctx.arg(0) instanceof List<?> list ? list.toArray() : (Object[]) ctx.arg(0);
            try {
                return ((MethodHandle) ctx.receiver).invokeWithArguments(boxed);
            } catch (GuestThrow | EmulationAbort passThrough) {
                throw passThrough;
            } catch (Throwable thrown) {
                throw vm.raiseKeepingTrace(thrown);
            }
        });

        stubs.on("java/lang/invoke/MethodType", "methodType", ctx -> {
            StringBuilder descriptor = new StringBuilder("(");
            for (int i = 1; i < ctx.argCount(); i++) {
                Object arg = ctx.arg(i);
                if (arg instanceof MethodType || arg instanceof MethodTypeMirror) {
                    String other = descriptorOf(arg);
                    descriptor.append(other, 1, other.indexOf(')'));
                } else {
                    classes(arg).forEach(each -> descriptor.append(vm.types.descriptorOf(each)));
                }
            }
            return vm.indy.guestMethodType(descriptor.append(')').append(vm.types.descriptorOf(ctx.arg(0))).toString());
        });
        stubs.on("java/lang/invoke/MethodType", "fromMethodDescriptorString", ctx -> vm.indy.guestMethodType(ctx.stringArg(0)));
        stubs.onClass("java/lang/invoke/MethodType", ctx -> methodTypeOperation(vm, ctx));
    }

    /** The class mirrors in an argument that is one class, an array of them or a list of them. */
    private static List<Object> classes(Object arg) {
        if (arg instanceof Object[] many) {
            return List.of(many);
        }
        return arg instanceof List<?> list ? List.copyOf(list) : List.of(arg);
    }

    private static String descriptorOf(Object methodType) {
        return methodType instanceof MethodTypeMirror mirror ? mirror.descriptor() : ((MethodType) methodType).toMethodDescriptorString();
    }

    private static boolean namesGuestClass(Object arg) {
        if (arg instanceof GuestClass || arg instanceof MethodTypeMirror) {
            return true;
        }
        if (arg instanceof Object[] many) {
            for (Object each : many) {
                if (each instanceof GuestClass) {
                    return true;
                }
            }
        }
        return arg instanceof List<?> list && list.stream().anyMatch(GuestClass.class::isInstance);
    }

    /**
     * The members of {@code MethodType}, for a type that names one of the sample's classes or
     * is being given one. Such a type is a {@link MethodTypeMirror}; what it answers comes from
     * its exact descriptor. Every other call is the JDK's own.
     */
    private static Object methodTypeOperation(VirtualMachine vm, CallContext ctx) {
        boolean guestArgument = false;
        for (Object arg : ctx.args) {
            guestArgument |= namesGuestClass(arg);
        }
        if (ctx.receiver == null || !(ctx.receiver instanceof MethodTypeMirror) && !guestArgument) {
            return ctx.proceed();
        }
        String descriptor = descriptorOf(ctx.receiver);
        List<Type> parameters = new ArrayList<>(List.of(Type.getArgumentTypes(descriptor)));
        Type returns = Type.getReturnType(descriptor);
        try {
            switch (ctx.name) {
                case "parameterCount":
                    return parameters.size();
                case "parameterType":
                    return vm.types.typeMirror(parameters.get(ctx.intArg(0)));
                case "lastParameterType":
                    return parameters.isEmpty() ? void.class : vm.types.typeMirror(parameters.get(parameters.size() - 1));
                case "returnType":
                    return vm.types.typeMirror(returns);
                case "parameterList":
                    return parameters.stream().map(vm.types::typeMirror).toList();
                case "parameterArray":
                    return parameters.stream().map(vm.types::typeMirror).toArray();
                case "toMethodDescriptorString", "descriptorString":
                    return descriptor;
                case "toString":
                    return ctx.receiver.toString();
                case "hashCode":
                    return descriptor.hashCode();
                case "equals":
                    // Against a real type, which is how a handle states its own, the erased forms are compared.
                    return ctx.arg(0) instanceof MethodTypeMirror other && other.descriptor().equals(descriptor)
                            || ctx.arg(0) instanceof MethodType real && !(ctx.receiver instanceof MethodType)
                                    && real.equals(((MethodTypeMirror) ctx.receiver).erased()) ? 1 : 0;
                case "changeReturnType":
                    returns = Type.getType(vm.types.descriptorOf(ctx.arg(0)));
                    break;
                case "changeParameterType":
                    parameters.set(ctx.intArg(0), Type.getType(vm.types.descriptorOf(ctx.arg(1))));
                    break;
                case "insertParameterTypes":
                    parameters.addAll(ctx.intArg(0), classes(ctx.arg(1)).stream().map(each -> Type.getType(vm.types.descriptorOf(each))).toList());
                    break;
                case "appendParameterTypes":
                    parameters.addAll(classes(ctx.arg(0)).stream().map(each -> Type.getType(vm.types.descriptorOf(each))).toList());
                    break;
                case "dropParameterTypes":
                    parameters.subList(ctx.intArg(0), ctx.intArg(1)).clear();
                    break;
                default: {
                    // wrap, unwrap, generic, erase and the rest: the erased type's answer.
                    Object[] args = ctx.args.clone();
                    for (int i = 0; i < args.length; i++) {
                        args[i] = args[i] instanceof MethodTypeMirror mirror ? mirror.erased() : args[i] instanceof GuestClass ? Object.class : args[i];
                    }
                    Object receiver = ctx.receiver instanceof MethodTypeMirror mirror ? mirror.erased() : ctx.receiver;
                    return vm.host.invoke(ctx.owner, ctx.name, ctx.desc, receiver, args, false);
                }
            }
        } catch (IndexOutOfBoundsException | IllegalArgumentException | ClassCastException | NullPointerException bad) {
            throw ctx.raise(bad instanceof IndexOutOfBoundsException ? bad : new IllegalArgumentException(String.valueOf(bad.getMessage())));
        }
        return vm.indy.guestMethodType(Type.getMethodDescriptor(returns, parameters.toArray(Type[]::new)));
    }

    private static Object lookupOperation(VirtualMachine vm, CallContext ctx) throws Exception {
        LookupMirror lookup = ctx.receiver instanceof LookupMirror mirror ? mirror : new LookupMirror("java/lang/Object");
        switch (ctx.name) {
            case "findStatic":
                return methodHandle(vm, Opcodes.H_INVOKESTATIC, ctx.arg(0), ctx.stringArg(1), ctx.arg(2));
            case "findVirtual":
                return methodHandle(vm, Opcodes.H_INVOKEVIRTUAL, ctx.arg(0), ctx.stringArg(1), ctx.arg(2));
            case "findSpecial":
                return methodHandle(vm, Opcodes.H_INVOKESPECIAL, ctx.arg(0), ctx.stringArg(1), ctx.arg(2));
            case "findConstructor":
                return methodHandle(vm, Opcodes.H_NEWINVOKESPECIAL, ctx.arg(0), "<init>", ctx.arg(1));
            case "findGetter":
                return fieldHandle(vm, Opcodes.H_GETFIELD, ctx.arg(0), ctx.stringArg(1), ctx.arg(2));
            case "findStaticGetter":
                return fieldHandle(vm, Opcodes.H_GETSTATIC, ctx.arg(0), ctx.stringArg(1), ctx.arg(2));
            case "findSetter":
                return fieldHandle(vm, Opcodes.H_PUTFIELD, ctx.arg(0), ctx.stringArg(1), ctx.arg(2));
            case "findStaticSetter":
                return fieldHandle(vm, Opcodes.H_PUTSTATIC, ctx.arg(0), ctx.stringArg(1), ctx.arg(2));
            case "unreflect", "unreflectSpecial":
                return unreflect(vm, ctx.arg(0));
            case "unreflectConstructor":
                return unreflect(vm, ctx.arg(0));
            case "unreflectGetter":
                return unreflectField(vm, ctx.arg(0), false);
            case "unreflectSetter":
                return unreflectField(vm, ctx.arg(0), true);
            case "lookupClass":
                return vm.types.classMirror(Type.getObjectType(lookup.lookupClass()));
            case "in":
                return new LookupMirror(vm.types.internalNameOf(ctx.arg(0)));
            case "dropLookupMode":
                return lookup;
            case "findClass":
                return ReflectionStubs.forName(vm, ctx.stringArg(0), false);
            case "defineClass":
                return vm.defineClass(null, (byte[]) ctx.arg(0), "Lookup.defineClass");
            case "defineHiddenClass", "defineHiddenClassWithClassData":
                return new LookupMirror(vm.defineClass(null, (byte[]) ctx.arg(0), "Lookup.defineHiddenClass").name);
            case "lookupModes":
                return 31;
            case "hasPrivateAccess", "hasFullPrivilegeAccess":
                return 1;
            case "hashCode":
                return System.identityHashCode(lookup);
            case "equals":
                return lookup == ctx.arg(0) ? 1 : 0;
            case "toString":
                return lookup.lookupClass().replace('/', '.');
            default:
                return vm.router.gap("MethodHandles.Lookup." + ctx.name + ctx.desc, ctx.desc);
        }
    }

    /**
     * Builds a handle for a method named at run time.
     *
     * <p>The method must exist, as on a real JVM: a sample that tries one name after another,
     * or falls back when a lookup fails, depends on the {@code NoSuchMethodException}. Among
     * the sample's own methods the one whose parameter and return types are those asked for is
     * chosen. A type that reached the lookup as {@code Object} may once have named one of the
     * sample's classes (a handle states its own type erased), so such a parameter also fits a
     * method that declares a class of the sample's there, but an exact fit wins. Obfuscators
     * that resolve call targets this way pass names they have just decrypted, hence the event.
     */
    private static Object methodHandle(VirtualMachine vm, int kind, Object classMirror, String name, Object type)
            throws NoSuchMethodException {
        if (classMirror == null || name == null || type == null) {
            throw new NullPointerException();
        }
        String owner = vm.types.internalNameOf(classMirror);
        String desc = descriptorOf(type);
        boolean constructor = kind == Opcodes.H_NEWINVOKESPECIAL;
        if (constructor) {
            desc = desc.substring(0, desc.indexOf(')') + 1) + 'V';
        }
        boolean wantStatic = kind == Opcodes.H_INVOKESTATIC;
        if (classMirror instanceof GuestClass guest) {
            String wanted = desc;
            GuestMethod best = null;
            int bestFit = -1;
            for (GuestClass current : constructor ? List.of(guest) : lookupOrder(guest, wantStatic)) {
                for (GuestMethod method : current.declaredMethods()) {
                    int fit = method.name.equals(name) && method.isStatic == wantStatic ? fit(vm, method.desc, wanted) : -1;
                    if (fit > bestFit) {
                        best = method;
                        bestFit = fit;
                    }
                }
            }
            if (best != null) {
                desc = best.desc;
            } else {
                // Not declared by interpreted code: it may be inherited from a JDK supertype.
                // When that supertype is missing too, nothing can be said, and the lookup succeeds.
                Class<?> hostSuper = vm.host.findClass(guest.hostSuperName());
                boolean inherited = hostSuper != null && !constructor && hostDeclares(hostSuper, name, wanted, wantStatic);
                for (String each : wantStatic || constructor ? List.<String>of() : guest.allHostInterfaces()) {
                    Class<?> hostInterface = vm.host.findClass(each);
                    inherited |= hostInterface == null || hostDeclares(hostInterface, name, wanted, false);
                }
                if (hostSuper != null && !inherited) {
                    throw noSuchMethod(guest.dottedName(), name, type, kind);
                }
            }
        } else if (classMirror instanceof Class<?> host && !hostDeclares(host, name, desc, wantStatic)
                && vm.stubs.find(owner, name, desc, vm.host::findClass) == null) {
            throw noSuchMethod(host.getName(), name, type, kind);
        }
        vm.events.addOnce("mh:" + owner + name + desc, "reflect", "method-handle", "target", owner + '.' + name + desc);
        return vm.indy.handleFor(new Handle(kind, owner, name, desc, false));
    }

    private static NoSuchMethodException noSuchMethod(String className, String name, Object type, int kind) {
        String how = kind == Opcodes.H_INVOKESTATIC ? "invokeStatic" : kind == Opcodes.H_NEWINVOKESPECIAL ? "newInvokeSpecial"
                : kind == Opcodes.H_INVOKESPECIAL ? "invokeSpecial" : "invokeVirtual";
        return new NoSuchMethodException("no such method: " + className + '.' + name + descriptorOf(type) + '/' + how);
    }

    /** The interpreted classes whose methods a lookup on a class finds, nearest first; interfaces only for instance methods. */
    private static List<GuestClass> lookupOrder(GuestClass start, boolean statics) {
        List<GuestClass> order = new ArrayList<>();
        for (GuestClass current = start; current != null; current = current.superClass()) {
            order.add(current);
        }
        if (!statics) {
            for (int i = 0, classes = order.size(); i < classes; i++) {
                for (GuestClass direct : order.get(i).guestInterfaces()) {
                    for (GuestClass each : direct.selfAndSuperInterfaces()) {
                        if (!order.contains(each)) {
                            order.add(each);
                        }
                    }
                }
            }
        }
        return order;
    }

    /**
     * How well a method of the sample's fits the type asked for: the number of types that are
     * the same, or -1 when one differs by more than erasure. A constructor's return type is
     * not compared.
     */
    private static int fit(VirtualMachine vm, String methodDesc, String wanted) {
        Type[] declared = Type.getArgumentTypes(methodDesc);
        Type[] asked = Type.getArgumentTypes(wanted);
        if (declared.length != asked.length) {
            return -1;
        }
        int same = 0;
        for (int i = 0; i <= declared.length; i++) {
            Type have = i < declared.length ? declared[i] : Type.getReturnType(methodDesc);
            Type want = i < asked.length ? asked[i] : Type.getReturnType(wanted);
            if (i == declared.length && wanted.endsWith(")V") && methodDesc.endsWith(")V")) {
                continue;
            }
            if (have.equals(want)) {
                same++;
            } else if (!vm.indy.erasedTypeDescriptor(have).equals(want.getDescriptor())) {
                return -1;
            }
        }
        return same;
    }

    /** Whether a JDK class has the method or constructor, declared by itself or, for a method, a supertype. */
    private static boolean hostDeclares(Class<?> host, String name, String desc, boolean wantStatic) {
        try {
            if (name.equals("<init>")) {
                for (Constructor<?> constructor : host.getDeclaredConstructors()) {
                    if (Type.getConstructorDescriptor(constructor).equals(desc)) {
                        return true;
                    }
                }
                return false;
            }
            for (Class<?> current : StubRegistry.supertypes(host)) {
                for (Method method : current.getDeclaredMethods()) {
                    if (method.getName().equals(name) && Modifier.isStatic(method.getModifiers()) == wantStatic
                            && Type.getMethodDescriptor(method).equals(desc)) {
                        return true;
                    }
                }
            }
            // An interface type also has Object's public methods; a signature-polymorphic method has any type.
            return host.isInterface() && !wantStatic && hostDeclares(Object.class, name, desc, false)
                    || host == MethodHandle.class && (name.equals("invoke") || name.equals("invokeExact"));
        } catch (LinkageError unreadable) {
            return true; // a class whose members cannot be listed: say nothing against the lookup
        }
    }

    private static Object fieldHandle(VirtualMachine vm, int kind, Object classMirror, String name, Object typeMirror) {
        String owner = vm.types.internalNameOf(classMirror);
        return vm.indy.handleFor(new Handle(kind, owner, name, vm.types.descriptorOf(typeMirror), false));
    }

    private static Object unreflect(VirtualMachine vm, Object member) {
        if (member instanceof MethodMirror mirror) {
            GuestMethod method = mirror.method();
            return vm.indy.handleFor(new Handle(method.isStatic ? Opcodes.H_INVOKESTATIC : Opcodes.H_INVOKEVIRTUAL,
                    method.owner.name, method.name, method.desc, false));
        }
        if (member instanceof ConstructorMirror mirror) {
            return vm.indy.handleFor(new Handle(Opcodes.H_NEWINVOKESPECIAL, mirror.method().owner.name, "<init>",
                    mirror.method().desc, false));
        }
        if (member instanceof Constructor<?> constructor) {
            return vm.indy.handleFor(new Handle(Opcodes.H_NEWINVOKESPECIAL,
                    Type.getInternalName(constructor.getDeclaringClass()), "<init>", Type.getConstructorDescriptor(constructor), false));
        }
        Method method = (Method) member;
        return vm.indy.handleFor(new Handle(Modifier.isStatic(method.getModifiers()) ? Opcodes.H_INVOKESTATIC : Opcodes.H_INVOKEVIRTUAL,
                Type.getInternalName(method.getDeclaringClass()), method.getName(), Type.getMethodDescriptor(method), false));
    }

    private static Object unreflectField(VirtualMachine vm, Object member, boolean setter) {
        String owner;
        String name;
        String desc;
        boolean isStatic;
        if (member instanceof FieldMirror mirror) {
            owner = mirror.declaring().name;
            name = mirror.field().name;
            desc = mirror.field().desc;
            isStatic = (mirror.field().access & Opcodes.ACC_STATIC) != 0;
        } else {
            Field field = (Field) member;
            owner = Type.getInternalName(field.getDeclaringClass());
            name = field.getName();
            desc = Type.getDescriptor(field.getType());
            isStatic = Modifier.isStatic(field.getModifiers());
        }
        int kind = setter ? (isStatic ? Opcodes.H_PUTSTATIC : Opcodes.H_PUTFIELD) : (isStatic ? Opcodes.H_GETSTATIC : Opcodes.H_GETFIELD);
        return vm.indy.handleFor(new Handle(kind, owner, name, desc, false));
    }
}
