package dev.javabyte.stubs;

import dev.javabyte.env.NetworkSimulator;
import dev.javabyte.env.SimGuestProvider;
import dev.javabyte.env.SimProvider;
import dev.javabyte.env.SimSpiProvider;
import dev.javabyte.env.SimTrustManagerFactory;
import dev.javabyte.env.SimURLStreamHandler;
import dev.javabyte.host.CallContext;
import dev.javabyte.host.StubRegistry;
import dev.javabyte.vm.VirtualMachine;
import java.net.InetAddress;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.security.Provider;
import java.security.Security;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Stubs that hand the guest inert versions of JDK objects which the JDK itself would otherwise
 * use to reach the outside world.
 *
 * <p>Most stubs replace a call the guest makes. These cover a different route: the guest
 * builds an ordinary JDK object, passes it to allow-listed JDK code, and that code calls the
 * object's methods directly, where neither stubs nor policy can see. Three such objects are
 * handled here:
 * <ul>
 *   <li>{@code URL}: collections call its {@code hashCode} and {@code equals}, which resolve the
 *       host name through real DNS. Every URL the guest builds gets a {@link SimURLStreamHandler},
 *       which compares text instead.
 *   <li>{@code InetAddress.getCanonicalHostName}: always a real reverse lookup, so it is
 *       answered from the name the simulated address already carries.
 *   <li>{@code Provider}: the JVM's security providers map algorithm names to classes that the
 *       JDK loads and constructs. The guest only ever receives a {@link SimProvider}, a private
 *       copy whose changes cannot name a class for the JDK to load.
 * </ul>
 */
final class InertObjectStubs {

    private InertObjectStubs() {}

    /** A class description's name, or its text, with the sample's class name where the JDK has the generated class's. */
    private static String guestName(VirtualMachine vm, java.io.ObjectStreamClass desc, String text) {
        Class<?> cls = desc.forClass();
        dev.javabyte.model.GuestClass guest = cls == null ? null : vm.shells.guestFor(cls);
        if (guest == null) {
            return text == null ? desc.getName() : text;
        }
        return text == null ? guest.dottedName() : text.replace(cls.getName(), guest.dottedName());
    }

    /**
     * JDK classes whose {@code getProvider()} the guest may call. Each would return one of the
     * JVM's shared providers, so each answers with the guest's copy instead.
     */
    static final List<String> PROVIDER_OWNERS = List.of(
            "java/security/MessageDigest", "java/security/Signature", "java/security/KeyFactory",
            "java/security/KeyPairGenerator", "java/security/SecureRandom", "java/security/AlgorithmParameters",
            "java/security/AlgorithmParameterGenerator", "java/security/KeyStore",
            "java/security/cert/CertificateFactory", "java/security/Provider$Service",
            "javax/crypto/Cipher", "javax/crypto/Mac", "javax/crypto/KeyGenerator", "javax/crypto/KeyAgreement",
            "javax/crypto/SecretKeyFactory", "javax/crypto/ExemptionMechanism");

    /**
     * Engine classes for which a sample's own provider code is run. A provider's own random
     * source, TLS context and the rest are not: the first would bypass the run's seed, the
     * others reach the network.
     */
    static final java.util.Set<String> OWN_ENGINES = java.util.Set.of(
            "java/security/MessageDigest", "java/security/Signature", "java/security/KeyFactory",
            "java/security/KeyPairGenerator", "java/security/AlgorithmParameters",
            "java/security/AlgorithmParameterGenerator", "java/security/KeyStore",
            "java/security/cert/CertificateFactory",
            "javax/crypto/Cipher", "javax/crypto/Mac", "javax/crypto/KeyGenerator", "javax/crypto/KeyAgreement",
            "javax/crypto/SecretKeyFactory");

    /**
     * Engines that make or take the provider's own key objects. For these a provider's own
     * code runs even where the JDK has the algorithm: the JDK's refuses a key whose algorithm
     * name is the provider's ({@code ECDSA} where the JDK says {@code EC}), and they work on
     * little data, so the interpreter's speed does not matter.
     */
    static final java.util.Set<String> KEY_ENGINES = java.util.Set.of("java/security/Signature",
            "java/security/KeyFactory", "java/security/KeyPairGenerator", "javax/crypto/KeyAgreement");

