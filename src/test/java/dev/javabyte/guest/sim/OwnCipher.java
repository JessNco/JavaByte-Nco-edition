package dev.javabyte.guest.sim;

import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.Key;
import java.security.MessageDigest;
import java.security.MessageDigestSpi;
import java.security.NoSuchAlgorithmException;
import java.security.Provider;
import java.security.SecureRandom;
import java.security.Security;
import java.security.spec.AlgorithmParameterSpec;
import javax.crypto.Cipher;
import javax.crypto.CipherSpi;
import javax.crypto.spec.SecretKeySpec;

/**
 * Simulated sample that hides its server address behind algorithms no JDK has, the way samples
 * with a bundled BouncyCastle use Twofish or RIPEMD160: its provider implements a digest and a
 * stream cipher of its own, and the address only comes out if that code really runs. The
 * provider's table also names classes that are not the sample's, which must never be
 * constructed.
 */
public final class OwnCipher {

    /** Stands for a digest the JDK lacks: a 4-byte rolling hash. */
    public static final class RollingDigest extends MessageDigestSpi {
        private int state = 0x5bd1e995;

        @Override
        protected void engineUpdate(byte input) {
            state = (state ^ input) * 0x01000193;
        }

        @Override
        protected void engineUpdate(byte[] input, int offset, int length) {
            for (int i = 0; i < length; i++) {
                engineUpdate(input[offset + i]);
            }
        }

        @Override
        protected byte[] engineDigest() {
            byte[] result = {(byte) (state >>> 24), (byte) (state >>> 16), (byte) (state >>> 8), (byte) state};
            engineReset();
            return result;
        }

        @Override
        protected void engineReset() {
            state = 0x5bd1e995;
        }
    }

    /** Stands for a cipher the JDK lacks: a key stream from a linear generator seeded by the key. */
    public static final class StreamCipher extends CipherSpi {
        private int state;

        @Override
        protected void engineSetMode(String mode) {
        }

        @Override
        protected void engineSetPadding(String padding) {
        }

        @Override
        protected int engineGetBlockSize() {
            return 0;
        }

        @Override
        protected int engineGetOutputSize(int inputLength) {
            return inputLength;
        }

        @Override
        protected byte[] engineGetIV() {
            return null;
        }

        @Override
        protected AlgorithmParameters engineGetParameters() {
            return null;
        }

        @Override
        protected void engineInit(int opmode, Key key, SecureRandom random) {
            byte[] bytes = key.getEncoded();
            state = (bytes[0] & 0xff) << 24 | (bytes[1] & 0xff) << 16 | (bytes[2] & 0xff) << 8 | (bytes[3] & 0xff);
        }

        @Override
        protected void engineInit(int opmode, Key key, AlgorithmParameterSpec spec, SecureRandom random) {
            engineInit(opmode, key, random);
        }

        @Override
        protected void engineInit(int opmode, Key key, AlgorithmParameters parameters, SecureRandom random) {
            engineInit(opmode, key, random);
        }

        @Override
        protected byte[] engineUpdate(byte[] input, int offset, int length) {
            byte[] output = new byte[length];
            for (int i = 0; i < length; i++) {
                state = state * 1103515245 + 12345;
                output[i] = (byte) (input[offset + i] ^ (state >>> 16));
            }
            return output;
        }

        @Override
        protected int engineUpdate(byte[] input, int offset, int length, byte[] output, int outputOffset) {
            System.arraycopy(engineUpdate(input, offset, length), 0, output, outputOffset, length);
            return length;
        }

        @Override
        protected byte[] engineDoFinal(byte[] input, int offset, int length) {
            return input == null ? new byte[0] : engineUpdate(input, offset, length);
        }

        @Override
        protected int engineDoFinal(byte[] input, int offset, int length, byte[] output, int outputOffset) {
            return engineUpdate(input, offset, length, output, outputOffset);
        }
    }

    static final class BundledProvider extends Provider {
        private static final long serialVersionUID = 1L;

        BundledProvider() {
            super("BC", 1.78, "bundled provider");
            put("MessageDigest.ROLLING32", OwnCipher.class.getName() + "$RollingDigest");
            put("Alg.Alias.MessageDigest.1.3.36.3.2.9", "ROLLING32");
            put("Cipher.LCG", OwnCipher.class.getName() + "$StreamCipher");
            // Classes that are not the sample's: of the JDK, of the analysis tool, of nobody.
            put("MessageDigest.JdkOwned", "sun.security.provider.MD5");
            put("MessageDigest.ToolOwned", "dev.javabyte.cli.Main");
            put("MessageDigest.Nobody", "bundled.GoneSpi");
        }
    }

    /** "http://c2.owncipher.test/gate" under LCG with the ROLLING32 hash of "s3cret" as key. */
    private static final int[] HIDDEN = hidden();

    private static int[] hidden() {
        // Packed here by the same arithmetic, so the fixture carries no opaque constant.
        byte[] plain = "http://c2.owncipher.test/gate".getBytes(StandardCharsets.UTF_8);
        int hash = 0x5bd1e995;
        for (byte b : "s3cret".getBytes(StandardCharsets.UTF_8)) {
            hash = (hash ^ b) * 0x01000193;
        }
        int state = hash;
        int[] packed = new int[plain.length];
        for (int i = 0; i < plain.length; i++) {
            state = state * 1103515245 + 12345;
            packed[i] = (plain[i] ^ (state >>> 16)) & 0xff;
        }
        return packed;
    }

    public static void main(String[] args) throws Exception {
        Security.addProvider(new BundledProvider());

        byte[] keyBytes = MessageDigest.getInstance("1.3.36.3.2.9", "BC").digest("s3cret".getBytes(StandardCharsets.UTF_8));
        Cipher cipher = Cipher.getInstance("LCG/ECB/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keyBytes, "LCG"));
        byte[] hidden = new byte[HIDDEN.length];
        for (int i = 0; i < hidden.length; i++) {
            hidden[i] = (byte) HIDDEN[i];
        }
        String server = new String(cipher.doFinal(hidden), StandardCharsets.UTF_8);
        System.out.println("config: " + server + " (cipher of " + cipher.getProvider().getName() + ')');

        for (String name : new String[] {"JdkOwned", "ToolOwned", "Nobody", "Whirlpool"}) {
            try {
                MessageDigest.getInstance(name, "BC");
                System.out.println(name + " present");
            } catch (NoSuchAlgorithmException e) {
                System.out.println("no " + name);
            }
        }

        try (InputStream in = new URL(server).openStream()) {
            System.out.println("orders: " + new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }
}
