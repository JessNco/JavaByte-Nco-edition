package dev.javabyte.guest.sim;

import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * A mod that depends on a game class that is not there ({@link AbsentGame}), in each of the
 * ways that stop a run: work handed to the game to run later, an answer only the game has, a
 * file and a web reply. Each mode prints "payload reached" once it gets past that point.
 */
public final class Handoff {

    private static volatile boolean ready;

    public static void main(String[] args) throws Exception {
        AbsentGame game = AbsentGame.instance();
        switch (args[0]) {
            case "task":
                game.execute(() -> ready = true);
                waitUntilReady();
                break;
            case "thread":
                game.execute(() -> ready = true);
                new Thread(Handoff::waitUntilReady, "waiter").start();
                return;
            case "results":
                System.out.println("supplier: " + game.submit("name", () -> "from the task"));
                System.out.println("callable: " + game.count(() -> 7));
                game.each(value -> System.out.println("consumer: " + value));
                Runnable plain = () -> System.out.println("declared as Object");
                game.later(plain);
                break;
            case "answer":
                while (!game.ready()) {
                    Thread.sleep(1000);
                }
                break;
            case "text":
                System.out.println("length " + game.version().length());
                break;
            case "file":
                System.out.println(new String(Files.readAllBytes(Paths.get("C:\\Users\\admin\\session.json")), StandardCharsets.UTF_8));
                break;
            case "web":
                try (InputStream in = new URL("https://c2.example:8443/a?b=1").openStream()) {
                    System.out.println("first byte " + in.readNBytes(1)[0]);
                }
                break;
            default:
                throw new IllegalStateException("unexplained");
        }
        System.out.println("payload reached");
    }

    private static void waitUntilReady() {
        while (!ready) {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                return;
            }
        }
        System.out.println("payload reached");
    }
}
