package dev.javabyte.env;

import dev.javabyte.host.StandIn;
import dev.javabyte.model.GuestClass;
import dev.javabyte.model.GuestMethod;
import dev.javabyte.vm.GuestThrow;
import dev.javabyte.vm.VirtualMachine;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.InnerClassNode;

/**
 * Imitates {@code java.util.ServiceLoader}, which is final and would ask a real class loader for
 * the provider classes. Providers are read from the {@code META-INF/services/<service>} files of
 * the sample and of every jar on the configured class path, and built by the interpreter, so a
 * provider is only ever a class of the sample or of such a jar. Services the JDK itself
 * provides have no providers here.
 *
 * <p>Libraries look up their back end this way; SLF4J 2 is the common case. When the lookup was
 * simply refused, they failed to initialise and took the sample's entry point down with them.
 *
 * <p>A provider is checked as a real loader checks it, before its constructor runs: it must
 * exist, be a subtype of the service and have a public no-argument constructor, and the class
 * must be public. A failed check is a {@code ServiceConfigurationError} with the JDK's message,
 * raised when the sample reaches that provider (from {@code next()}, {@code get()} or the
 * stream), as the JDK raises it.
 */
public final class SimServiceLoader implements StandIn, Iterable<Object> {

    /** A bound on the providers of one service; the files that list them come from the sample. */
    private static final int MAX_PROVIDERS = 256;

    private final VirtualMachine vm;
    /** The service type as the guest holds it: a {@code GuestClass}, or a JDK {@code Class}. */
    private final Object serviceType;
    /** Binary name of the service, as the guest's {@code Class.getName} gives it. */
    private final String service;
    private final List<String> names;
    /** Providers built so far, by position in the file; a real loader caches them the same way. */
    private final Object[] built;

    /**
     * @param serviceType the service as the guest passed it: a {@code GuestClass} or a JDK {@code Class}
     * @param search      false for {@code loadInstalled}, which looks only at the JDK's own providers
     */
    public SimServiceLoader(VirtualMachine vm, Object serviceType, boolean search) {
        this.vm = vm;
        this.serviceType = serviceType;
        this.service = serviceType instanceof GuestClass guest ? guest.dottedName() : ((Class<?>) serviceType).getName();
        this.names = search ? providerNames(vm.classes.serviceFiles(service)) : List.of();
        this.built = new Object[names.size()];
        String providers = String.join(",", names);
        // Libraries may look up on every call; one event per service and provider list is enough.
        vm.events.addOnce("service-loader:" + service + '=' + providers, "class", "service-loader",
                "service", service, "providers", providers);
    }

    @Override
    public String standsFor() {
        return "java/util/ServiceLoader";
    }

    /**
     * The provider class names in a service's files, the sample's file first and then each
     * class-path archive's: one name per line, {@code #} starts a comment, a name listed twice
     * counts once.
     */
    static List<String> providerNames(List<byte[]> files) {
        List<String> names = new ArrayList<>();
        for (byte[] file : files) {
            for (String line : new String(file, StandardCharsets.UTF_8).split("\n")) {
                int comment = line.indexOf('#');
                String name = (comment >= 0 ? line.substring(0, comment) : line).trim();
                if (!name.isEmpty() && !names.contains(name) && names.size() < MAX_PROVIDERS) {
                    names.add(name);
                }
            }
        }
        return names;
    }

    /**
     * The provider at {@code index}, built on first use as a real loader builds it lazily. One
     * that fails is not cached, so asking again fails again, as with a real loader.
     */
    private Object provider(int index) {
        if (built[index] == null) {
            built[index] = instantiate(checked(index));
        }
        return built[index];
    }

    /**
     * The first position from {@code index} on that names something other than a JDK class. A
     * real loader passes over a class of a named module, which every JDK class is, without a
     * word; only a class of the sample can be a provider found through a service file.
     */
    private int skipJdkClasses(int index) {
        while (index < names.size()) {
            String internalName = names.get(index).replace('.', '/');
            if (vm.classes.find(internalName) != null || vm.host.findClass(internalName) == null) {
                return index;
            }
            index++;
        }
        return index;
    }