    /** Installs the stubs for URLs, reverse lookups and security providers; called from {@link BuiltinStubs}. */
    static void install(VirtualMachine vm) {
        StubRegistry stubs = vm.stubs;
        installUrls(vm, stubs);

        stubs.on("java/net/InetAddress", "getCanonicalHostName", ctx -> canonicalHostName(vm, (InetAddress) ctx.receiver));
        // getHostName() looks an address up when it carries no name. Addresses the stubs hand
        // out all carry one, but the JDK makes nameless ones itself (the wildcard address of
        // new InetSocketAddress(port)), so the name is read without a lookup here too.
        stubs.on("java/net/InetAddress", "getHostName", ctx -> NetworkSimulator.nameOf((InetAddress) ctx.receiver));
        stubs.on("java/net/InetSocketAddress", "getHostName", ctx -> {
            java.net.InetSocketAddress socketAddress = (java.net.InetSocketAddress) ctx.receiver;
            // An unresolved address holds only the name it was given; getHostString never resolves.
            return socketAddress.getAddress() == null ? socketAddress.getHostString() : NetworkSimulator.nameOf(socketAddress.getAddress());
        });

        // Object streams are the JDK's, in a subclass that writes and finds the sample's own
        // classes; see dev.javabyte.shell.ShellSerial.
        stubs.on("java/io/ObjectOutputStream", "<init>", "(Ljava/io/OutputStream;)V", ctx -> ctx.arg(0) instanceof java.io.OutputStream out
                ? new dev.javabyte.env.SimObjectOutputStream(out) : ctx.proceed());
        stubs.on("java/io/ObjectInputStream", "<init>", "(Ljava/io/InputStream;)V", ctx -> ctx.arg(0) instanceof java.io.InputStream in
                ? new dev.javabyte.env.SimObjectInputStream(in) : ctx.proceed());
        // A description of one of the sample's classes is the generated class's; it answers
        // with the sample's name. A class of the sample's that is not serializable has none.
        for (String lookup : List.of("lookup", "lookupAny")) {
            stubs.on("java/io/ObjectStreamClass", lookup, ctx -> ctx.arg(0) instanceof dev.javabyte.model.GuestClass guest
                    && vm.shells.shellFor(guest) == null ? null : ctx.proceed());
        }
        stubs.on("java/io/ObjectStreamClass", "getName", ctx -> guestName(vm, (java.io.ObjectStreamClass) ctx.receiver, null));
        stubs.on("java/io/ObjectStreamClass", "toString", ctx -> guestName(vm, (java.io.ObjectStreamClass) ctx.receiver, ctx.receiver.toString()));
        // A stream's own filter is consulted before the JVM-wide one, and its ALLOWED is final,
        // so a sample's filter could switch the deserialization guard off for its stream.
        // The filter is not installed; the guard stays the only one.
        stubs.on("java/io/ObjectInputStream", "setObjectInputFilter", ctx -> {
            vm.events.addOnce("serial-filter", "policy", "blocked", "kind", "deserialization-filter",
                    "member", "java/io/ObjectInputStream.setObjectInputFilter: the sample's filter was not installed");
            return null;
        });
        // One copy per real provider, so identity comparisons in the guest behave as on a real JVM.
        Map<Provider, SimProvider> copies = new IdentityHashMap<>();
        OwnProviders own = new OwnProviders(vm);
        stubs.on("java/security/Security", "getProvider", ctx -> {
            SimGuestProvider added = ctx.arg(0) instanceof String name ? own.named(name) : null;
            return added != null ? added : guestProvider(vm, copies, (Provider) ctx.proceed());
        });
        stubs.on("java/security/Security", "getProviders", ctx -> {
            Provider[] real = (Provider[]) ctx.proceed();
            if (real == null) {
                return null;
            }
            // The sample's own providers follow the JDK's in the plain list; a filtered list
            // names algorithms, and theirs are not known to the JDK.
            List<SimGuestProvider> added = ctx.argCount() == 0 ? own.all() : List.of();
            Provider[] copied = new Provider[real.length + added.size()];
            for (int i = 0; i < real.length; i++) {
                copied[i] = guestProvider(vm, copies, real[i]);
            }
            for (int i = 0; i < added.size(); i++) {
                copied[real.length + i] = added.get(i);
            }
            return copied;
        });
        stubs.on("java/security/Security", "getAlgorithms", ctx -> {
            @SuppressWarnings("unchecked")
            java.util.Set<String> jdk = (java.util.Set<String>) ctx.proceed();
            return jdk == null ? null : own.algorithms((String) ctx.arg(0), jdk);
        });
        stubs.on("java/security/Security", "addProvider", ctx -> ctx.arg(0) instanceof SimGuestProvider provider
                ? own.add(provider, Security.getProviders().length, 0) : refused(ctx));
        stubs.on("java/security/Security", "insertProviderAt", ctx -> ctx.arg(0) instanceof SimGuestProvider provider
                ? own.add(provider, Security.getProviders().length, ctx.intArg(1)) : refused(ctx));
        stubs.on("java/security/Security", "removeProvider", ctx -> {
            if (ctx.arg(0) instanceof String name && own.remove(name)) {
                return null;
            }
            return refused(ctx);
        });
        // A sample's own provider keeps its table as data (see SimGuestProvider), so the
        // sample may write to it, as it may to its copy of a JDK provider. A real provider,
        // were one ever in its hands, stays out of reach as the policy says.
        for (String change : new String[] {"put", "putIfAbsent", "putAll", "remove", "clear", "setProperty", "replace"}) {
            stubs.on("java/security/Provider", change, ctx -> ctx.receiver instanceof SimGuestProvider
                    || ctx.receiver instanceof SimProvider ? ctx.proceed() : refused(ctx));
        }
        for (String owner : PROVIDER_OWNERS) {
            stubs.on(owner, "getProvider", ctx -> {
                Provider sample = own.providerOf(ctx.receiver);
                return sample != null ? sample : guestProvider(vm, copies, (Provider) ctx.proceed());
            });
            if (!owner.equals("java/security/Provider$Service")) {
                stubs.on(owner, "getInstance", ctx -> engine(vm, ctx, own));
            }
        }
        stubs.on("javax/net/ssl/SSLContext", "getInstance", ctx -> engine(vm, ctx, own));
        installTrustManagerFactory(vm, stubs, copies);
        stubs.on("javax/crypto/KEM", "getInstance", ctx -> engine(vm, ctx, own));
        // A builder opens its key store later, inside the JDK, where the stub above is not asked.
        stubs.on("java/security/KeyStore$Builder", "newInstance", ctx -> engine(vm, ctx, own));
    }

