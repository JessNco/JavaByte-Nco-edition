package dev.javabyte.guest.sim;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/**
 * Imitates a sample that turns a password into an AES key by seeding a {@code SHA1PRNG} with
 * it and letting a {@code KeyGenerator} draw the key from that. A real JVM always gives the
 * same key, so the address below, encrypted on one, must decrypt here.
 */
public final class SeededKey {

    /** "http://panel.seeded.test/gate.php", encrypted on a real JVM with the key from "s3cret-pass". */
    private static final String CONFIG = "4cCJlqEpkvgtsUbUKRk2q+Pa5ecHyXnOGSz/3WU+LdlsoJywKK/i85EMJNltKK6q";

    public static void main(String[] args) throws Exception {
        SecureRandom fromPassword = SecureRandom.getInstance("SHA1PRNG");
        fromPassword.setSeed("s3cret-pass".getBytes(StandardCharsets.UTF_8));
        KeyGenerator generator = KeyGenerator.getInstance("AES");
        generator.init(128, fromPassword);
        SecretKey key = generator.generateKey();
        System.out.println("key " + hex(key.getEncoded()));

        Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, key);
        System.out.println("config " + new String(cipher.doFinal(Base64.getDecoder().decode(CONFIG)), StandardCharsets.UTF_8));

        SecureRandom fromNumber = SecureRandom.getInstance("SHA1PRNG");
        fromNumber.setSeed(123456789L);
        byte[] eight = new byte[8];
        fromNumber.nextBytes(eight);
        System.out.println("long seed " + hex(eight));

        // Seeded only after bytes were drawn: a real JVM has mixed in entropy by then, so the
        // seed must not make this stream the same as the first one.
        SecureRandom late = SecureRandom.getInstance("SHA1PRNG");
        late.nextBytes(new byte[4]);
        late.setSeed("s3cret-pass".getBytes(StandardCharsets.UTF_8));
        generator.init(128, late);
        System.out.println("late seed gives the password key: " + hex(generator.generateKey().getEncoded()).equals(hex(key.getEncoded())));
    }

    private static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder();
        for (byte b : bytes) {
            text.append(String.format("%02x", b));
        }
        return text.toString();
    }
}
