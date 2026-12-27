package dev.javabyte.guest.sim;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import javax.crypto.Cipher;
import javax.crypto.CipherOutputStream;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Decrypts its strings in every way that does not hand the result back as a new array: into
 * the caller's array, into a buffer, through an output stream; and passes a session key
 * wrapped under a public key. Each plaintext must still reach the report.
 */
public final class BufferCrypto {

    private static final SecretKeySpec KEY = new SecretKeySpec("0123456789abcdef".getBytes(StandardCharsets.US_ASCII), "AES");
    private static final IvParameterSpec IV = new IvParameterSpec(new byte[16]);

    public static void main(String[] args) throws Exception {
        // Into the caller's array, in one call.
        byte[] secret = encrypt("PLAIN-A config in one call");
        byte[] out = new byte[secret.length + 16];
        int length = cipher(Cipher.DECRYPT_MODE).doFinal(secret, 0, secret.length, out, 4);
        System.out.println("A " + new String(out, 4, length, StandardCharsets.UTF_8));

        // In parts: update into the array, then doFinal(output, offset).
        secret = encrypt("PLAIN-B config decrypted in two parts, long enough for two blocks");
        Cipher parts = cipher(Cipher.DECRYPT_MODE);
        out = new byte[secret.length + 16];
        length = parts.update(secret, 0, secret.length, out);
        length += parts.doFinal(out, length);
        System.out.println("B " + new String(out, 0, length, StandardCharsets.UTF_8));

        // Buffer to buffer.
        secret = encrypt("PLAIN-C config through buffers");
        ByteBuffer target = ByteBuffer.allocate(secret.length + 16);
        target.put((byte) '>');
        cipher(Cipher.DECRYPT_MODE).doFinal(ByteBuffer.wrap(secret), target);
        target.flip();
        System.out.println("C " + StandardCharsets.UTF_8.decode(target));

        // Through an output stream: decrypting, then encrypting what is to be sent.
        secret = encrypt("PLAIN-D payload through a cipher output stream");
        ByteArrayOutputStream plain = new ByteArrayOutputStream();
        try (CipherOutputStream stream = new CipherOutputStream(plain, cipher(Cipher.DECRYPT_MODE))) {
            stream.write(secret, 0, 10);
            stream.write(secret, 10, secret.length - 10);
        }
        System.out.println("D " + plain.toString("UTF-8"));
        ByteArrayOutputStream sent = new ByteArrayOutputStream();
        try (CipherOutputStream stream = new CipherOutputStream(sent, cipher(Cipher.ENCRYPT_MODE))) {
            stream.write("PLAIN-E stolen data on its way out".getBytes(StandardCharsets.UTF_8));
        }
        System.out.println("E " + sent.size());

        // A session key wrapped under a public key, and unwrapped again.
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(1024);
        KeyPair pair = generator.generateKeyPair();
        Key session = new SecretKeySpec("MMMMMMMMMMMMMMMM".getBytes(StandardCharsets.US_ASCII), "AES");
        Cipher wrapper = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        wrapper.init(Cipher.WRAP_MODE, pair.getPublic());
        byte[] wrapped = wrapper.wrap(session);
        wrapper.init(Cipher.UNWRAP_MODE, pair.getPrivate());
        Key back = wrapper.unwrap(wrapped, "AES", Cipher.SECRET_KEY);
        System.out.println("M " + new String(back.getEncoded(), StandardCharsets.US_ASCII));
    }

    private static Cipher cipher(int mode) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(mode, KEY, IV);
        return cipher;
    }

    /** Stands for the ciphertext a real sample carries as a constant. */
    private static byte[] encrypt(String text) throws Exception {
        return cipher(Cipher.ENCRYPT_MODE).doFinal(text.getBytes(StandardCharsets.UTF_8));
    }
}
