package dev.javabyte.guest.sim;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.SplittableRandom;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/**
 * Draws the random numbers a sample never sees a generator for: keys, key pairs, the IV a
 * cipher makes up, encryption padding and signature nonces, all made inside the JDK, as
 * ransomware does for its session key. Used to check that these repeat from run to run too.
 */
public final class HiddenDice {

    public static void main(String[] args) throws Exception {
        SecretKey session = KeyGenerator.getInstance("AES").generateKey();
        System.out.println("aes default " + hex(session.getEncoded()));
        KeyGenerator sized = KeyGenerator.getInstance("AES");
        sized.init(256);
        System.out.println("aes 256 " + hex(sized.generateKey().getEncoded()));
        System.out.println("hmac " + hex(KeyGenerator.getInstance("HmacSHA256").generateKey().getEncoded()));

        KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(1024);
        KeyPair pair = rsa.generateKeyPair();
        System.out.println("rsa " + hex(pair.getPublic().getEncoded()));
        KeyPair curve = KeyPairGenerator.getInstance("EC").generateKeyPair();
        System.out.println("ec " + hex(curve.getPublic().getEncoded()));

        Cipher cbc = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cbc.init(Cipher.ENCRYPT_MODE, session);
        System.out.println("iv " + hex(cbc.getIV()));
        Cipher wrap = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        wrap.init(Cipher.ENCRYPT_MODE, pair.getPublic());
        System.out.println("padded " + hex(wrap.doFinal(session.getEncoded())));

        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(curve.getPrivate());
        signer.update(session.getEncoded());
        System.out.println("signed " + hex(signer.sign()));

        KeyPair other = KeyPairGenerator.getInstance("EC").generateKeyPair();
        KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(curve.getPrivate());
        agreement.doPhase(other.getPublic(), true);
        System.out.println("agreed " + hex(agreement.generateSecret()));

        List<Integer> order = new ArrayList<>(List.of(1, 2, 3, 4, 5, 6, 7, 8));
        Collections.shuffle(order);
        System.out.println("shuffle " + order);
        System.out.println("splittable " + new SplittableRandom().nextLong());
    }

    private static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder();
        for (byte b : bytes) {
            text.append(String.format("%02x", b));
        }
        return text.toString();
    }
}
