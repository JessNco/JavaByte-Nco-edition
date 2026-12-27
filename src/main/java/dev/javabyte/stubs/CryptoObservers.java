package dev.javabyte.stubs;

import dev.javabyte.env.SimCipherInputStream;
import dev.javabyte.env.SimCipherOutputStream;
import dev.javabyte.host.CallContext;
import dev.javabyte.vm.Values;
import dev.javabyte.vm.VirtualMachine;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.security.Key;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.Map;
import java.util.WeakHashMap;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.ChaCha20ParameterSpec;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.PBEParameterSpec;

/**
 * Observers on the JDK's cryptography. The real code still runs, since it is pure computation;
 * these stubs only record keys, IVs, inputs and results as they pass.
 *
 * <p>This is what turns encrypted configuration and payloads into plain findings: the sample
 * supplies its own key and the emulator writes it down. Key derivations, hashes and MACs are
 * recorded too, because samples derive their keys with them: a password, salt and iteration
 * count, or the text a key is the hash of, is often the finding that unlocks everything else.
 *
 * <p>Keys, key derivations, wrapped keys and final cipher output (including what is read
 * through a {@code CipherInputStream} or written through a {@code CipherOutputStream}) are
 * always recorded. Hashes, MACs and
 * partial cipher output can be produced without end (a hand-written key stretching loop, a
 * large file decrypted in blocks), so they draw on a {@link Budget} that leaves most of the
 * category free for the rest.
 */
final class CryptoObservers {

    private CryptoObservers() {}

    /** Installs this class's stubs on the machine; called once per run from {@code BuiltinStubs}. */
    static void install(VirtualMachine vm) {
        Budget budget = new Budget(Math.max(1, vm.config.limits.maxEventsPerCategory / 4));
        Plaintexts plaintexts = new Plaintexts();
        vm.stubs.on("javax/crypto/Cipher", "init", ctx -> recordInit(ctx, plaintexts));
        vm.stubs.on("javax/crypto/Cipher", "doFinal", ctx -> recordOutput(ctx, null, plaintexts));
        vm.stubs.on("javax/crypto/Cipher", "update", ctx -> recordOutput(ctx, budget, plaintexts));
        vm.stubs.on("javax/crypto/Cipher", "updateAAD", ctx -> recordAad(ctx, budget));
        vm.stubs.on("javax/crypto/SecretKeyFactory", "generateSecret", CryptoObservers::recordDerivation);
        vm.stubs.on("javax/crypto/CipherInputStream", "<init>", CryptoObservers::recordingStream);
        vm.stubs.on("javax/crypto/CipherOutputStream", "<init>", ctx -> recordingOutputStream(ctx, plaintexts));
        vm.stubs.on("javax/crypto/Cipher", "wrap", CryptoObservers::recordWrap);
        vm.stubs.on("javax/crypto/Cipher", "unwrap", CryptoObservers::recordWrap);

        Inputs inputs = new Inputs(budget);
        for (String owner : new String[] {"java/security/MessageDigest", "javax/crypto/Mac"}) {
            vm.stubs.on(owner, "update", ctx -> inputs.update(ctx));
            vm.stubs.on(owner, "reset", ctx -> {
                inputs.forget(ctx.receiver);
                return ctx.proceed();
            });
        }
        vm.stubs.on("java/security/MessageDigest", "digest", ctx -> inputs.finish(ctx, "digest"));
        vm.stubs.on("javax/crypto/Mac", "doFinal", ctx -> inputs.finish(ctx, "mac"));
        vm.stubs.on("javax/crypto/Mac", "init", ctx -> {
            inputs.forget(ctx.receiver);
            inputs.keys.remove(ctx.receiver); // not the last key's, should this one have no encoding
            Object result = ctx.proceed();
            if (ctx.arg(0) instanceof Key key && key.getEncoded() != null) {
                inputs.keys.put(ctx.receiver, HexFormat.of().formatHex(key.getEncoded()));
            }
            return result;
        });
    }