    /**
     * The provider class at {@code index}, after the checks a real loader makes before it runs
     * any of the provider's code. Only interpreted classes pass, so nothing of the host is ever
     * constructed from a service file.
     */
    private GuestClass checked(int index) {
        String name = names.get(index);
        // Reached only through skipJdkClasses, so a name that is not the sample's is missing.
        GuestClass provider = vm.classes.find(name.replace('.', '/'));
        if (provider == null) {
            throw fail("Provider " + name + " not found", null);
        }
        if (!isSubtypeOfService(provider)) {
            throw fail(name + " not a subtype", null);
        }
        GuestMethod constructor = provider.declared("<init>", "()V");
        if (constructor == null || (constructor.node.access & Opcodes.ACC_PUBLIC) == 0
                || (provider.node.access & Opcodes.ACC_INTERFACE) != 0) {
            throw fail(name + " Unable to get public no-arg constructor", new NoSuchMethodException(name + ".<init>()"));
        }
        if ((classAccess(provider) & Opcodes.ACC_PUBLIC) == 0) {
            // The JDK finds the constructor, then is refused access when it calls it.
            throw fail("Provider " + name + " could not be instantiated",
                    new IllegalAccessException("class " + provider.dottedName() + " is not public"));
        }
        return provider;
    }

    private boolean isSubtypeOfService(GuestClass provider) {
        if (serviceType instanceof GuestClass guest) {
            return provider.isSubtypeOf(guest.name);
        }
        Class<?> jdkService = (Class<?>) serviceType;
        if (provider.isSubtypeOf(Type.getInternalName(jdkService))) {
            return true;
        }
        // A JDK service may be reached through a JDK supertype the provider extends or implements.
        List<String> hostTypes = new ArrayList<>(provider.allHostInterfaces());
        hostTypes.add(provider.hostSuperName());
        for (String hostType : hostTypes) {
            Class<?> host = hostType == null ? null : vm.host.findClass(hostType);
            if (host != null && jdkService.isAssignableFrom(host)) {
                return true;
            }
        }
        return false;
    }

    /** A class's own access flags; for a nested class those are in its InnerClasses entry. */
    private static int classAccess(GuestClass cls) {
        for (InnerClassNode nested : cls.node.innerClasses) {
            if (nested.name.equals(cls.name)) {
                return nested.access;
            }
        }
        return cls.node.access;
    }

    private Object instantiate(GuestClass provider) {
        try {
            return vm.instantiate(provider.name, "()V", new Object[0]);
        } catch (GuestThrow thrown) {
            // A guest exception is a real Throwable unless its JDK ancestor is missing from the
            // analysis JDK; such a value cannot be a host cause, and the error then has none.
            Throwable cause = thrown.value instanceof Throwable throwable ? throwable : null;
            throw fail("Provider " + provider.dottedName() + " could not be instantiated", cause);
        }
    }

    /** The JDK's {@code ServiceLoader.fail}: the service name, then the message. */
    private GuestThrow fail(String message, Throwable cause) {
        return vm.raise(new ServiceConfigurationError(service + ": " + message, cause));
    }

    // ------------------------------------------------------------------ java.util.ServiceLoader

    @Override
    public Iterator<Object> iterator() {
        return new Iterator<>() {
            private int next;

            @Override
            public boolean hasNext() {
                next = skipJdkClasses(next);
                return next < names.size();
            }

            @Override
            public Object next() {
                if (!hasNext()) {
                    throw new NoSuchElementException();
                }
                // Moved on first, so that a provider that fails is skipped by the next call.
                return provider(next++);
            }
        };
    }

    public Optional<Object> findFirst() {
        Iterator<Object> providers = iterator();
        return providers.hasNext() ? Optional.of(providers.next()) : Optional.empty();
    }

    /** Checks each provider class as the stream reaches it, without building it. */
    public Stream<Provider> stream() {
        Iterator<Provider> providers = new Iterator<>() {
            private int next;

            @Override
            public boolean hasNext() {
                next = skipJdkClasses(next);
                return next < names.size();
            }

            @Override
            public Provider next() {
                if (!hasNext()) {
                    throw new NoSuchElementException();
                }
                int index = next++;
                return new Provider(index, checked(index));
            }
        };
        return StreamSupport.stream(Spliterators.spliteratorUnknownSize(providers, Spliterator.ORDERED), false);
    }

    public void reload() {
        Arrays.fill(built, null);
    }

    @Override
    public String toString() {
        return "java.util.ServiceLoader[" + service + "]";
    }

    /** Imitates {@code ServiceLoader.Provider}, what {@link #stream()} gives. */
    public final class Provider implements StandIn {
        private final int index;
        private final GuestClass type;

        Provider(int index, GuestClass type) {
            this.index = index;
            this.type = type;
        }

        @Override
        public String standsFor() {
            return "java/util/ServiceLoader$Provider";
        }

        public Object get() {
            return provider(index);
        }

        public Object type() {
            return type;
        }
    }
}
