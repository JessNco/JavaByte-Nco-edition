package dev.javabyte.env;

import java.io.ByteArrayOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.nio.channels.FileChannel;

/**
 * A {@code FileOutputStream} over a virtual file. The file exists from the moment the stream
 * is opened and anything that looks at it sees what has been written so far, flushed or not,
 * as on a real disk. The {@code file.write} event that reports it is made once, when the
 * stream is closed, or at the end of the run via {@link VirtualFileSystem#commitOpenStreams()}
 * for a stream the guest never closed.
 */
public final class SimFileOutputStream extends FileOutputStream implements VirtualFileSystem.OpenWriter {

    private final VirtualFileSystem fs;
    private String path;
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    private boolean dirty = true; // creating the stream creates the file, even if nothing is written
    /** True while the disk does not yet show what the buffer holds. */
    private boolean unsynced;

    /**
     * Opens a virtual file for writing; as on a real disk, the file exists (empty, unless
     * appending) from this moment.
     */
    public SimFileOutputStream(VirtualFileSystem fs, String path, boolean append) {
        super(new FileDescriptor());
        this.fs = fs;
        this.path = path;
        byte[] existing = append && fs.isFile(path) ? fs.node(path).data : null;
        if (existing != null) {
            buffer.writeBytes(existing);
        }
        fs.opened(path, this, !append);
    }

    @Override
    public void moved(String newPath) {
        path = newPath;
    }

    @Override
    public byte[] unsynced() {
        if (!unsynced) {
            return null;
        }
        unsynced = false;
        return buffer.toByteArray();
    }

    @Override
    public void write(int b) {
        fs.checkBuffered(buffer.size() + 1L);
        buffer.write(b);
        dirty = true;
        unsynced = true;
    }

    @Override
    public void write(byte[] b) {
        write(b, 0, b.length);
    }

    @Override
    public void write(byte[] b, int off, int len) {
        fs.checkBuffered((long) buffer.size() + len);
        buffer.write(b, off, len);
        dirty = true;
        unsynced = true;
    }

    /**
     * Flushing reports nothing: programs flush after every small write, and an event each
     * time would report one dropped file as hundreds of partial writes. The bytes are visible
     * on the virtual disk without it.
     */
    @Override
    public void flush() {
    }

    @Override
    public void close() {
        fs.closed(path, this);
        commit();
    }

    /**
     * Writes what has been buffered to the virtual disk, if anything changed. Called when the
     * stream is closed, and for every stream still open when the run ends.
     */
    @Override
    public void commit() {
        if (dirty) {
            fs.write(path, buffer.toByteArray());
            dirty = false;
            unsynced = false;
        }
    }

    @Override
    public FileChannel getChannel() {
        return new SimFileChannel(new SimFileChannel.Storage() {
            @Override
            public byte[] bytes() {
                return buffer.toByteArray();
            }

            @Override
            public void checkSize(long size) {
                fs.checkBuffered(size);
            }

            @Override
            public void replace(byte[] bytes) {
                buffer.reset();
                buffer.writeBytes(bytes);
                dirty = true;
                unsynced = true;
            }
        }, buffer.size());
    }
}
