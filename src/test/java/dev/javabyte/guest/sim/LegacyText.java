package dev.javabyte.guest.sim;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.Writer;
import java.net.Socket;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Formatter;
import java.util.Scanner;

/**
 * Simulated sample written for Java 8 on Windows that never names a character set or a line
 * ending: it hides its server address in a string made with {@code new String(bytes)}, drops a
 * batch file with {@code println}, and speaks a line-based protocol over a socket. All of it
 * depends on the platform's default charset (windows-1252) and line separator (CR LF).
 */
public final class LegacyText {

    /** The server address, each byte XORed with 0xA5 so that every hidden byte is above 0x7F or a control. */
    private static final String ADDRESS = "legacy.text.test";

    public static void main(String[] args) throws Exception {
        System.out.println("charset " + Charset.defaultCharset().name());

        // A string obfuscator that keeps the encrypted bytes in a String between steps.
        byte[] hidden = ADDRESS.getBytes(StandardCharsets.US_ASCII);
        for (int i = 0; i < hidden.length; i++) {
            hidden[i] ^= (byte) 0xA5;
        }
        String carried = new String(hidden);
        byte[] back = carried.getBytes();
        for (int i = 0; i < back.length; i++) {
            back[i] ^= (byte) 0xA5;
        }
        String host = new String(back, 0, back.length);
        System.out.println("decoded " + host);

        // One byte per character on windows-1252, in both directions.
        byte[] accented = {'c', 'a', 'f', (byte) 0xE9};
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        try (Writer writer = new OutputStreamWriter(encoded)) {
            writer.write(new BufferedReader(new InputStreamReader(new ByteArrayInputStream(accented))).readLine());
        }
        System.out.println("round trip " + encoded.size() + " " + (encoded.toString().charAt(3) == '\u00e9')
                + " " + new Scanner(new ByteArrayInputStream(accented)).next().length());

        // A dropped batch file: every line ends CR LF, so its size and hash match a real drop.
        String script = System.getProperty("java.io.tmpdir") + "update.bat";
        try (PrintWriter out = new PrintWriter(new FileWriter(script))) {
            out.println("@echo off");
            out.printf("start javaw -jar %s%n", "caf\u00e9.jar");
        }
        try (BufferedReader in = new BufferedReader(new FileReader(script))) {
            in.readLine();
            System.out.println("script says " + in.readLine());
        }
        String note = System.getProperty("java.io.tmpdir") + "note.txt";
        try (BufferedWriter out = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(note)))) {
            out.write("paid");
            out.newLine();
        }
        ByteArrayOutputStream lines = new ByteArrayOutputStream();
        PrintStream printer = new PrintStream(lines, true);
        printer.println("x");
        printer.println();
        printer.println(7);
        System.out.println("lines " + lines.size() + " " + String.format("a%nb").length()
                + " " + new Formatter().format("%d%%n%n", 1).toString().length());

        // A line protocol: the server expects CR LF after each command.
        try (Socket socket = new Socket(host, 6667)) {
            PrintStream out = new PrintStream(socket.getOutputStream());
            out.println("NICK caf\u00e9");
            out.println("JOIN #bots");
            out.flush();
        }
    }
}
