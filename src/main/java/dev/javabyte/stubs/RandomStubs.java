package dev.javabyte.stubs;

import dev.javabyte.env.SimSecureRandom;
import dev.javabyte.host.CallContext;
import dev.javabyte.host.StubRegistry;
import dev.javabyte.vm.VirtualMachine;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BiConsumer;
import java.util.random.RandomGeneratorFactory;
import javax.crypto.KeyGenerator;

/**
 * Makes the sample's random numbers repeatable.
 *
 * <p>All unseeded sources are fed from one generator seeded with
 * {@code environment.randomSeed}: {@code Math.random}, {@code new Random()},
 * {@code SecureRandom}, {@code ThreadLocalRandom} and {@code UUID.randomUUID}. With the same
 * seed and {@code environment.clockStart}, two runs of a sample give the same report, which is
 * what makes "change one config value and compare" a usable way of working.
 *
 * <p>A generator the sample seeds itself, {@code new Random(42)}, is left alone: it is already
 * repeatable and its exact stream may matter to the sample (seeded string decryption is
 * common). The same holds for a {@code SHA1PRNG} the sample seeds before drawing from it,
 * the "key from a password" idiom: it gives the bytes a real JVM gives.
 *
 * <p>Randomness the JDK draws for itself is covered too: a {@code KeyGenerator},
 * {@code KeyPairGenerator}, {@code Cipher}, {@code Signature} or {@code KeyAgreement} that
 * the sample gives no random source is given the machine's own ({@link #jdkRandom}), so
 * generated keys, IVs, padding and signature nonces repeat as well. So do
 * {@code Collections.shuffle(list)}, {@code new SplittableRandom()} and the default
 * {@code RandomGenerator}s.
 *
 * <p>Not covered: the iteration order of {@code Set.of} and {@code Map.of}, which follows a
 * salt the analysis JVM picks when it starts.
 */
final class RandomStubs {

    private RandomStubs() {}

    /** Installs this class's stubs on the machine; called once per run from {@code BuiltinStubs}. */
    static void install(VirtualMachine vm) {
        Long seed = vm.config.environment.randomSeed;
        if (seed == null) {
            return; // the analyst asked for real entropy
        }
        // One master generator hands a distinct seed to each source the sample creates, in
        // creation order. Guest threads never run in parallel, so this needs no locking.
        Random master = new Random(seed);
        StubRegistry stubs = vm.stubs;

        stubs.on("java/lang/Math", "random", ctx -> master.nextDouble());
        stubs.on("java/lang/StrictMath", "random", ctx -> master.nextDouble());
        stubs.on("java/util/Random", "<init>", "()V", ctx -> new Random(master.nextLong()));

        String secure = "java/security/SecureRandom";
        // Without an algorithm name a real JVM gives a SHA1PRNG only on Windows with Java 8;
        // elsewhere the default generator mixes a seed into the system's entropy.
        boolean java8 = vm.env.properties.getProperty("java.specification.version", "1.8").startsWith("1.");
        boolean defaultIsSha1 = vm.env.windows && java8;
        String defaultName = defaultIsSha1 ? "SHA1PRNG" : vm.env.windows ? "DRBG" : "NativePRNG";
        stubs.on(secure, "<init>", ctx -> {
            SimSecureRandom random = new SimSecureRandom(master.nextLong(), defaultName, defaultIsSha1, seedReporter(vm, defaultName));
            if (ctx.argCount() == 1 && ctx.arg(0) instanceof byte[] given) {
                random.setSeed(given);
            }
            return random;
        });
        stubs.on(secure, "getInstance", ctx -> {
            String name = ctx.arg(0) instanceof String asked ? asked : defaultName;
            return new SimSecureRandom(master.nextLong(), name, name.equalsIgnoreCase("SHA1PRNG"), seedReporter(vm, name));
        });
        String strongName = vm.env.windows ? "Windows-PRNG" : "NativePRNGBlocking";
        stubs.on(secure, "getInstanceStrong", ctx -> new SimSecureRandom(master.nextLong(), strongName, false, seedReporter(vm, strongName)));
        stubs.on(secure, "getSeed", ctx -> {
            byte[] bytes = new byte[ctx.intArg(0)];
            master.nextBytes(bytes);
            return bytes;
        });

        stubs.on("java/util/UUID", "randomUUID", ctx -> {
            // The version (4) and variant bits are what make a value a valid random UUID.
            long high = (master.nextLong() & 0xFFFFFFFFFFFF0FFFL) | 0x0000000000004000L;
            long low = (master.nextLong() & 0x3FFFFFFFFFFFFFFFL) | 0x8000000000000000L;
            return new UUID(high, low);
        });

        installThreadLocalRandom(stubs, new Random(master.nextLong()));
        // Seeded apart from the master generator, so that what the sample's own sources give
        // does not depend on how many engines the JDK was left to seed.
        installJdkInternal(vm, new Random(seed ^ 0x9E3779B97F4A7C15L));
    }

