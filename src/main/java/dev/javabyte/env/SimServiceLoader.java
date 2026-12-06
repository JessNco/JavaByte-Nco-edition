package dev.javabyte.env;

import dev.javabyte.host.StandIn;
import dev.javabyte.vm.GuestThrow;
import dev.javabyte.vm.VirtualMachine;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.stream.Stream;

/**
 * Imitates {@code java.util.ServiceLoader}, which is final and would ask a real class loader for
 * the provider classes. Providers are read from the sample's {@code META-INF/services/<service>}
 * files and built by the interpreter, so a provider is only ever a class of the sample (or of a
 * jar on the configured class path). Services the JDK itself provides have no providers here.
 *
 * <p>Libraries look up their back end this way; SLF4J 2 is the common case. When the lookup was
 * simply refused, they failed to initialise and took the sample's entry point down with them.
 */
public final class SimServiceLoader implements StandIn, Iterable<Object> {

    /** A bound on lines read from one service file, which comes from the sample. */
    private static final int MAX_PROVIDERS = 256;

    private final VirtualMachine vm;
    private final String service;
    private final List<String> names;
    /** Providers built so far, by position in the file; a real loader caches them the same way. */
    private final Object[] built;

    /**
     * @param service binary name of the service type, as the guest's {@code Class.getName} gives it
     * @param search  false for {@code loadInstalled}, which looks only at the JDK's own providers
     */
    public SimServiceLoader(VirtualMachine vm, String service, boolean search) {
        this.vm = vm;
        this.service = service;
        this.names = search ? providerNames(vm.classes.resource("META-INF/services/" + service)) : List.of();
        this.built = new Object[names.size()];
        vm.events.add("class", "service-loader", "service", service, "providers", String.join(",", names));
    }

    @Override
    public String standsFor() {
        return "java/util/ServiceLoader";
    }

    /** The provider class names in a service file: one per line, {@code #} starts a comment. */
    static List<String> providerNames(byte[] file) {
        List<String> names = new ArrayList<>();
        if (file == null) {
            return names;
        }
        for (String line : new String(file, StandardCharsets.UTF_8).split("\n")) {
            int comment = line.indexOf('#');
            String name = (comment >= 0 ? line.substring(0, comment) : line).trim();
            if (!name.isEmpty() && !names.contains(name) && names.size() < MAX_PROVIDERS) {
                names.add(name);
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
            built[index] = instantiate(names.get(index));
        }
        return built[index];
    }

    private Object instantiate(String name) {
        String internalName = name.replace('.', '/');
        if (vm.classes.find(internalName) == null) {
            throw vm.raise(new ServiceConfigurationError(service + ": Provider " + name + " not found"));
        }
        try {
            return vm.instantiate(internalName, "()V", new Object[0]);
        } catch (GuestThrow thrown) {
            Throwable cause = thrown.value instanceof Throwable throwable ? throwable : null;
            throw vm.raise(new ServiceConfigurationError(service + ": Provider " + name + " could not be instantiated", cause));
        }
    }

    // ------------------------------------------------------------------ java.util.ServiceLoader

    @Override
    public Iterator<Object> iterator() {
        return new Iterator<>() {
            private int next;

            @Override
            public boolean hasNext() {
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
        return names.isEmpty() ? Optional.empty() : Optional.of(provider(0));
    }

    public Stream<Provider> stream() {
        List<Provider> providers = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            providers.add(new Provider(i));
        }
        return providers.stream();
    }

    public void reload() {
        java.util.Arrays.fill(built, null);
    }

    @Override
    public String toString() {
        return "java.util.ServiceLoader[" + service + "]";
    }

    /** Imitates {@code ServiceLoader.Provider}, what {@link #stream()} gives. */
    public final class Provider implements StandIn {
        private final int index;

        Provider(int index) {
            this.index = index;
        }

        @Override
        public String standsFor() {
            return "java/util/ServiceLoader$Provider";
        }

        public Object get() {
            return provider(index);
        }

        public Object type() {
            return vm.types.classMirror(org.objectweb.asm.Type.getObjectType(names.get(index).replace('.', '/')));
        }
    }
}