    /** What the router does with a call the policy does not allow: reports it and answers with a neutral value. */
    private static Object refused(CallContext ctx) {
        return ctx.vm.router.blocked(ctx.owner, ctx.name, ctx.desc, "method", ctx.args);
    }

    // ------------------------------------------------------------------ the sample's own providers

    /**
     * The security providers the sample brought itself and registered, for one run: a bundled
     * BouncyCastle in most samples. None is ever registered with the analysis JVM, and none
     * of their code is asked for an algorithm. What the sample asks such a provider for is
     * answered by the JDK's own implementation of the same algorithm, which computes the same
     * result where both follow the same standard; where the JDK has none, the sample gets the
     * {@code NoSuchAlgorithmException} of a provider without it. Both are reported as gaps,
     * since neither is what the sample's provider would have run.
     */
    private static final class OwnProviders {
        private final VirtualMachine vm;
        private final List<SimGuestProvider> added = new java.util.ArrayList<>();
        /** Those the sample inserted at a position among the JDK's, which a real JVM asks before the JDK's later ones. */
        private final java.util.Set<SimGuestProvider> aheadOfJdk = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        /** Which of the sample's providers each engine object was asked of, for {@code getProvider()}. */
        private final Map<Object, SimGuestProvider> engines = new java.util.WeakHashMap<>();

        OwnProviders(VirtualMachine vm) {
            this.vm = vm;
        }

        synchronized SimGuestProvider named(String name) {
            for (SimGuestProvider provider : added) {
                if (provider.givenName().equals(name)) {
                    return provider;
                }
            }
            return null;
        }

        synchronized List<SimGuestProvider> all() {
            return List.copyOf(added);
        }

        synchronized SimGuestProvider providerOf(Object engine) {
            return engine == null ? null : engines.get(engine);
        }

        /** {@code Security.addProvider}: the position given, counted after the JDK's, or -1 if the name is taken. */
        synchronized Object add(SimGuestProvider provider, int jdkProviders, int position) {
            String name = provider.givenName();
            if (named(name) != null || Security.getProvider(name) != null) {
                return -1;
            }
            added.add(provider);
            if (position >= 1 && position <= jdkProviders) {
                aheadOfJdk.add(provider);
            }
            vm.events.add("crypto", "provider-added", "provider", name, "class", vm.types.nameOf(provider),
                    "note", "the sample's own provider; the JDK answers for the algorithms it has too, "
                            + "the provider's own code runs for the others");
            return jdkProviders + added.size();
        }

        synchronized boolean remove(String name) {
            SimGuestProvider provider = named(name);
            if (provider == null) {
                return false;
            }
            added.remove(provider);
            aheadOfJdk.remove(provider);
            vm.events.add("crypto", "provider-removed", "provider", name);
            return true;
        }

