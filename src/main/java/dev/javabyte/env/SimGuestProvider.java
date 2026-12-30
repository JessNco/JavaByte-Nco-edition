package dev.javabyte.env;

import java.security.Provider;
import java.util.Set;

/**
 * The real class a sample's own security provider extends: its subclass of
 * {@code java.security.Provider}, such as a bundled BouncyCastle.
 *
 * <p>A provider is a table from algorithm names to class names, and the JDK loads and
 * constructs whatever class a provider's service names. The policy therefore lets no sample
 * build a real {@code Provider}. This class is what makes the sample's provider an object all
 * the same, with its name, version and table, while keeping that door shut:
 * <ul>
 *   <li>{@link #getService} and {@link #getServices}, the only way JDK code gets something to
 *       instantiate out of a provider, answer nothing, whatever the table holds. Should one of
 *       these objects ever reach a JDK {@code getInstance}, the JDK finds no algorithm in it.
 *   <li>It is never registered with the analysis JVM ({@code Security.addProvider} is a stub
 *       that keeps a list for the run).
 * </ul>
 * The sample's entries are kept as plain data, so its own reads ({@code getProperty},
 * {@code keySet}) see what it wrote. The algorithms it asks this provider for are answered by
 * the JDK's own implementations where the JDK has them; see
 * {@code dev.javabyte.stubs.InertObjectStubs}.
 *
 * <p>The class is not final, so that shells can extend it, and its public constructors have
 * the shapes of {@code Provider}'s, so that the sample's {@code super(...)} call finds a match.
 */
public class SimGuestProvider extends Provider {

    private static final long serialVersionUID = 1L;

    private final String givenName;

    /** {@code super(name, version, info)}, the constructor every Java version has. */
    @SuppressWarnings("deprecation")
    public SimGuestProvider(String name, double version, String info) {
        super(name, version, info);
        this.givenName = name;
    }

    /** {@code super(name, versionStr, info)}, since Java 9. */
    public SimGuestProvider(String name, String versionStr, String info) {
        super(name, versionStr, info);
        this.givenName = name;
    }

    /**
     * The name the sample's constructor gave. For emulator code, which must not call
     * {@code getName()}: the sample's class may override that, and its code runs only in the
     * interpreter.
     */
    public final String givenName() {
        return givenName;
    }

    /**
     * The value the provider's table holds under a key, read as data: the JDK's own
     * {@code get}, whatever the sample's class overrides.
     */
    public final Object tableValue(String key) {
        return super.get(key);
    }

    /** The keys of the provider's table at this moment, read as data like {@link #tableValue}. */
    public final java.util.List<Object> tableKeys() {
        return java.util.List.copyOf(super.keySet());
    }

    /** Nothing: the JDK must find no class to construct here. Final, so no subclass can change that. */
    @Override
    public final Service getService(String type, String algorithm) {
        return null;
    }

    /** Nothing: the JDK must find no class to construct here. Final, so no subclass can change that. */
    @Override
    public final Set<Service> getServices() {
        return Set.of();
    }

    /** Refused, as the JDK refuses it for every provider that has no configuration step. */
    @Override
    public final Provider configure(String configArg) {
        throw new UnsupportedOperationException("configure is not supported");
    }
}
