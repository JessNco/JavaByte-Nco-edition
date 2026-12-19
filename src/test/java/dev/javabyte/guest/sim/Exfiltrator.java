package dev.javabyte.guest.sim;

import java.nio.charset.StandardCharsets;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Imitates a sample that encrypts what it stole before sending it, and swaps the clipboard for
 * its own wallet address. What matters to an analyst is what went in: the text before
 * encryption, the nonce the cipher chose, the data the message is bound to, and the address
 * given to a clipboard that is not there.
 */
public final class Exfiltrator {

    public static void main(String[] args) throws Exception {
        SecretKeySpec key = new SecretKeySpec("0123456789abcdef".getBytes(StandardCharsets.US_ASCII), "AES");

        Cipher message = Cipher.getInstance("AES/GCM/NoPadding");
        message.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(96, "nonce-000001".getBytes(StandardCharsets.US_ASCII)));
        message.updateAAD("victim-7731".getBytes(StandardCharsets.US_ASCII));
        message.update("user=admin;".getBytes(StandardCharsets.US_ASCII));
        byte[] sealed = message.doFinal("pass=hunter2".getBytes(StandardCharsets.US_ASCII));
        System.out.println("sealed " + sealed.length);

        // No IV given: the cipher makes one, and the sample would send it with the data.
        Cipher file = Cipher.getInstance("AES/CBC/PKCS5Padding");
        file.init(Cipher.ENCRYPT_MODE, key);
        System.out.println("iv " + file.getIV().length + " out " + file.doFinal("wallet.dat contents".getBytes(StandardCharsets.US_ASCII)).length);

        try {
            java.awt.Toolkit.getDefaultToolkit().getSystemClipboard()
                    .setContents(new java.awt.datatransfer.StringSelection("bc1qexampleattackerwallet"), null);
        } catch (Throwable noDesktop) {
            System.out.println("clipboard " + noDesktop);
        }
        for (int i = 0; i < 40; i++) {
            java.util.logging.Logger.getLogger("updater").info("heartbeat " + i);
        }
        // Describing an argument for the report must not run the sample's code.
        java.util.logging.Logger.getLogger("updater").log(java.util.logging.Level.INFO, "count", new Loud());
        System.out.println("done");
    }

    /** A number whose text is the sample's own code, as any subclass of an open JDK class may be. */
    private static final class Loud extends Number {
        @Override public int intValue() { return 1; }
        @Override public long longValue() { return 1; }
        @Override public float floatValue() { return 1; }
        @Override public double doubleValue() { return 1; }

        @Override
        public String toString() {
            System.out.println("sample code ran while a call was being reported");
            return "loud";
        }
    }
}