    /**
     * {@code Cipher.init}: the key, the IV or nonce, and for a password-based cipher the salt and
     * iteration count that turn the password into the key. The IV is asked of the cipher
     * itself once it is initialised, which covers every way of supplying one: a parameter
     * spec of any kind, an {@code AlgorithmParameters} object, or none at all, when the
     * cipher makes its own and the sample sends it along with the data.
     */
    private static Object recordInit(CallContext ctx, Plaintexts plaintexts) {
        VirtualMachine vm = ctx.vm;
        // With the machine's random source where the sample names none, so that an IV or
        // padding the cipher makes up is the same in every run.
        Object result = RandomStubs.proceedSeeded(ctx);
        Cipher cipher = (Cipher) ctx.receiver;
        String key = ctx.argCount() > 1 && ctx.arg(1) instanceof Key k && k.getEncoded() != null
                ? HexFormat.of().formatHex(k.getEncoded()) : null;
        byte[] ivBytes = cipher.getIV();
        String iv = ivBytes == null ? null : HexFormat.of().formatHex(ivBytes);
        Object spec = ctx.argCount() > 2 ? ctx.arg(2) : null;
        // Opmode 1 is ENCRYPT_MODE, 2 is DECRYPT_MODE.
        String mode = switch (ctx.intArg(0)) {
            case Cipher.ENCRYPT_MODE -> "encrypt";
            case Cipher.DECRYPT_MODE -> "decrypt";
            case Cipher.WRAP_MODE -> "wrap";
            case Cipher.UNWRAP_MODE -> "unwrap";
            default -> "mode " + ctx.intArg(0);
        };
        plaintexts.started(cipher, ctx.intArg(0) == Cipher.ENCRYPT_MODE);
        if (spec instanceof PBEParameterSpec pbe) {
            // A password-based cipher: the key above is the password, and the real key
            // comes from it with this salt and iteration count.
            String salt = HexFormat.of().formatHex(pbe.getSalt());
            vm.events.addOnce(cipher.getAlgorithm() + key + iv + mode + salt + pbe.getIterationCount(), "crypto", "cipher-init",
                    "algorithm", cipher.getAlgorithm(), "mode", mode, "key", key, "iv", iv,
                    "salt", salt, "iterations", pbe.getIterationCount());
            return result;
        }
        // What decryption needs besides key and IV: the length of a GCM tag, and the block
        // counter a ChaCha20 stream starts from.
        Integer tagBits = spec instanceof GCMParameterSpec gcm ? gcm.getTLen() : gcmTagBits(cipher);
        Integer counter = spec instanceof ChaCha20ParameterSpec chacha ? chacha.getCounter() : null;
        vm.events.addOnce(cipher.getAlgorithm() + key + iv + mode + tagBits + counter, "crypto", "cipher-init",
                "algorithm", cipher.getAlgorithm(), "mode", mode, "key", key, "iv", iv,
                "tagBits", tagBits, "counter", counter);
        return result;
    }

    /** The tag length of a GCM cipher that was given its parameters in another form than the spec; null for any other. */
    private static Integer gcmTagBits(Cipher cipher) {
        if (!cipher.getAlgorithm().toUpperCase(java.util.Locale.ROOT).contains("GCM")) {
            return null;
        }
        try {
            return cipher.getParameters().getParameterSpec(GCMParameterSpec.class).getTLen();
        } catch (java.security.GeneralSecurityException | RuntimeException notGcm) {
            return null;
        }
    }

    /**
     * {@code Cipher.updateAAD}: the additional data a GCM or ChaCha20-Poly1305 message is
     * authenticated with. It is not in the output, and decryption fails without it.
     */
    private static Object recordAad(CallContext ctx, Budget budget) {
        byte[] data = Plaintexts.input(ctx);
        Object result = ctx.proceed();
        if (data != null && data.length > 0) {
            budget.record(ctx.vm, "aad:" + VirtualMachine.sha256(data), "cipher-aad",
                    "algorithm", ((Cipher) ctx.receiver).getAlgorithm(), "size", data.length,
                    "preview", Values.preview(data, previewLength(ctx)));
        }
        return result;
    }

    /**
     * What each encrypting cipher has been given since it was initialised or last finished, up
     * to the preview length: the data a sample is about to send or to hold to ransom, which is
     * otherwise seen only as ciphertext. Nothing is kept for a decrypting cipher, whose input
     * is the ciphertext and whose output is already the finding. Kept weakly, like
     * {@link Inputs}.
     */
    private static final class Plaintexts {
        private final Map<Object, Inputs.Feed> feeds = Collections.synchronizedMap(new WeakHashMap<>());

