package dev.javabyte.guest;

import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.InvalidKeyException;
import java.security.Key;
import java.security.MessageDigest;
import java.security.MessageDigestSpi;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Security;
import java.security.Signature;
import java.security.SignatureSpi;
import java.security.spec.AlgorithmParameterSpec;
import javax.crypto.Cipher;
import javax.crypto.CipherSpi;
import javax.crypto.Mac;
import javax.crypto.MacSpi;
import javax.crypto.NoSuchPaddingException;
import javax.crypto.spec.SecretKeySpec;

/**
 * A security provider with algorithms of its own invention, as a sample may bring: a digest, a
 * cipher, a MAC and a signature that no JDK has, registered under made-up names and asked for
 * by name, by alias, through the provider object and with no provider named. Run on a real
 * JVM and in the emulator, the output must be the same.
 *
 * <p>Lines that start with {@code standard name} are about an algorithm the provider
 * implements differently under a name the JDK has too; the emulator matches those only with
 * {@code environment.providerCode: own}.
 */
public final class OwnAlgorithms {

    private OwnAlgorithms() {}

    /** A two-byte checksum. */
    public static final class XorDigest extends MessageDigestSpi {
        private int xor;
        private int sum;

        @Override
        protected void engineUpdate(byte input) {
            xor ^= input;
            sum += input;
        }

        @Override
        protected void engineUpdate(byte[] input, int offset, int length) {
            for (int i = 0; i < length; i++) {
                engineUpdate(input[offset + i]);
            }
        }

        @Override
        protected byte[] engineDigest() {
            byte[] result = {(byte) xor, (byte) sum};
            engineReset();
            return result;
        }

        @Override
        protected void engineReset() {
            xor = 0;
            sum = 0;
        }

        @Override
        protected int engineGetDigestLength() {
            return 2;
        }
    }

    /** Every byte xor the first byte of the key. */
    public static final class XorCipher extends CipherSpi {
        private byte key;
        private String mode = "none";
        private String padding = "none";

        @Override
        protected void engineSetMode(String mode) throws NoSuchAlgorithmException {
            if (mode.equalsIgnoreCase("BAD")) {
                throw new NoSuchAlgorithmException("bad mode");
            }
            this.mode = mode;
        }

        @Override
        protected void engineSetPadding(String padding) throws NoSuchPaddingException {
            this.padding = padding;
        }

        @Override
        protected int engineGetBlockSize() {
            return 1;
        }

        @Override
        protected int engineGetOutputSize(int inputLength) {
            return inputLength;
        }

        @Override
        protected byte[] engineGetIV() {
            return (mode + '/' + padding).getBytes(StandardCharsets.UTF_8);
        }

        @Override
        protected AlgorithmParameters engineGetParameters() {
            return null;
        }

        @Override
        protected void engineInit(int opmode, Key key, SecureRandom random) throws InvalidKeyException {
            if (key.getEncoded().length == 0) {
                throw new InvalidKeyException("empty key");
            }
            this.key = key.getEncoded()[0];
        }

        @Override
        protected void engineInit(int opmode, Key key, AlgorithmParameterSpec spec, SecureRandom random) throws InvalidKeyException {
            engineInit(opmode, key, random);
        }

        @Override
        protected void engineInit(int opmode, Key key, AlgorithmParameters parameters, SecureRandom random) throws InvalidKeyException {
            engineInit(opmode, key, random);
        }