    /**
     * The random source for an engine the sample gave none, or null when the analyst asked for
     * real entropy. One generator serves them all: guest code runs in a fixed order, so the
     * order in which the engines draw from it is fixed too.
     */
    static SecureRandom jdkRandom(VirtualMachine vm) {
        return JDK_RANDOM.get(vm);
    }

    /** Keyed weakly by machine: a run's generator goes when its machine does. */
    private static final Map<VirtualMachine, SecureRandom> JDK_RANDOM = Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * Performs the call the stub stands for with the machine's random source: the overload of
     * the same method that takes a {@code SecureRandom} last. A call that already names one
     * goes through unchanged, unless it names null, which the JDK reads as "use your own".
     */
    static Object proceedSeeded(CallContext ctx) {
        SecureRandom random = jdkRandom(ctx.vm);
        if (random == null) {
            return ctx.proceed();
        }
        if (ctx.desc.contains(RANDOM_PARAMETER)) {
            if (ctx.argCount() > 0 && ctx.arg(ctx.argCount() - 1) == null && ctx.desc.contains(RANDOM_PARAMETER + ")")) {
                Object[] args = ctx.args.clone();
                args[args.length - 1] = random;
                return ctx.proceedWith(args);
            }
            return ctx.proceed();
        }
        Object[] args = Arrays.copyOf(ctx.args, ctx.args.length + 1);
        args[args.length - 1] = random;
        return ctx.proceedAs(ctx.name, ctx.desc.replace(")", RANDOM_PARAMETER + ")"), args);
    }

    private static final String RANDOM_PARAMETER = "Ljava/security/SecureRandom;";

    /** The stubs for randomness that JDK code draws without the sample creating a generator. */
    private static void installJdkInternal(VirtualMachine vm, Random seeds) {
        StubRegistry stubs = vm.stubs;
        SecureRandom random = new SimSecureRandom(seeds.nextLong());
        JDK_RANDOM.put(vm, random);
        // Cipher.init is seeded from its own stub in CryptoObservers.

        // Engines that were initialised, by identity: one that was not must be before it is used.
        Set<Object> ready = Collections.newSetFromMap(new IdentityHashMap<>());
        int advertised = advertisedJava(vm);

        stubs.on("javax/crypto/KeyGenerator", "init", ctx -> {
            ready.add(ctx.receiver);
            return proceedSeeded(ctx);
        });
        stubs.on("javax/crypto/KeyGenerator", "generateKey", ctx -> {
            if (ctx.receiver instanceof KeyGenerator generator && ready.add(generator)) {
                // The size a JVM of the advertised version gives: AES keys were 128 bits by
                // default until Java 19, whatever the analysis JVM's own default is.
                if (generator.getAlgorithm().equalsIgnoreCase("AES") && advertised < 19) {
                    ctx.proceedAs("init", "(ILjava/security/SecureRandom;)V", new Object[] {128, random});
                } else {
                    ctx.proceedAs("init", "(Ljava/security/SecureRandom;)V", new Object[] {random});
                }
            }
            return ctx.proceed();
        });

        stubs.on("java/security/KeyPairGenerator", "initialize", ctx -> {
            ready.add(ctx.receiver);
            return proceedSeeded(ctx);
        });
        for (String generate : new String[] {"generateKeyPair", "genKeyPair"}) {
            stubs.on("java/security/KeyPairGenerator", generate, ctx -> {
                if (ctx.receiver instanceof KeyPairGenerator generator && !ready.contains(generator)) {
                    Integer bits = defaultKeyPairBits(generator.getAlgorithm(), advertised);
                    if (bits != null) {
                        ready.add(generator);
                        ctx.proceedAs("initialize", "(ILjava/security/SecureRandom;)V", new Object[] {bits, random});
                    }
                }
                return ctx.proceed();
            });
        }

        stubs.on("java/security/Signature", "initSign", RandomStubs::proceedSeeded);
        stubs.on("javax/crypto/KeyAgreement", "init", RandomStubs::proceedSeeded);

        stubs.on("java/util/Collections", "shuffle", "(Ljava/util/List;)V", ctx -> ctx.proceedAs("shuffle",
                "(Ljava/util/List;Ljava/util/Random;)V", new Object[] {ctx.arg(0), new Random(seeds.nextLong())}));
        stubs.on("java/util/SplittableRandom", "<init>", "()V", ctx -> new SplittableRandom(seeds.nextLong()));
        stubs.on("java/util/random/RandomGenerator", "getDefault", ctx -> RandomGeneratorFactory.getDefault().create(seeds.nextLong()));
        stubs.on("java/util/random/RandomGenerator", "of", ctx -> {
            try {
                return RandomGeneratorFactory.of(ctx.stringArg(0)).create(seeds.nextLong());
            } catch (RuntimeException unknownOrUnseedable) {
                return ctx.proceed(); // the JDK's own answer, which for an unknown name is its exception
            }
        });
        stubs.on("java/util/random/RandomGeneratorFactory", "create", "()Ljava/util/random/RandomGenerator;", ctx -> {
            try {
                return ((RandomGeneratorFactory<?>) ctx.receiver).create(seeds.nextLong());
            } catch (RuntimeException unseedable) {
                return ctx.proceed();
            }
        });
    }

