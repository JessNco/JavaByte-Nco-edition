package dev.javabyte.guest.sim;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.DosFileAttributeView;
import java.nio.file.attribute.DosFileAttributes;
import java.nio.file.attribute.FileTime;

/**
 * An installer that uses the file system the way samples do to tell a first run from a later
 * one, to move a staging folder into place, and to hide and back-date what it dropped. Every
 * answer printed is what a real Windows disk gives.
 */
public final class InstallMarker {

    private interface Step {
        void run() throws IOException;
    }

    private static String outcome(Step step) {
        try {
            step.run();
            return "done";
        } catch (IOException e) {
            return e.getClass().getSimpleName();
        }
    }

    public static void main(String[] args) throws Exception {
        Path home = Paths.get(System.getenv("APPDATA"), "Updater");
        System.out.println("marker folder " + outcome(() -> Files.createDirectory(home)) + " "
                + outcome(() -> Files.createDirectory(home)) + " " + outcome(() -> Files.createDirectories(home)));
        System.out.println("no parent " + outcome(() -> Files.createDirectory(home.resolve("a").resolve("b"))));

        Path lock = home.resolve("installed.lock");
        byte[] one = "1".getBytes(StandardCharsets.UTF_8);
        System.out.println("marker file " + outcome(() -> Files.write(lock, one, StandardOpenOption.CREATE_NEW)) + " "
                + outcome(() -> Files.write(lock, one, StandardOpenOption.CREATE_NEW)) + " "
                + outcome(() -> Files.newOutputStream(lock, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).close()));
        Path absent = home.resolve("absent.txt");
        System.out.println("no create " + outcome(() -> Files.write(absent, one, StandardOpenOption.WRITE)) + " " + Files.exists(absent));

        Path log = home.resolve("log.txt");
        Files.write(log, "line1|line2|".getBytes(StandardCharsets.UTF_8));
        Files.write(log, "XX".getBytes(StandardCharsets.UTF_8), StandardOpenOption.WRITE);
        System.out.println("in place " + new String(Files.readAllBytes(log), StandardCharsets.UTF_8));
        Files.write(log, "+".getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        Files.write(log, "new".getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        System.out.println("truncated " + new String(Files.readAllBytes(log), StandardCharsets.UTF_8));

        // A staging folder, moved into place once it is complete.
        Path stage = home.resolve("stage");
        Files.createDirectory(stage);
        Files.write(stage.resolve("p.jar"), new byte[] {'P', 'K', 3, 4});
        Path live = home.resolve("live");
        System.out.println("delete full " + outcome(() -> Files.delete(stage)) + " " + outcome(() -> Files.deleteIfExists(stage)));
        System.out.println("move folder " + outcome(() -> Files.move(stage, live)) + " " + Files.exists(stage) + " "
                + Files.size(live.resolve("p.jar")));
        Path twin = home.resolve("twin");
        System.out.println("copy folder " + outcome(() -> Files.copy(live, twin)) + " " + Files.isDirectory(twin) + " "
                + twin.toFile().list().length);
        System.out.println("replace " + outcome(() -> Files.copy(log, lock)) + " "
                + outcome(() -> Files.copy(log, lock, StandardCopyOption.REPLACE_EXISTING)) + " " + Files.size(lock)
                + " " + outcome(() -> Files.move(log, live, StandardCopyOption.REPLACE_EXISTING)));

        // Hide and back-date the dropped archive.
        Path jar = live.resolve("p.jar");
        File asFile = jar.toFile();
        System.out.println("before " + Files.isHidden(jar) + " " + asFile.isHidden() + " " + asFile.canWrite());
        Files.setAttribute(jar, "dos:hidden", true);
        System.out.println("hidden " + Files.isHidden(jar) + " " + asFile.isHidden() + " " + Files.getAttribute(jar, "dos:hidden")
                + " " + Files.readAttributes(jar, DosFileAttributes.class).isHidden());
        Files.setLastModifiedTime(jar, FileTime.fromMillis(1262304000000L));
        System.out.println("dated " + asFile.lastModified() + " " + Files.getLastModifiedTime(jar).toMillis());
        Files.getFileAttributeView(lock, DosFileAttributeView.class).setSystem(true);
        System.out.println("system " + Files.readAttributes(lock, DosFileAttributes.class).isSystem());
        System.out.println("read only " + asFile.setReadOnly() + " " + asFile.canWrite() + " " + Files.isWritable(jar) + " "
                + outcome(() -> new FileOutputStream(asFile).close()) + " "
                + outcome(() -> Files.write(jar, new byte[1])) + " " + asFile.length());
        System.out.println("missing " + outcome(() -> Files.setAttribute(absent, "dos:hidden", true)));
    }
}
