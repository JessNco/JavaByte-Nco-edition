package dev.javabyte.env;

import java.nio.file.DirectoryStream;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;

/**
 * What {@code Files.newDirectoryStream} returns: the entries of one folder of the virtual
 * disk, chosen when the stream was opened. As with the real one, the iterator can be asked
 * for once and not after the stream is closed.
 */
public final class SimDirectoryStream implements DirectoryStream<Path> {

    private final List<Path> entries;
    private boolean taken;
    private boolean closed;

    public SimDirectoryStream(List<Path> entries) {
        this.entries = List.copyOf(entries);
    }

    @Override
    public Iterator<Path> iterator() {
        if (closed) {
            throw new IllegalStateException("Directory stream is closed");
        }
        if (taken) {
            throw new IllegalStateException("Iterator already obtained");
        }
        taken = true;
        return entries.iterator();
    }

    @Override
    public void close() {
        closed = true;
    }
}
