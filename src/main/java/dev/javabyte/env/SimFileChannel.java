package dev.javabyte.env;

import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.NonReadableChannelException;
import java.nio.channels.NonWritableChannelException;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.util.Arrays;

/**
 * A {@code FileChannel} over a virtual file.
 *
 * <p>A channel either belongs to a stream or {@code RandomAccessFile}, which then holds the
 * bytes, or owns its file ({@link #open}). A channel that owns its file works on its own copy
 * of the bytes: the file on the virtual disk shows what it has written so far, without an
 * event, and the write is reported when the channel is closed. A lock request always succeeds: samples take one
 * as a "single instance" guard, and the virtual disk has exactly one user.
 */
public final class SimFileChannel extends FileChannel {

    /** Where the channel's bytes live; implemented by the stream or file that owns the channel. */
    public interface Storage {
        byte[] bytes();

        /** Replaces the whole content. Throws {@link NonWritableChannelException} if read-only. */
        void replace(byte[] bytes);

        /** Called before the file grows, so the owner can refuse a size over the write limit. */
        void checkSize(long size);

        /** Called when the channel is closed; a channel that owns its file commits it here. */
        default void closed() { }
    }

    /**
     * Opens a channel that owns a virtual file, as {@code FileChannel.open} and
     * {@code Files.newByteChannel} do: it reads the file's bytes at this moment, and what is
     * written reaches the disk (and the report, as one {@code file.write}) when the channel is
     * closed, or at the end of the run if the sample never closes it.
     *
     * @param readable false for a channel opened only to write, whose reads throw
     * @param writable false for a read-only channel, whose writes throw as a real one's do
     * @param truncate start from an empty file, whatever is there
     * @param append   every write goes to the end, wherever the position is
     */
    public static SimFileChannel open(VirtualFileSystem fs, String path, boolean readable, boolean writable,
            boolean truncate, boolean append) {
        VirtualFileSystem.Node node = fs.node(path);
        byte[] initial = node == null || node.directory || truncate ? new byte[0] : node.data;
        OwnedFile file = new OwnedFile(fs, path, initial, writable, truncate && node != null && node.data.length > 0);
        if (writable && fs.opened(path, file, truncate)) {
            file.dirty = true; // a file this call created is reported even if nothing is written
        }
        SimFileChannel channel = new SimFileChannel(file, append ? initial.length : 0);
        channel.readable = readable;
        channel.append = append;
        return channel;
    }

    /** The bytes of a file opened through {@link #open}; {@link #commit} reports them. */
    private static final class OwnedFile implements Storage, VirtualFileSystem.OpenWriter {
        private final VirtualFileSystem fs;
        private String path;
        private final boolean writable;
        private byte[] data;
        private boolean dirty;
        /** True while the disk does not yet show a change made here. */
        private boolean unsynced;

        OwnedFile(VirtualFileSystem fs, String path, byte[] data, boolean writable, boolean dirty) {
            this.fs = fs;
            this.path = path;
            this.data = data;
            this.writable = writable;
            this.dirty = dirty;
        }

        @Override public byte[] bytes() { return data; }

        @Override
        public void replace(byte[] bytes) {
            if (!writable) {
                throw new NonWritableChannelException();
            }
            data = bytes;
            dirty = true;
            unsynced = true;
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
            return data.clone();
        }

        @Override
        public void checkSize(long size) {
            if (!writable) {
                throw new NonWritableChannelException();
            }
            fs.checkBuffered(size);
        }

        @Override
        public void closed() {
            if (writable) {
                fs.closed(path, this);
            }
            commit();
        }

        @Override
        public void commit() {
            if (dirty) {
                dirty = false;
                unsynced = false;
                fs.write(path, data);
            }
        }
    }

    private final Storage storage;
    private long position;
    /** False only for a channel opened without {@code READ} through {@link #open}. */
    private boolean readable = true;
    /** True for a channel opened with {@code APPEND}. */
    private boolean append;

    /** What every read and write of a real channel checks first. */
    private void ensureOpen() throws ClosedChannelException {
        if (!isOpen()) {
            throw new ClosedChannelException();
        }
    }

    public SimFileChannel(Storage storage, long initialPosition) {
        this.storage = storage;
        this.position = initialPosition;
    }

    @Override
    public int read(ByteBuffer dst) throws ClosedChannelException {
        int count = read(dst, position);
        if (count > 0) {
            position += count;
        }
        return count;
    }