        /** {@code init}: earlier input belongs to an earlier message, and only encryption is followed. */
        void started(Cipher cipher, boolean encrypting) {
            feeds.remove(cipher);
            if (encrypting) {
                feeds.put(cipher, new Inputs.Feed());
            }
        }

        /**
         * The input bytes of an {@code update}, {@code doFinal} or {@code updateAAD} call, or
         * null if the call carries none or its arguments are not valid (the JDK then throws).
         * A lone array with one number after it is {@code doFinal(output, offset)}: no input.
         */
        static byte[] input(CallContext ctx) {
            if (ctx.argCount() >= 1 && ctx.arg(0) instanceof ByteBuffer buffer) {
                ByteBuffer copy = buffer.duplicate();
                byte[] data = new byte[copy.remaining()];
                copy.get(data);
                return data;
            }
            if (ctx.argCount() == 0 || !(ctx.arg(0) instanceof byte[] data)) {
                return null;
            }
            if (ctx.argCount() == 1) {
                return data;
            }
            if (ctx.argCount() < 3 || !(ctx.arg(1) instanceof Integer) || !(ctx.arg(2) instanceof Integer)) {
                return null;
            }
            int offset = ctx.intArg(1);
            int length = ctx.intArg(2);
            return offset < 0 || length < 0 || length > data.length - offset
                    ? null : Arrays.copyOfRange(data, offset, offset + length);
        }

        boolean encrypting(Cipher cipher) {
            return feeds.containsKey(cipher);
        }

        /** Adds one call's input; returns it if this cipher is encrypting, else null. */
        byte[] add(CallContext ctx, byte[] data) {
            Inputs.Feed feed = feeds.get(ctx.receiver);
            if (feed == null || data == null) {
                return null;
            }
            int room = Math.max(0, Math.min(data.length, previewLength(ctx) - feed.kept.size()));
            feed.kept.write(data, 0, room);
            feed.size += data.length;
            return data;
        }

        /** {@code doFinal}: everything this message was made of, as a preview; the next starts empty. */
        String finished(CallContext ctx) {
            Inputs.Feed feed = feeds.get(ctx.receiver);
            if (feed == null) {
                return null;
            }
            feeds.put(ctx.receiver, new Inputs.Feed());
            byte[] kept = feed.kept.toByteArray();
            return feed.size == 0 ? null
                    : Values.preview(kept, kept.length) + (feed.size > kept.length ? "...(" + feed.size + " bytes)" : "");
        }
    }

    /** {@code trace.previewLength}: how many characters or bytes of a value an event shows. */
    private static int previewLength(CallContext ctx) {
        return ctx.vm.config.trace.previewLength;
    }

    /**
     * A share of the crypto category for records a sample can produce without end. When it is
     * used up, one {@code crypto.not-recorded} event says so and the rest go unrecorded, which
     * also lets a loop that only hashes be recognised as a silent loop.
     */
    private static final class Budget {
        private final int limit;
        private int used;

        Budget(int limit) {
            this.limit = limit;
        }

        boolean spent() {
            return used >= limit;
        }

        /** Records the event unless the budget is spent; a repeat of an earlier event costs nothing. */
        void record(VirtualMachine vm, String dedupeKey, String action, Object... keyValues) {
            if (spent() || !vm.events.addOnce(dedupeKey, "crypto", action, keyValues)) {
                return;
            }
            if (++used == limit) {
                vm.events.add("crypto", "not-recorded", "after", limit,
                        "note", "further hashes, MACs and partial cipher output are not recorded; "
                                + "keys, key derivations and final cipher output still are");
            }
        }
    }

