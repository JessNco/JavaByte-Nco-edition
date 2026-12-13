package dev.javabyte.stubs;

import dev.javabyte.env.SimSecureRandom;
import dev.javabyte.host.StubRegistry;
import dev.javabyte.vm.VirtualMachine;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.HexFormat;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BiConsumer;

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
 * <p>Not covered: randomness the JDK draws internally, such as a {@code KeyGenerator} or a
 * cipher choosing its own IV without being given a random source.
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