        /**
         * {@code getInstance(algorithm, provider)} for one of the sample's providers. The
         * JDK's engine for the same algorithm where the JDK has one, asked for without naming
         * a provider: it is faster and computes the same where both follow the standard.
         * Otherwise the provider's own implementation, run in the interpreter.
         */
        Object engine(CallContext ctx, SimGuestProvider provider, String algorithm) throws Exception {
            String engine = engineName(ctx.owner);
            String name = provider.givenName();
            String jdkName = jdkAlgorithm(engine, algorithm);
            if (OWN_ENGINES.contains(ctx.owner) && offers(provider, engine, algorithm)) {
                if (KEY_ENGINES.contains(ctx.owner)) {
                    return ownEngine(ctx, provider, algorithm);
                }
                if (ownFirst()) {
                    vm.events.steering().took("environment.providerCode", "own");
                    return ownEngine(ctx, provider, algorithm);
                }
            }
            try {
                // Not ctx.proceed(): the provider argument must not reach the JDK. The class is
                // one of the engine classes this stub is registered on.
                Object made = Class.forName(ctx.owner.replace('/', '.')).getMethod("getInstance", String.class).invoke(null, jdkName);
                vm.events.addOnce("own-provider:" + name + engine + algorithm, "gap", "provider-substituted",
                        "provider", name, "engine", engine, "algorithm", algorithm, "answeredBy", "the JDK's " + jdkName,
                        "note", "the sample's own provider code was not run; environment.providerCode: own runs it");
                synchronized (this) {
                    engines.put(made, provider);
                }
                return made;
            } catch (java.lang.reflect.InvocationTargetException e) {
                if (!(e.getCause() instanceof java.security.GeneralSecurityException)) {
                    throw e;
                }
                // The JDK has none: the sample's own. Its failure is the provider's answer,
                // "no such algorithm" included.
                return ownEngine(ctx, provider, algorithm);
            }
        }

        /** True if {@code environment.providerCode} asks for the sample's own code wherever its provider has the algorithm. */
        private boolean ownFirst() {
            return "own".equals(vm.config.environment.providerCode);
        }

        /**
         * {@code getInstance(algorithm)} with no provider named: the first of the sample's
         * registered providers that has the algorithm, as the JVM's provider list would be
         * searched. Null if none has it.
         *
         * @param beforeJdk true to ask only the providers the sample put ahead of the JDK's
         *                  ({@code insertProviderAt}), and only if the config asks for the
         *                  sample's own code; false to ask all, once the JDK had none
         */
        Object fromRegistered(CallContext ctx, String algorithm, boolean beforeJdk) {
            if (!OWN_ENGINES.contains(ctx.owner) || (beforeJdk && !ownFirst())) {
                return null;
            }
            String type = engineName(ctx.owner);
            for (SimGuestProvider provider : all()) {
                boolean ahead;
                synchronized (this) {
                    ahead = aheadOfJdk.contains(provider);
                }
                if ((!beforeJdk || ahead) && offers(provider, type, algorithm)) {
                    if (beforeJdk) {
                        vm.events.steering().took("environment.providerCode", "own");
                    }
                    return ownEngine(ctx, provider, algorithm);
                }
            }
            return null;
        }

        /**
         * An engine the JDK made for a request that named no provider. Where the sample put
         * a provider of its own ahead of the JDK's and that one has the algorithm, a real JVM
         * would have asked it: the engine counts as that provider's, and the difference is
         * reported.
         */
        Object answeredByJdk(CallContext ctx, String algorithm, Object made) {
            if (made == null || !OWN_ENGINES.contains(ctx.owner)) {
                return made;
            }
            String type = engineName(ctx.owner);
            for (SimGuestProvider provider : all()) {
                boolean ahead;
                synchronized (this) {
                    ahead = aheadOfJdk.contains(provider);
                }
                if (ahead && offers(provider, type, algorithm)) {
                    String name = provider.givenName();
                    vm.events.addOnce("own-provider:" + name + type + algorithm, "gap", "provider-substituted",
                            "provider", name, "engine", type, "algorithm", algorithm, "answeredBy", "the JDK's " + algorithm,
                            "note", "the sample's own provider code was not run; environment.providerCode: own runs it");
                    synchronized (this) {
                        engines.put(made, provider);
                    }
                    break;
                }
            }
            return made;
        }