    /**
     * The result of {@code Cipher.doFinal}, or of {@code Cipher.update} when {@code partial} is
     * given: one block of a longer stream, marked as such and counted against that budget.
     * When the cipher is encrypting, the event also has {@code input}: the plaintext, for
     * {@code doFinal} all of it since the message began, for {@code update} that call's part.
     * The forms that fill the caller's array or buffer and return a count are recorded like
     * those that return the bytes.
     */
    private static Object recordOutput(CallContext ctx, Budget partial, Plaintexts plaintexts) {
        byte[] given = Plaintexts.input(ctx);
        // The output buffer's position moves as it is filled, so where the output starts is noted first.
        ByteBuffer filled = ctx.argCount() == 2 && ctx.arg(1) instanceof ByteBuffer buffer ? buffer.duplicate() : null;
        Object result = ctx.proceed(); // invalid arguments throw here, before anything is kept
        byte[] plain = plaintexts.add(ctx, given);
        String input = partial == null ? plaintexts.finished(ctx)
                : plain == null || plain.length == 0 ? null : Values.preview(plain, previewLength(ctx));
        byte[] output = written(ctx, result, filled);
        if (output != null && output.length > 0) {
            String algorithm = ((Cipher) ctx.receiver).getAlgorithm();
            String preview = Values.preview(output, previewLength(ctx));
            if (partial == null) {
                ctx.vm.events.addOnce("out:" + VirtualMachine.sha256(output), "crypto", "cipher-output",
                        "algorithm", algorithm, "size", output.length, "preview", preview, "input", input);
            } else if (!partial.spent()) {
                partial.record(ctx.vm, "part:" + VirtualMachine.sha256(output), "cipher-output",
                        "algorithm", algorithm, "size", output.length, "preview", preview, "partial", true,
                        "input", input);
            }
        }
        return result;
    }

    /**
     * What a {@code doFinal} or {@code update} call produced: the array it returned, or the
     * part of the caller's array or buffer it filled, which the returned count gives the
     * length of. Null when there is nothing, or the arguments are not of a known form.
     *
     * @param filled a duplicate of the output buffer taken before the call, or null
     */
    private static byte[] written(CallContext ctx, Object result, ByteBuffer filled) {
        if (result instanceof byte[] returned) {
            return returned;
        }
        if (!(result instanceof Integer count) || count <= 0) {
            return null;
        }
        if (filled != null) {
            if (count > filled.remaining()) {
                return null;
            }
            byte[] output = new byte[count];
            filled.get(output);
            return output;
        }
        // doFinal(output, offset); (input, offset, length, output); (input, offset, length, output, offset)
        int at = ctx.argCount() == 2 ? 0 : ctx.argCount() == 4 || ctx.argCount() == 5 ? 3 : -1;
        if (at < 0 || !(ctx.arg(at) instanceof byte[] output)) {
            return null;
        }
        int offset = ctx.argCount() == 4 ? 0 : ctx.arg(at + 1) instanceof Integer given ? given : -1;
        return offset < 0 || count > output.length - offset ? null : Arrays.copyOfRange(output, offset, offset + count);
    }

    /**
     * {@code new CipherOutputStream(out, cipher)}: the same stream, which also reports what
     * the cipher passed on to {@code out} as one {@code cipher-output} event marked
     * {@code stream}, once the stream is closed. For an encrypting cipher the event also has
     * {@code input}, the plaintext the sample wrote.
     */
    private static Object recordingOutputStream(CallContext ctx, Plaintexts plaintexts) {
        if (ctx.argCount() != 2 || !(ctx.arg(0) instanceof OutputStream out) || !(ctx.arg(1) instanceof Cipher cipher)) {
            return ctx.proceed(); // nothing to write to; the JDK's constructor says what is wrong
        }
        VirtualMachine vm = ctx.vm;
        return new SimCipherOutputStream(out, cipher, previewLength(ctx), (writtenStart, written, producedStart, produced) -> {
            String preview = Values.preview(producedStart, producedStart.length)
                    + (produced > producedStart.length ? "...(" + produced + " bytes)" : "");
            String input = !plaintexts.encrypting(cipher) || written == 0 ? null
                    : Values.preview(writtenStart, writtenStart.length) + (written > writtenStart.length ? "...(" + written + " bytes)" : "");
            vm.events.addOnce("stream-out:" + produced + VirtualMachine.sha256(producedStart), "crypto", "cipher-output",
                    "algorithm", cipher.getAlgorithm(), "size", produced, "preview", preview, "stream", true, "input", input);
        });
    }