    /** The major version of the Java the simulated machine claims to run: 8 for "1.8". */
    private static int advertisedJava(VirtualMachine vm) {
        String version = vm.env.properties.getProperty("java.specification.version", "1.8");
        try {
            return Integer.parseInt(version.startsWith("1.") ? version.substring(2) : version);
        } catch (NumberFormatException odd) {
            return 8;
        }
    }

    /**
     * The key size a {@code KeyPairGenerator} uses when the sample never calls
     * {@code initialize}, or null for an algorithm not listed, which then keeps the JDK's own
     * random source. Elliptic-curve keys were 256 bits by default until Java 19.
     */
    private static Integer defaultKeyPairBits(String algorithm, int advertised) {
        return switch (algorithm.toUpperCase(Locale.ROOT)) {
            case "RSA", "RSASSA-PSS", "DSA", "DH", "DIFFIEHELLMAN" -> 2048;
            case "EC" -> advertised < 19 ? 256 : 384;
            case "XDH", "X25519", "EDDSA", "ED25519" -> 255;
            case "X448", "ED448" -> 448;
            default -> null;
        };
    }

    /** Records each seed the sample gives a generator: it is often a password a key is then drawn from. */
    private static BiConsumer<byte[], Boolean> seedReporter(VirtualMachine vm, String algorithm) {
        return (bytes, fixesStream) -> {
            int max = vm.config.trace.previewLength;
            vm.events.addOnce("seed:" + algorithm + fixesStream + VirtualMachine.sha256(bytes), "crypto", "random-seed",
                    "algorithm", algorithm, "size", bytes.length,
                    "seed", HexFormat.of().formatHex(bytes, 0, Math.min(bytes.length, max))
                            + (bytes.length > max ? "...(" + bytes.length + " bytes)" : ""),
                    "outputFollowsFromSeed", fixesStream);
        };
    }

    /**
     * {@code ThreadLocalRandom} can be neither seeded nor subclassed, so its instance methods
     * are answered by the method of the same name and parameters on a seeded {@code Random}.
     * Anything {@code Random} lacks falls through to the real object.
     */
    private static void installThreadLocalRandom(StubRegistry stubs, Random seeded) {
        stubs.onClass("java/util/concurrent/ThreadLocalRandom", ctx -> {
            if (!(ctx.receiver instanceof ThreadLocalRandom)) {
                return ctx.proceed(); // the static current()
            }
            Method twin = twinOnRandom(ctx.name, ctx.args);
            if (twin == null) {
                return ctx.proceed();
            }
            try {
                return twin.invoke(seeded, ctx.args);
            } catch (InvocationTargetException e) {
                throw ctx.raise(e.getCause());
            } catch (IllegalAccessException | IllegalArgumentException e) {
                return ctx.proceed();
            }
        });
    }

    private static Method twinOnRandom(String name, Object[] args) {
        for (Method candidate : Random.class.getMethods()) {
            if (!candidate.getName().equals(name) || candidate.getParameterCount() != args.length) {
                continue;
            }
            Class<?>[] types = candidate.getParameterTypes();
            boolean fits = true;
            for (int i = 0; i < types.length && fits; i++) {
                fits = (types[i] == int.class && args[i] instanceof Integer) || (types[i] == long.class && args[i] instanceof Long)
                        || (types[i] == double.class && args[i] instanceof Double) || (types[i] == float.class && args[i] instanceof Float)
                        || (types[i] == byte[].class && args[i] instanceof byte[]);
            }
            if (fits) {
                return candidate;
            }
        }
        return null;
    }
}
