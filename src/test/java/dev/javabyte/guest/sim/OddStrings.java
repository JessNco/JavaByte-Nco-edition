package dev.javabyte.guest.sim;

/**
 * Decodes a string that is valid Java but not valid Unicode: it holds half of a surrogate
 * pair. Obfuscators that build strings from arbitrary char values produce such text, and the
 * decoded value lands in the report.
 */
public final class OddStrings {

    public static void main(String[] args) {
        String decoded = decode("half X pair");
        System.out.println("length " + decoded.length());
    }

    /** Shaped like a string decryptor, so that its result is recorded. */
    private static String decode(String text) {
        return text.replace('X', (char) 0xD83D);
    }
}