    /**
     * {@code Cipher.wrap} and {@code Cipher.unwrap}: the key that was protected and its wrapped
     * form. A session key sent to the server under its public key, or received and unwrapped,
     * is the key the rest of the traffic is read with.
     */
    private static Object recordWrap(CallContext ctx) {
        Object result = ctx.proceed();
        boolean wrapping = ctx.name.equals("wrap");
        Object keyObject = wrapping ? ctx.arg(0) : result;
        Object wrappedObject = wrapping ? result : ctx.arg(0);
        if (keyObject instanceof Key key && wrappedObject instanceof byte[] wrapped && ctx.receiver instanceof Cipher cipher) {
            byte[] encoded = key.getEncoded();
            ctx.vm.events.addOnce(ctx.name + VirtualMachine.sha256(wrapped), "crypto", wrapping ? "key-wrap" : "key-unwrap",
                    "algorithm", cipher.getAlgorithm(), "keyAlgorithm", key.getAlgorithm(),
                    "key", encoded == null ? null : hex(encoded, previewLength(ctx)),
                    "wrapped", hex(wrapped, previewLength(ctx)), "size", wrapped.length);
        }
        return result;
    }

    /**
     * {@code new CipherInputStream(in, cipher)}: the same stream, which also reports what was
     * read from it as one {@code cipher-output} event marked {@code stream}. The cipher is
     * called from inside the JDK's stream, where the observers above see nothing.
     */
    private static Object recordingStream(CallContext ctx) {
        if (ctx.argCount() != 2 || !(ctx.arg(0) instanceof InputStream in) || !(ctx.arg(1) instanceof Cipher cipher)) {
            return ctx.proceed(); // nothing to read from; the JDK's constructor says what is wrong
        }
        VirtualMachine vm = ctx.vm;
        return new SimCipherInputStream(in, cipher, previewLength(ctx), (start, size) -> {
            String preview = Values.preview(start, start.length) + (size > start.length ? "...(" + size + " bytes)" : "");
            vm.events.addOnce("stream:" + size + VirtualMachine.sha256(start), "crypto", "cipher-output",
                    "algorithm", cipher.getAlgorithm(), "size", size, "preview", preview, "stream", true);
        });
    }

    /** {@code SecretKeyFactory.generateSecret} with a password-based spec, such as PBKDF2. */
    private static Object recordDerivation(CallContext ctx) {
        Object result = ctx.proceed();
        if (ctx.arg(0) instanceof PBEKeySpec spec && spec.getPassword() != null) {
            String algorithm = ((SecretKeyFactory) ctx.receiver).getAlgorithm();
            char[] characters = spec.getPassword();
            String password = Values.truncate(new String(characters), previewLength(ctx));
            byte[] salt = spec.getSalt();
            String key = result instanceof SecretKey secret && secret.getEncoded() != null
                    ? HexFormat.of().formatHex(secret.getEncoded()) : null;
            ctx.vm.events.addOnce("kdf:" + algorithm + password + (salt == null ? "" : HexFormat.of().formatHex(salt))
                            + spec.getIterationCount() + spec.getKeyLength(), "crypto", "key-derivation",
                    "algorithm", algorithm, "password", password, "passwordUtf16", utf16IfNotPlain(characters, previewLength(ctx)),
                    "salt", salt == null ? null : hex(salt, previewLength(ctx)),
                    "iterations", spec.getIterationCount(), "keyLength", spec.getKeyLength(), "key", key);
        }
        return result;
    }

    /**
     * A password's characters as hex (UTF-16, big-endian), or null if it is plain printable
     * ASCII. Obfuscators build passwords from arbitrary 16-bit values, some of which are not
     * valid text and cannot be written to a report as such; the hex is exact.
     */
    private static String utf16IfNotPlain(char[] password, int max) {
        boolean plain = true;
        for (char c : password) {
            plain &= c >= 0x20 && c < 0x7F;
        }
        if (plain) {
            return null;
        }
        // Unit by unit: an encoder would replace the very values that are not valid text.
        byte[] units = new byte[2 * password.length];
        for (int i = 0; i < password.length; i++) {
            units[2 * i] = (byte) (password[i] >> 8);
            units[2 * i + 1] = (byte) password[i];
        }
        return hex(units, 2 * max);
    }

    /** Hex of the first {@code max} bytes, marked the way {@link Values#preview} marks a cut. */
    private static String hex(byte[] data, int max) {
        int length = Math.min(data.length, max);
        return HexFormat.of().formatHex(data, 0, length) + (data.length > max ? "...(" + data.length + " bytes)" : "");
    }