    @Override
    public int read(ByteBuffer dst, long at) throws ClosedChannelException {
        ensureOpen();
        if (!readable) {
            throw new NonReadableChannelException();
        }
        byte[] data = storage.bytes();
        if (at >= data.length) {
            return -1;
        }
        int count = (int) Math.min(dst.remaining(), data.length - at);
        dst.put(data, (int) at, count);
        return count;
    }

    @Override
    public long read(ByteBuffer[] dsts, int offset, int length) throws ClosedChannelException {
        long total = 0;
        for (int i = offset; i < offset + length; i++) {
            int count = read(dsts[i]);
            if (count < 0) {
                return total == 0 ? -1 : total;
            }
            total += count;
        }
        return total;
    }

    @Override
    public int write(ByteBuffer src) throws ClosedChannelException {
        if (append) {
            position = storage.bytes().length;
        }
        int count = write(src, position);
        position += count;
        return count;
    }

    @Override
    public int write(ByteBuffer src, long at) throws ClosedChannelException {
        ensureOpen();
        int count = src.remaining();
        byte[] data = storage.bytes();
        storage.checkSize(at + count);
        byte[] grown = at + count > data.length ? Arrays.copyOf(data, (int) at + count) : data.clone();
        src.get(grown, (int) at, count);
        storage.replace(grown);
        return count;
    }

    @Override
    public long write(ByteBuffer[] srcs, int offset, int length) throws ClosedChannelException {
        long total = 0;
        for (int i = offset; i < offset + length; i++) {
            total += write(srcs[i]);
        }
        return total;
    }

    @Override public long position() { return position; }

    @Override
    public FileChannel position(long newPosition) {
        if (newPosition < 0) {
            throw new IllegalArgumentException("Negative position");
        }
        position = newPosition;
        return this;
    }

    @Override public long size() { return storage.bytes().length; }

    @Override
    public FileChannel truncate(long size) {
        if (size < storage.bytes().length) {
            storage.replace(Arrays.copyOf(storage.bytes(), (int) size));
        }
        position = Math.min(position, size);
        return this;
    }

    @Override public void force(boolean metaData) { }

    @Override
    public long transferTo(long at, long count, WritableByteChannel target) throws java.io.IOException {
        byte[] data = storage.bytes();
        int length = (int) Math.max(0, Math.min(count, data.length - at));
        return length == 0 ? 0 : target.write(ByteBuffer.wrap(data, (int) at, length));
    }

    /**
     * Copies from {@code src} until it ends or {@code count} bytes have come, as the real
     * channel does for a source that is not a file: the download idiom calls this once with
     * {@code Long.MAX_VALUE} and expects the whole reply. The bytes are gathered first and
     * written once, since every write here replaces the file's content as a whole; the size
     * is checked against the write limit as it grows, so an endless source ends the run.
     */
    @Override
    public long transferFrom(ReadableByteChannel src, long at, long count) throws java.io.IOException {
        java.io.ByteArrayOutputStream gathered = new java.io.ByteArrayOutputStream();
        ByteBuffer buffer = ByteBuffer.allocate(8192);
        while (gathered.size() < count) {
            buffer.clear().limit((int) Math.min(buffer.capacity(), count - gathered.size()));
            int read = src.read(buffer);
            if (read <= 0) {
                break;
            }
            storage.checkSize(at + gathered.size() + read);
            gathered.write(buffer.array(), 0, read);
        }
        return gathered.size() == 0 ? 0 : write(ByteBuffer.wrap(gathered.toByteArray()), at);
    }

    @Override
    public MappedByteBuffer map(MapMode mode, long at, long size) {
        throw new UnsupportedOperationException("memory-mapping a virtual file");
    }

    @Override public FileLock lock(long at, long size, boolean shared) { return new Lock(this, at, size, shared); }
    @Override public FileLock tryLock(long at, long size, boolean shared) { return new Lock(this, at, size, shared); }
    @Override protected void implCloseChannel() { storage.closed(); }

    /** A lock that is always granted and valid until released. */
    private static final class Lock extends FileLock {
        private boolean valid = true;

        Lock(FileChannel channel, long position, long size, boolean shared) {
            super(channel, position, size, shared);
        }

        @Override public boolean isValid() { return valid; }
        @Override public void release() { valid = false; }
    }
}
