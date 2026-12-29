package dev.javabyte.guest.sim;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * A dropper that never closes what it writes: it drops a program and a script, checks that
 * they arrived and starts the program, all while the streams are still open. On a real disk a
 * file exists from the moment it is opened and holds what has been written so far.
 */
public final class UnclosedDrop {

    public static void main(String[] args) throws Exception {
        File folder = new File(System.getenv("APPDATA"), "drop");
        folder.mkdirs();

        File program = new File(folder, "d8.exe");
        FileOutputStream out = new FileOutputStream(program);
        System.out.println("opened " + program.exists() + " " + program.length());
        out.write(new byte[] {'M', 'Z', 1, 2});
        System.out.println("unflushed " + program.exists() + " " + program.length());

        File script = new File(folder, "run.bat");
        BufferedWriter writer = new BufferedWriter(new FileWriter(script));
        writer.write("start d8.exe\r\n");
        writer.flush();
        System.out.println("flushed " + script.length());

        // The step a dropper takes only when its file arrived.
        if (Files.readAllBytes(program.toPath()).length == 4) {
            Runtime.getRuntime().exec(program.getPath());
        }
        out.write(new byte[] {3, 4});
        System.out.println("grown " + program.length());

        File settings = new File(folder, "cfg.dat");
        RandomAccessFile random = new RandomAccessFile(settings, "rw");
        System.out.println("random opened " + settings.exists() + " " + settings.length());
        random.write(new byte[] {1, 2, 3, 4, 5, 6});
        System.out.println("random " + settings.length());

        Path staged = folder.toPath().resolve("stage.bin");
        OutputStream stream = Files.newOutputStream(staged);
        stream.write(new byte[] {9, 9, 9});
        Path copy = folder.toPath().resolve("copy.bin");
        Files.copy(staged, copy);
        System.out.println("copied " + Files.size(copy));

        Path logged = folder.toPath().resolve("chan.bin");
        FileChannel channel = FileChannel.open(logged, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        channel.write(ByteBuffer.wrap(new byte[] {7, 7, 7, 7, 7}));
        System.out.println("channel " + Files.size(logged));

        File empty = new File(folder, "empty.flag");
        new FileOutputStream(empty);
        System.out.println("empty " + empty.exists() + " " + empty.length());
    }
}