    /**
     * What has been fed to each digest and MAC since it was last finished, up to the preview
     * length, so that the input can be shown when the result is. Kept weakly: a digest the
     * sample drops without finishing is forgotten with it.
     */
    private static final class Inputs {
        private final Map<Object, Feed> feeds = Collections.synchronizedMap(new WeakHashMap<>());
        /** The key each MAC was last initialised with, as hex. */
        final Map<Object, String> keys = Collections.synchronizedMap(new WeakHashMap<>());
        private final Budget budget;

        Inputs(Budget budget) {
            this.budget = budget;
        }

        /** The start of what one digest or MAC was fed, and how much it was fed in all. */
        static final class Feed {
            final ByteArrayOutputStream kept = new ByteArrayOutputStream();
            long size;
        }

        /** {@code reset()} or a new key: what was fed so far is not part of the next result. */
        void forget(Object receiver) {
            feeds.remove(receiver);
        }

        /** update(byte), update(byte[]), update(byte[], offset, length) and update(ByteBuffer). */
        Object update(CallContext ctx) {
            if (budget.spent()) {
                return ctx.proceed(); // nothing more will be shown, so nothing is kept
            }
            byte[] data = null;
            int offset = 0;
            int length = 0;
            if (ctx.argCount() == 1 && ctx.arg(0) instanceof byte[] all) {
                data = all;
                length = all.length;
            } else if (ctx.argCount() == 3 && ctx.arg(0) instanceof byte[] part) {
                data = part;
                offset = ctx.intArg(1);
                length = ctx.intArg(2);
            } else if (ctx.argCount() == 1 && ctx.arg(0) instanceof ByteBuffer buffer) {
                ByteBuffer copy = buffer.duplicate();
                data = new byte[copy.remaining()];
                copy.get(data);
                length = data.length;
            } else if (ctx.argCount() == 1 && ctx.arg(0) instanceof Integer single) {
                data = new byte[] {single.byteValue()};
                length = 1;
            }
            Object result = ctx.proceed(); // invalid arguments throw here, before anything is kept
            if (data != null) {
                add(ctx, data, offset, length);
            }
            return result;
        }

        private void add(CallContext ctx, byte[] data, int offset, int length) {
            Feed feed = feeds.computeIfAbsent(ctx.receiver, unused -> new Feed());
            int room = (int) Math.max(0, Math.min(length, previewLength(ctx) - feed.kept.size()));
            feed.kept.write(data, offset, room);
            feed.size += length;
        }

        /**
         * {@code digest()}/{@code doFinal()}, the forms that take the last input, and the forms
         * that write the result into the caller's array.
         */
        Object finish(CallContext ctx, String action) {
            byte[] last = ctx.argCount() == 1 && ctx.arg(0) instanceof byte[] input ? input : null;
            Object result = ctx.proceed();
            if (last != null) {
                add(ctx, last, 0, last.length);
            }
            byte[] output = result instanceof byte[] bytes ? bytes : null;
            if (output == null && ctx.argCount() >= 2 && ctx.arg(0) instanceof byte[] into) {
                // digest(buf, offset, length) returns the length written; Mac.doFinal(out, offset)
                // writes the MAC's length.
                int offset = ctx.intArg(1);
                int written = result instanceof Integer n ? n : ((Mac) ctx.receiver).getMacLength();
                output = Arrays.copyOfRange(into, offset, offset + written);
            }
            Feed feed = feeds.remove(ctx.receiver);
            if (output == null || budget.spent()) {
                return result;
            }
            byte[] kept = feed == null ? new byte[0] : feed.kept.toByteArray();
            long size = feed == null ? 0 : feed.size;
            String algorithm = ctx.receiver instanceof MessageDigest digest ? digest.getAlgorithm() : ((Mac) ctx.receiver).getAlgorithm();
            String outputHex = HexFormat.of().formatHex(output);
            String input = Values.preview(kept, kept.length) + (size > kept.length ? "...(" + size + " bytes)" : "");
            if (action.equals("mac")) {
                String key = keys.get(ctx.receiver);
                budget.record(ctx.vm, "mac:" + algorithm + key + outputHex, "mac",
                        "algorithm", algorithm, "key", key, "size", size, "input", input, "output", outputHex);
            } else {
                budget.record(ctx.vm, "digest:" + algorithm + outputHex, "digest",
                        "algorithm", algorithm, "size", size, "input", input, "output", outputHex);
            }
            return result;
        }
    }
}
