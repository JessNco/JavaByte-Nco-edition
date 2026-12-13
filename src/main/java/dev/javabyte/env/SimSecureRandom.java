package dev.javabyte.env;

import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Random;
import java.util.function.BiConsumer;

/**
 * A {@link SecureRandom} whose output is a repeatable function of a seed.
 *
 * <p>It is the opposite of secure on purpose. The sample's random choices (file names, bot
 * identifiers, session keys, padding) end up in the report; drawing them from real entropy
 * would make two runs of the same sample differ for no reason an analyst cares about.
 *
 * <p>One case must give exactly what a real JVM gives. A {@code SHA1PRNG} that is seeded
 * before anything is drawn from it produces a stream fixed by that seed alone, and samples
 * use that to turn a password into a key ({@code KeyGenerator.init(128, seededRandom)}). Such
 * an object hands over to the JDK's own {@code SHA1PRNG}, which then takes nothing from the
 * analysis machine: it only gathers entropy when asked for bytes before it has a seed.
 *
 * <p>Every way of drawing numbers from a {@code SecureRandom} ends in {@link #nextBytes}, so
 * overriding that method and the seeding methods is enough.
 */
public final class SimSecureRandom extends SecureRandom {

    private static final long serialVersionUID = 1L;

    /** Null while the superclass constructor runs, which already calls {@link #setSeed(long)}. */
    private final Random source;
    /** Whether a real JVM's object of this kind is a {@code SHA1PRNG}, whose seed fixes its stream. */
    private final boolean seedFixesStream;
    private final String algorithm;
    /** Told of each seed the sample gives, and whether the stream now follows from it alone. */
    private final transient BiConsumer<byte[], Boolean> onSeed;
    /** The JDK's {@code SHA1PRNG}, once the sample has seeded this object before drawing from it. */
    private transient SecureRandom seeded;
    /** True once bytes have come from {@link #source}; a later seed then only adds to a stream nobody can repeat. */
    private boolean drawn;

    /** A generator that ignores the sample's seeds, as one fed by a real JVM's entropy in effect does. */
    public SimSecureRandom(long seed) {
        this(seed, "SHA1PRNG", false, null);
    }

    /**
     * @param algorithm       the algorithm name a real JVM's object would report
     * @param seedFixesStream true where a real JVM would give a {@code SHA1PRNG}
     * @param onSeed          called with each seed the sample sets and whether the output now follows from it; may be null
     */
    public SimSecureRandom(long seed, String algorithm, boolean seedFixesStream, BiConsumer<byte[], Boolean> onSeed) {
        this.source = new Random(seed);
        this.algorithm = algorithm;
        this.seedFixesStream = seedFixesStream;
        this.onSeed = onSeed;
    }

    @Override
    public void nextBytes(byte[] bytes) {
        if (seeded != null) {
            seeded.nextBytes(bytes);
            return;
        }
        drawn = true;
        source.nextBytes(bytes);
    }

    /** Always from the repeatable source: the JDK's generator would answer this from the machine's entropy. */
    @Override
    public byte[] generateSeed(int numBytes) {
        byte[] seed = new byte[numBytes];
        source.nextBytes(seed);
        return seed;
    }

    @Override
    public void setSeed(long seed) {
        if (source == null || seed == 0) {
            return; // the superclass constructor's call; the JDK ignores a zero seed too
        }
        byte[] bytes = new byte[8];
        // The same bytes the JDK makes of a long seed: lowest byte first.
        for (int i = 0; i < 8; i++, seed >>= 8) {
            bytes[i] = (byte) seed;
        }
        setSeed(bytes);
    }

    @Override
    public void setSeed(byte[] seed) {
        if (source == null || seed == null) {
            return;
        }
        if (seeded == null && seedFixesStream && !drawn) {
            try {
                seeded = SecureRandom.getInstance("SHA1PRNG");
            } catch (NoSuchAlgorithmException absent) {
                // Every JDK has it; without it the seed is ignored, as for the other kinds.
            }
        }
        if (seeded != null) {
            seeded.setSeed(seed);
        }
        // Otherwise ignored: the seed only adds to a stream that is already not repeatable on a real JVM.
        if (onSeed != null) {
            onSeed.accept(seed.clone(), seeded != null);
        }
    }

    @Override
    public String getAlgorithm() {
        return algorithm;
    }

    @Override
    public String toString() {
        return algorithm;
    }
}