        /**
         * {@code Security.getAlgorithms(type)}: the JDK's names and those of the sample's
         * registered providers, in upper case as the JDK lists them.
         */
        java.util.Set<String> algorithms(String type, java.util.Set<String> jdk) {
            List<SimGuestProvider> providers = all();
            if (type == null || type.isEmpty() || providers.isEmpty()) {
                return jdk;
            }
            java.util.Set<String> names = new java.util.HashSet<>(jdk);
            String prefix = type.toUpperCase(java.util.Locale.ENGLISH) + '.';
            for (SimGuestProvider provider : providers) {
                for (Object key : provider.tableKeys()) {
                    String text = key instanceof String s ? s.toUpperCase(java.util.Locale.ENGLISH) : "";
                    if (text.startsWith(prefix) && text.indexOf(' ') < 0) {
                        names.add(text.substring(prefix.length()));
                    }
                }
            }
            return java.util.Collections.unmodifiableSet(names);
        }

        /** True if the provider's table has the algorithm; for a cipher, under any of the names the JDK tries for a transformation. */
        private boolean offers(SimGuestProvider provider, String type, String algorithm) {
            if (className(provider, type, algorithm) != null) {
                return true;
            }
            if (!type.equals("Cipher")) {
                return false;
            }
            String[] parts = algorithm.split("/", -1);
            return parts.length == 3 && (className(provider, type, parts[0] + '/' + parts[1]) != null
                    || className(provider, type, parts[0] + "//" + parts[2]) != null
                    || className(provider, type, parts[0]) != null);
        }

        /**
         * The engine object for an algorithm of the sample's own provider. The JDK builds it,
         * as on a real machine, around the implementation the provider's table names; that
         * class is one of the sample's and is constructed and run by the interpreter.
         */
        private Object ownEngine(CallContext ctx, SimGuestProvider provider, String algorithm) {
            String engine = engineName(ctx.owner);
            String name = provider.givenName();
            if (!OWN_ENGINES.contains(ctx.owner)) {
                vm.events.addOnce("own-provider-missing:" + name + engine + algorithm, "gap", "provider-algorithm-missing",
                        "provider", name, "engine", engine, "algorithm", algorithm,
                        "note", "the JDK has no such algorithm, and a provider's own " + engine + " is not run");
                throw ctx.raise(engine.equals("KeyStore") ? new java.security.KeyStoreException(algorithm + " not found")
                        : new java.security.NoSuchAlgorithmException("No such algorithm: " + algorithm));
            }
            SimSpiProvider standIn = new SimSpiProvider(name, (owner, type, wanted) -> {
                String className = className(provider, type, wanted);
                if (className == null) {
                    return null;
                }
                String internalName = className.replace('.', '/');
                dev.javabyte.model.GuestClass cls = vm.classes.find(internalName);
                if (cls == null || cls.isMissing()) {
                    // Only the sample's classes are run. A JDK or emulator class named by the
                    // table is never constructed, and a class nobody has cannot be.
                    vm.events.addOnce("own-provider-missing:" + name + type + wanted, "gap", "provider-algorithm-missing",
                            "provider", name, "engine", type, "algorithm", wanted, "class", className,
                            "note", "the provider names a class that is not among the sample's classes; "
                                    + "add its library to classpath");
                    return null;
                }
                return new SimSpiProvider.GuestService(owner, type, wanted, className, attributes(provider, type, wanted), () -> {
                    try {
                        Object made = vm.instantiate(internalName, "()V", new Object[0]);
                        vm.events.addOnce("own-provider-ran:" + name + type + wanted, "crypto", "provider-algorithm",
                                "provider", name, "engine", type, "algorithm", wanted, "class", className,
                                "note", "the sample's own implementation, run in the emulator");
                        return made;
                    } catch (dev.javabyte.vm.GuestThrow thrown) {
                        // As the JDK reports a constructor that failed.
                        Throwable cause = vm.markGuestOrigin(thrown.asThrowable());
                        if (cause instanceof InstantiationError) {
                            cause = new InstantiationException();
                        }
                        throw new java.security.NoSuchAlgorithmException("Error constructing implementation (algorithm: "
                                + wanted + ", provider: " + name + ", class: " + className + ")", cause);
                    }
                });
            });
            Object made = vm.host.invoke(ctx.owner, "getInstance", "(Ljava/lang/String;Ljava/security/Provider;)L" + ctx.owner + ';',
                    null, new Object[] {algorithm, standIn}, false);
            synchronized (this) {
                engines.put(made, provider);
            }
            return made;
        }

