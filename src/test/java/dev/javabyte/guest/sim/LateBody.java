package dev.javabyte.guest.sim;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Imitates a sample that uploads with {@code HttpURLConnection} in the order many do: it calls
 * {@code connect()} first and writes the request body afterwards. On a real JVM the body is
 * part of the request, which leaves when the response is asked for. A second connection is
 * opened and written to but never asked for its response, so that request never leaves; a
 * third does the same in a streaming mode, in which the body leaves as it is written.
 */
public final class LateBody {

    public static void main(String[] args) throws Exception {
        HttpURLConnection upload = (HttpURLConnection) new URL("http://c2.latebody.test/upload").openConnection();
        upload.setRequestMethod("POST");
        upload.setDoOutput(true);
        upload.setRequestProperty("Content-Type", "text/plain");
        upload.connect();
        try {
            upload.setDoOutput(true);
            System.out.println("no error after connect");
        } catch (IllegalStateException alreadyConnected) {
            System.out.println("connected: " + alreadyConnected.getMessage());
        }
        try (OutputStream out = upload.getOutputStream()) {
            out.write("BODY-AFTER-CONNECT stolen=data".getBytes(StandardCharsets.UTF_8));
        }
        System.out.println("upload " + upload.getResponseCode());

        HttpURLConnection abandoned = (HttpURLConnection) new URL("https://c2.latebody.test/never").openConnection();
        abandoned.setDoOutput(true);
        abandoned.connect();
        abandoned.getOutputStream().write("NEVER-SENT".getBytes(StandardCharsets.UTF_8));

        // A streaming mode sends the body as it is written, with or without connect().
        HttpURLConnection streamed = (HttpURLConnection) new URL("http://c2.latebody.test/stream").openConnection();
        streamed.setDoOutput(true);
        streamed.setFixedLengthStreamingMode(8);
        try (OutputStream out = streamed.getOutputStream()) {
            out.write("STREAMED".getBytes(StandardCharsets.UTF_8));
        }
        try {
            streamed.setRequestProperty("X-Late", "1");
            System.out.println("header accepted after the stream was opened");
        } catch (IllegalStateException alreadyConnected) {
            System.out.println("late header: " + alreadyConnected.getMessage());
        }
        System.out.println("done");
    }
}
