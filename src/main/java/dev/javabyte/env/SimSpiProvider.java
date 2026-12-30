package dev.javabyte.env;

import java.security.NoSuchAlgorithmException;
import java.security.Provider;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The provider the emulator hands to a JDK {@code getInstance} when an algorithm is to come
 * from the sample's own provider code. The JDK then builds its usual engine object
 * ({@code Cipher}, {@code MessageDigest}, ...) around the sample's implementation, with its own
 * rules for transformations, modes and paddings, as it does on a real machine.
 *
 * <p>The JDK normally loads and constructs the class a provider's service names. Here it
 * cannot: every service this provider answers with is a {@link GuestService}, whose
 * {@link GuestService#newInstance} returns an object the interpreter built from a class of the
 * sample. No class name from the sample's table is ever resolved by the JDK. The sample's own
 * provider object, {@link SimGuestProvider}, still answers the JDK nothing.
 *
 * <p>One is made per request and never registered. The sample does not get to hold it: the
 * stubs answer {@code getProvider()} of an engine object with the sample's provider.
 */
public final class SimSpiProvider extends Provider {

    private static final long serialVersionUID = 1L;

    /** Finds the sample's implementation of an algorithm; null if its provider has none. */
    @FunctionalInterface
    public interface Lookup {
        /**
         * @param owner the provider to make the service for
         * @return the service, or null
         */
        GuestService find(SimSpiProvider owner, String type, String algorithm);
    }

    /** Builds the sample's implementation of one algorithm in the interpreter. */
    @FunctionalInterface
    public interface Construction {
        Object build() throws NoSuchAlgorithmException;
    }

    private final transient Lookup lookup;

    public SimSpiProvider(String name, Lookup lookup) {
        super(name, "1.0", "stands for the sample's provider " + name);
        this.lookup = lookup;
    }

    @Override
    public Service getService(String type, String algorithm) {
        return type == null || algorithm == null || lookup == null ? null : lookup.find(this, type, algorithm);
    }

    /** Nothing: services are found by name only. */
    @Override
    public Set<Service> getServices() {
        return Set.of();
    }

    /** One algorithm of the sample's provider: the JDK's view of it. */
    public static final class GuestService extends Service {
        private final transient Construction constructor;

        /**
         * @param className   the sample's class, for messages only; the JDK does not load it
         * @param attributes  the service's attributes the JDK reads ({@code SupportedModes},
         *                    {@code SupportedPaddings})
         * @param constructor builds the implementation in the interpreter
         */
        public GuestService(SimSpiProvider provider, String type, String algorithm, String className,
                Map<String, String> attributes, Construction constructor) {
            super(provider, type, algorithm, className, List.of(), attributes);
            this.constructor = constructor;
        }

        /** The sample's implementation, built by the interpreter. The JDK constructs nothing. */
        @Override
        public Object newInstance(Object constructorParameter) throws NoSuchAlgorithmException {
            return constructor.build();
        }

        /** True without looking: the JDK would load the key classes the sample's table names to decide. */
        @Override
        public boolean supportsParameter(Object parameter) {
            return true;
        }
    }
}