        /**
         * The class a provider's table names for an algorithm, or null: the entry
         * {@code Type.Algorithm}, directly or through {@code Alg.Alias.Type.Name}. Names
         * compare without regard to case, as the JDK compares them. The table is read as data.
         */
        private static String className(SimGuestProvider provider, String type, String algorithm) {
            Object direct = provider.tableValue(type + '.' + algorithm);
            if (direct == null) {
                Object alias = provider.tableValue("Alg.Alias." + type + '.' + algorithm);
                if (alias != null) {
                    direct = provider.tableValue(type + '.' + alias);
                }
            }
            if (direct == null) {
                // The same two steps, ignoring case.
                String key = tableKey(provider, type + '.' + algorithm);
                if (key == null) {
                    String aliasKey = tableKey(provider, "Alg.Alias." + type + '.' + algorithm);
                    Object alias = aliasKey == null ? null : provider.tableValue(aliasKey);
                    key = alias == null ? null : tableKey(provider, type + '.' + alias);
                }
                direct = key == null ? null : provider.tableValue(key);
            }
            return direct instanceof String text && !text.isBlank() ? text.trim() : null;
        }

        /** The table's key that equals this one ignoring case, or null. */
        private static String tableKey(SimGuestProvider provider, String wanted) {
            for (Object key : provider.tableKeys()) {
                if (key instanceof String text && text.equalsIgnoreCase(wanted)) {
                    return text;
                }
            }
            return null;
        }

        /** The attributes of an algorithm that the JDK reads when it picks a cipher's mode and padding. */
        private static Map<String, String> attributes(SimGuestProvider provider, String type, String algorithm) {
            Map<String, String> attributes = new HashMap<>();
            for (String attribute : new String[] {"SupportedModes", "SupportedPaddings"}) {
                String key = tableKey(provider, type + '.' + algorithm + ' ' + attribute);
                if (key != null && provider.tableValue(key) instanceof String value) {
                    attributes.put(attribute, value);
                }
            }
            return attributes;
        }

        private static String engineName(String owner) {
            return owner.substring(owner.lastIndexOf('/') + 1);
        }

        /**
         * The JDK's name for an algorithm asked of a third-party provider, where the two differ
         * in spelling only: BouncyCastle's {@code PKCS7Padding} is the JDK's
         * {@code PKCS5Padding}, its mode {@code NONE} the JDK's {@code ECB} for RSA, a bare
         * {@code RSA} cipher is unpadded there, and {@code HMAC-SHA256} or {@code HMAC/SHA256}
         * is {@code HmacSHA256}.
         */
        static String jdkAlgorithm(String engine, String algorithm) {
            if (algorithm == null) {
                return null;
            }
            if (engine.equals("Cipher")) {
                String[] parts = algorithm.split("/", -1);
                if (parts.length == 1 && parts[0].equalsIgnoreCase("RSA")) {
                    return "RSA/ECB/NoPadding";
                }
                if (parts.length == 3) {
                    if (parts[1].equalsIgnoreCase("NONE")) {
                        parts[1] = "ECB";
                    }
                    if (parts[2].equalsIgnoreCase("PKCS7Padding")) {
                        parts[2] = "PKCS5Padding";
                    }
                    return String.join("/", parts);
                }
                return algorithm;
            }
            if (engine.equals("Mac") || engine.equals("KeyGenerator")) {
                java.util.regex.Matcher hmac = java.util.regex.Pattern
                        .compile("(?i)hmac[-/]?(md5|sha)-?(\\d*)").matcher(algorithm);
                if (hmac.matches()) {
                    return "Hmac" + hmac.group(1).toUpperCase(java.util.Locale.ROOT) + hmac.group(2);
                }
            }
            return algorithm;
        }
    }

    // ------------------------------------------------------------------ cryptography backed by the machine

    /**
     * Security providers that are a door to the analysis machine rather than computation:
     * the Windows certificate and key store, the macOS keychain, PKCS#11 tokens and smart
     * cards, and LDAP. Through them a sample could list the user's certificates, sign with
     * the user's private keys or create key containers in the user's profile.
     */
    private static boolean machineProvider(String name) {
        String upper = name == null ? "" : name.toUpperCase(java.util.Locale.ROOT);
        return upper.startsWith("SUNMSCAPI") || upper.startsWith("SUNPKCS11") || upper.equals("APPLE")
                || upper.equals("SUNPCSC") || upper.equals("JDKLDAP");
    }

    /** Key store types that open a store of the machine or its user instead of reading a stream. */
    private static boolean machineKeyStore(String type) {
        String upper = type == null ? "" : type.toUpperCase(java.util.Locale.ROOT);
        return upper.startsWith("WINDOWS-") || upper.startsWith("KEYCHAINSTORE") || upper.equals("PKCS11") || upper.equals("DKS");
    }

