package dev.javabyte.env;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.WritableByteChannel;

/**
 * What {@code Channels.newChannel} gives for a stream: a channel that reads from or writes to
 * it. The stream is the sample's own, a simulated one or one held in memory; the bytes go
 * nowhere the stream itself would not take them.
 */
public final class SimStreamChannel implements ReadableByteChannel, WritableByteChannel {

    private final InputStream in;
    private final OutputStream out;
    private boolean open = true;

    public SimStreamChannel(InputStream in) {
        this.in = in;
        this.out = null;
    }

    public SimStreamChannel(OutputStream out) {
        this.in = null;
        this.out = out;
    }

    @Override
    public int read(ByteBuffer dst) throws IOException {
        if (!open) {
            throw new ClosedChannelException();
        }
        if (in == null) {
            throw new java.nio.channels.NonReadableChannelException();
        }
        byte[] chunk = new byte[Math.min(dst.remaining(), 8192)];
        if (chunk.length == 0) {
            return 0;
        }
        int count = in.read(chunk, 0, chunk.length);
        if (count > 0) {
            dst.put(chunk, 0, count);
        }
        return count;
    }

    @Override
    public int write(ByteBuffer src) throws IOException {
        if (!open) {
            throw new ClosedChannelException();
        }
        if (out == null) {
            throw new java.nio.channels.NonWritableChannelException();
        }
        byte[] chunk = new byte[src.remaining()];
        src.get(chunk);
        out.write(chunk, 0, chunk.length);
        return chunk.length;
    }

    @Override
    public boolean isOpen() {
        return open;
    }

    @Override
    public void close() throws IOException {
        if (open) {
            open = false;
            if (in != null) {
                in.close();
            } else {
                out.close();
            }
        }
    }
}