        @Override
        protected byte[] engineUpdate(byte[] input, int offset, int length) {
            byte[] output = new byte[length];
            for (int i = 0; i < length; i++) {
                output[i] = (byte) (input[offset + i] ^ key);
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

    /** The sum of key and message, one byte. */
    public static final class SumMac extends MacSpi {
        private byte key;
        private int sum;

        @Override
        protected int engineGetMacLength() {
            return 1;
        }

        @Override
        protected void engineInit(Key key, AlgorithmParameterSpec spec) {
            this.key = key.getEncoded()[0];
            sum = this.key;
        }

        @Override
        protected void engineUpdate(byte input) {
            sum += input;
        }

        @Override
        protected void engineUpdate(byte[] input, int offset, int length) {
            for (int i = 0; i < length; i++) {
                sum += input[offset + i];
            }
        }

        @Override
        protected byte[] engineDoFinal() {
            byte[] result = {(byte) sum};
            sum = key;
            return result;
        }

        @Override
        protected void engineReset() {
            sum = key;
        }
    }

    /** A "signature" that is the message's checksum plus the key's first byte. */
    public static final class SumSignature extends SignatureSpi {
        private int secret;
        private int sum;

        @Override
        protected void engineInitVerify(PublicKey key) {
            secret = key.getEncoded()[0];
            sum = 0;
        }

        @Override
        protected void engineInitSign(PrivateKey key) {
            secret = key.getEncoded()[0];
            sum = 0;
        }

        @Override
        protected void engineUpdate(byte input) {
            sum += input;
        }

        @Override
        protected void engineUpdate(byte[] input, int offset, int length) {
            for (int i = 0; i < length; i++) {
                sum += input[offset + i];
            }
        }

        @Override
        protected byte[] engineSign() {
            return new byte[] {(byte) (sum + secret)};
        }

        @Override
        protected boolean engineVerify(byte[] signature) {
            return signature.length == 1 && signature[0] == (byte) (sum + secret);
        }

        @Override
        @Deprecated
        protected void engineSetParameter(String name, Object value) {
        }

        @Override
        @Deprecated
        protected Object engineGetParameter(String name) {
            return null;
        }
    }

    /** Fails in its constructor. */
    public static final class Failing extends MessageDigestSpi {
        public Failing() {
            throw new IllegalStateException("not today");
        }

        @Override
        protected void engineUpdate(byte input) {
        }

        @Override
        protected void engineUpdate(byte[] input, int offset, int length) {
        }

        @Override
        protected byte[] engineDigest() {
            return new byte[0];
        }

        @Override
        protected void engineReset() {
        }
    }

    /** Cannot be constructed. */
    public abstract static class Unfinished extends MessageDigestSpi {
    }

    /** Not a digest at all. */
    public static final class Unrelated {
    }

    /** A key that is its bytes. */
    static final class SumKey implements PublicKey, PrivateKey {
        private static final long serialVersionUID = 1L;
        private final byte value;

        SumKey(int value) {
            this.value = (byte) value;
        }

        @Override
        public String getAlgorithm() {
            return "SumSig";
        }

        @Override
        public String getFormat() {
            return "RAW";
        }

        @Override
        public byte[] getEncoded() {
            return new byte[] {value};
        }
    }

    static final class Homemade extends Provider {
        private static final long serialVersionUID = 1L;

        Homemade() {
            super("Homemade", 1.0, "algorithms of the sample's own");
            String prefix = OwnAlgorithms.class.getName() + '$';
            put("MessageDigest.XOR2", prefix + "XorDigest");
            put("Alg.Alias.MessageDigest.X2", "XOR2");
            put("Cipher.XorC", prefix + "XorCipher");
            put("Cipher.XorC SupportedModes", "ECB|BAD|CBC");
            put("Mac.SumMac", prefix + "SumMac");
            put("Signature.SumSig", prefix + "SumSignature");
            put("MessageDigest.Failing", prefix + "Failing");
            put("MessageDigest.Unfinished", prefix + "Unfinished");
            put("MessageDigest.Unrelated", prefix + "Unrelated");
            put("MessageDigest.MD5", prefix + "XorDigest");
        }
    }

    private interface Step {
        String run() throws Exception;
    }

    private static void step(String name, Step step) {
        try {
            System.out.println(name + " = " + step.run());
        } catch (Exception | Error e) {
            System.out.println(name + " ! " + e.getClass().getName()
                    + (e.getCause() == null ? "" : " caused by " + e.getCause().getClass().getName()));
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder();
        for (byte b : bytes) {
            text.append(String.format("%02x", b));
        }
        return text.toString();
    }

    public static void main(String[] args) throws Exception {
        Provider provider = new Homemade();
        byte[] message = "hello".getBytes(StandardCharsets.UTF_8);
        SecretKeySpec key = new SecretKeySpec(new byte[] {7}, "XorC");

        step("by name before registering", () -> hex(MessageDigest.getInstance("XOR2", "Homemade").digest(message)));
        step("no provider before registering", () -> hex(MessageDigest.getInstance("XOR2").digest(message)));
        step("by object before registering", () -> hex(MessageDigest.getInstance("XOR2", provider).digest(message)));
        System.out.println("registered = " + (Security.addProvider(provider) > 0));
        try {
            step("digest by name", () -> {
                MessageDigest digest = MessageDigest.getInstance("XOR2", "Homemade");
                return hex(digest.digest(message)) + ' ' + digest.getAlgorithm() + ' ' + digest.getProvider().getName()
                        + ' ' + digest.getDigestLength() + ' ' + (digest.getProvider() == provider);
            });
            step("digest in lower case", () -> hex(MessageDigest.getInstance("xor2", "Homemade").digest(message)));
            step("digest by alias", () -> hex(MessageDigest.getInstance("X2", "Homemade").digest(message)));
            step("digest with no provider named", () -> {
                MessageDigest digest = MessageDigest.getInstance("XOR2");
                digest.update(message, 0, 2);
                digest.update(message[2]);
                digest.update(message, 3, 2);
                return hex(digest.digest()) + ' ' + digest.getProvider().getName();
            });
            step("digest listed", () -> String.valueOf(Security.getAlgorithms("MessageDigest").contains("XOR2")));
            step("cipher by name", () -> {
                Cipher cipher = Cipher.getInstance("XorC", "Homemade");
                cipher.init(Cipher.ENCRYPT_MODE, key);
                byte[] hidden = cipher.doFinal(message);
                cipher.init(Cipher.DECRYPT_MODE, key);
                return hex(hidden) + ' ' + new String(cipher.doFinal(hidden), StandardCharsets.UTF_8) + ' ' + cipher.getAlgorithm()
                        + ' ' + cipher.getProvider().getName() + ' ' + new String(cipher.getIV(), StandardCharsets.UTF_8);
            });
            step("cipher by transformation", () -> {
                Cipher cipher = Cipher.getInstance("XorC/CBC/OddPadding");
                cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(new byte[] {1}, "XorC"));
                return hex(cipher.update(message)) + hex(cipher.doFinal()) + ' ' + cipher.getBlockSize() + ' ' + cipher.getOutputSize(9)
                        + ' ' + new String(cipher.getIV(), StandardCharsets.UTF_8);
            });
            step("cipher mode the cipher refuses", () -> Cipher.getInstance("XorC/BAD/NoPadding", "Homemade").getAlgorithm());
            step("cipher mode the provider does not list", () -> Cipher.getInstance("XorC/GCM/NoPadding", "Homemade").getAlgorithm());
            step("cipher with a key it refuses", () -> {
                Cipher cipher = Cipher.getInstance("XorC", provider);
                cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(new byte[] {0}, 0, 1, "XorC") {
                    private static final long serialVersionUID = 1L;

                    @Override
                    public byte[] getEncoded() {
                        return new byte[0];
                    }
                });
                return "accepted";
            });
            step("mac by object", () -> {
                Mac mac = Mac.getInstance("SumMac", provider);
                mac.init(new SecretKeySpec(new byte[] {3}, "SumMac"));
                mac.update(message);
                return hex(mac.doFinal()) + ' ' + mac.getMacLength() + ' ' + mac.getAlgorithm();
            });
            step("signature", () -> {
                Signature signer = Signature.getInstance("SumSig", "Homemade");
                signer.initSign(new SumKey(5));
                signer.update(message);
                byte[] signature = signer.sign();
                Signature verifier = Signature.getInstance("SumSig", "Homemade");
                verifier.initVerify(new SumKey(5));
                verifier.update(message);
                boolean good = verifier.verify(signature);
                verifier.initVerify(new SumKey(6));
                verifier.update(message);
                return hex(signature) + ' ' + good + ' ' + verifier.verify(signature) + ' ' + signer.getProvider().getName();
            });
            step("constructor that fails", () -> hex(MessageDigest.getInstance("Failing", "Homemade").digest(message)));
            step("abstract class", () -> hex(MessageDigest.getInstance("Unfinished", "Homemade").digest(message)));
            step("class of another kind", () -> hex(MessageDigest.getInstance("Unrelated", "Homemade").digest(message)));
            step("no such algorithm", () -> hex(MessageDigest.getInstance("Nothing", "Homemade").digest(message)));
            step("no such algorithm, no provider named", () -> hex(MessageDigest.getInstance("Nothing").digest(message)));
            step("digest name asked of the mac engine", () -> Mac.getInstance("XOR2", "Homemade").getAlgorithm());
            step("standard name, the provider's own", () -> hex(MessageDigest.getInstance("MD5", "Homemade").digest(message)));
            step("the JDK's by default", () -> hex(MessageDigest.getInstance("MD5").digest(message)));
            provider.put("MessageDigest.Late", OwnAlgorithms.class.getName() + "$XorDigest");
            step("added later", () -> hex(MessageDigest.getInstance("Late").digest(message)));
            provider.remove("MessageDigest.Late");
            step("taken out again", () -> hex(MessageDigest.getInstance("Late", "Homemade").digest(message)));
        } finally {
            Security.removeProvider("Homemade");
        }
        step("after removal", () -> hex(MessageDigest.getInstance("XOR2").digest(message)));
        step("after removal, by object", () -> hex(MessageDigest.getInstance("XOR2", provider).digest(message)));
    }
}