    /**
     * {@code getInstance} of an engine class. Algorithms are pure computation and run for
     * real; a provider or key store type that reaches the machine is refused the way a JVM
     * without it refuses, and reported.
     */
    private static Object engine(VirtualMachine vm, CallContext ctx, OwnProviders own) throws Exception {
        boolean keyStore = ctx.owner.startsWith("java/security/KeyStore");
        String algorithm = ctx.argCount() > 0 && ctx.arg(0) instanceof String text ? text : null;
        Object provider = ctx.argCount() > 1 ? ctx.arg(1) : null;
        if (ctx.name.equals("getInstance") && ctx.argCount() == 2 && algorithm != null) {
            // A provider of the sample's own, by name once it is registered or as the object.
            SimGuestProvider sample = provider instanceof SimGuestProvider given ? given
                    : provider instanceof String text ? own.named(text) : null;
            if (sample != null) {
                return own.engine(ctx, sample, algorithm);
            }
        }
        // A provider of the sample's own is asked nothing here: its getName() may be the sample's code.
        String providerName = provider instanceof String text ? text
                : provider instanceof SimGuestProvider sample ? sample.givenName()
                : provider instanceof Provider given ? given.getName() : null;
        if ((keyStore && machineKeyStore(algorithm)) || machineProvider(providerName)) {
            String what = machineProvider(providerName) ? "provider " + providerName : "key store " + algorithm;
            vm.events.addOnce("machine-crypto:" + ctx.owner + ctx.name + what, "policy", "blocked", "kind", "machine-key-store",
                    "member", ctx.owner + '.' + ctx.name + ": " + what + " belongs to the analysis machine");
            if (provider instanceof String) {
                throw new java.security.NoSuchProviderException("no such provider: " + providerName);
            }
            throw keyStore ? new java.security.KeyStoreException(algorithm + " not found")
                    : new java.security.NoSuchAlgorithmException(algorithm + " not available");
        }
        if (provider instanceof Provider given && !(given instanceof SimProvider)
                && (given instanceof SimGuestProvider || Security.getProvider(given.getName()) != given)) {
            // The JDK would instantiate whatever class this provider's table names. The guest's
            // copies and the JVM's own providers name only the JDK's algorithms; any other
            // provider object is one the guest may have written to, so it is never used.
            vm.events.addOnce("foreign-provider:" + ctx.owner + providerName, "policy", "blocked", "kind", "provider-object",
                    "member", ctx.owner + '.' + ctx.name + ": provider " + providerName + " is not one of the JDK's");
            throw new java.security.NoSuchAlgorithmException(algorithm + " not available");
        }
        if (ctx.name.equals("getInstance") && ctx.argCount() == 1 && algorithm != null) {
            // No provider named: the JDK's, and where it has none, the sample's registered ones.
            Object ahead = own.fromRegistered(ctx, algorithm, true);
            if (ahead != null) {
                return ahead;
            }
            try {
                return own.answeredByJdk(ctx, algorithm, ctx.proceed());
            } catch (dev.javabyte.vm.GuestThrow missing) {
                if (!(missing.value instanceof java.security.GeneralSecurityException)) {
                    throw missing;
                }
                Object made = own.fromRegistered(ctx, algorithm, false);
                if (made == null) {
                    throw missing;
                }
                return made;
            }
        }
        // A builder overload that names a file to read later is refused by proceed() itself.
        return ctx.proceed();
    }

    /** Algorithm names the JDK's trust manager factories answer to. */
    private static final List<String> TRUST_ALGORITHMS = List.of("PKIX", "SunPKIX", "SunX509", "X509");

    /**
     * {@code TrustManagerFactory}: the JDK's reads the analysis machine's certificate store
     * from disk when initialised, so the guest gets {@link SimTrustManagerFactory}, which
     * trusts everything, as nothing is verified on a simulated connection. Its provider is the
     * guest's copy of the JDK's TLS provider, like every other provider the guest can hold.
     */
    private static void installTrustManagerFactory(VirtualMachine vm, StubRegistry stubs, Map<Provider, SimProvider> copies) {
        String factory = "javax/net/ssl/TrustManagerFactory";
        stubs.on(factory, "getDefaultAlgorithm", ctx -> "PKIX");
        stubs.on(factory, "getInstance", ctx -> {
            String algorithm = (String) ctx.arg(0);
            if (algorithm == null) {
                throw ctx.raise(new NullPointerException("null algorithm name"));
            }
            if (TRUST_ALGORITHMS.stream().noneMatch(algorithm::equalsIgnoreCase)) {
                throw new java.security.NoSuchAlgorithmException(algorithm + " TrustManagerFactory not available");
            }
            return new SimTrustManagerFactory(algorithm, guestProvider(vm, copies, Security.getProvider("SunJSSE")));
        });
    }

    // ------------------------------------------------------------------ URLs

    private static void installUrls(VirtualMachine vm, StubRegistry stubs) {
        // One handler per protocol: a handler's default port cannot depend on the URL.
        Map<String, SimURLStreamHandler> handlers = new HashMap<>();
        stubs.on("java/net/URL", "<init>", ctx -> {
            // The real constructor validates the arguments and throws exactly what the JDK
            // throws. Building a URL resolves nothing; the result is then rebuilt on the
            // inert handler. A handler passed by the guest is ignored: guest code cannot
            // subclass URLStreamHandler, so it can only be null.
            Object[] args = ctx.args;
            URL real = switch (ctx.desc) {
                case "(Ljava/lang/String;)V" -> new URL((String) args[0]);
                case "(Ljava/net/URL;Ljava/lang/String;)V", "(Ljava/net/URL;Ljava/lang/String;Ljava/net/URLStreamHandler;)V" ->
                        new URL(parsingContext((URL) args[0]), (String) args[1]);
                case "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V" ->
                        new URL((String) args[0], (String) args[1], (String) args[2]);
                default -> new URL((String) args[0], (String) args[1], (Integer) args[2], (String) args[3]);
            };
            return inert(vm, handlers, real);
        });
        stubs.on("java/net/URI", "toURL", ctx -> inert(vm, handlers, ((URI) ctx.receiver).toURL()));
        // URL.of(URI, URLStreamHandler), from Java 20. The handler can only be null, as above.
        stubs.on("java/net/URL", "of", ctx -> inert(vm, handlers, ((URI) ctx.arg(0)).toURL()));
        // URLs the emulator hands out itself (resource and code-source URLs) are on inert
        // handlers of their own, so both sides are rebuilt on one handler before comparing.
        stubs.on("java/net/URL", "sameFile", ctx -> ctx.arg(0) instanceof URL other
                && inert(vm, handlers, (URL) ctx.receiver).sameFile(inert(vm, handlers, other)) ? 1 : 0);
    }

    /**
     * The context to resolve a relative URL against. A {@code jar:} context is rebuilt on the
     * JDK's own jar handler first, because that handler's rules for a relative spec are its
     * own (a spec starting with {@code /} replaces the entry and keeps the archive) and the
     * inert handler has the general ones. Building the URL only parses it; the result of the
     * resolution goes back onto an inert handler like every URL the guest builds.
     */
    private static URL parsingContext(URL context) throws MalformedURLException {
        return context != null && "jar".equals(context.getProtocol()) ? new URL(context.toExternalForm()) : context;
    }

    /**
     * Rebuilds a URL on the inert handler for its protocol. The text is the JDK's own
     * canonical form, so the result has the same parts as the URL the JDK built.
     */
    static URL inert(VirtualMachine vm, Map<String, SimURLStreamHandler> handlers, URL url) throws MalformedURLException {
        SimURLStreamHandler handler = handlers.computeIfAbsent(url.getProtocol(), protocol -> new SimURLStreamHandler(protocol,
                refused -> vm.events.addOnce("url-open:" + refused.toExternalForm(), "policy", "blocked",
                        "kind", "url-open-by-jdk", "member", refused.toExternalForm())));
        return new URL(null, url.toExternalForm(), handler);
    }

    // ------------------------------------------------------------------ name resolution

    /**
     * Answers {@code getCanonicalHostName} without a reverse lookup. Every address the
     * network stubs hand out already carries a name, which is what the simulated name server
     * would answer. The name is read from {@code toString()}, which never resolves, so even an
     * address without a name cannot cause a lookup. Offline, the JDK answers with the address
     * text, as it does here.
     */
    private static String canonicalHostName(VirtualMachine vm, InetAddress address) {
        boolean offline = "offline".equals(vm.config.network.mode);
        String result = offline ? address.getHostAddress() : NetworkSimulator.nameOf(address);
        vm.events.addOnce("dns-reverse:" + address.getHostAddress(), "net", "dns-reverse",
                "address", address.getHostAddress(), "result", result);
        return result;
    }

    // ------------------------------------------------------------------ security providers

    /** The guest's copy of a real provider, made on first use and reused after. */
    private static Provider guestProvider(VirtualMachine vm, Map<Provider, SimProvider> copies, Provider real) {
        if (real == null || real instanceof SimProvider) {
            return real;
        }
        synchronized (copies) {
            return copies.computeIfAbsent(real, provider -> new SimProvider(provider, (operation, key) ->
                    vm.events.add("crypto", "provider-change", "provider", provider.getName(),
                            "operation", operation, "key", key == null ? null : String.valueOf(key))));
        }
    }
}
