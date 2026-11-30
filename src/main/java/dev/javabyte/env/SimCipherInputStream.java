package dev.javabyte.env;

import dev.javabyte.host.StandIn;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;

/**
 * What {@code new CipherInputStream(in, cipher)} gives the sample: the JDK's stream, which
 * also keeps the start of what it hands out. The JDK's own stream calls the cipher from inside
 * JDK code, where no stub sees the result, so a payload decrypted this way never appeared in
 * the report.
 *
 * <p>Every read goes through here, including those made by JDK streams wrapped around this one
 * ({@code BufferedInputStream}, {@code DataInputStream}), since they call the methods below.
 * What was read is reported once, when the stream ends or is closed, whichever comes first.
 */
public final class SimCipherInputStream extends CipherInputStream implements StandIn {

    /** Told what the stream produced: the start of it, and its full length. */
    public interface Listener {
        void produced(byte[] start, long size);
    }

    private final ByteArrayOutputStream start = new ByteArrayOutputStream();
    private final int keep;
    private final Listener listener;
    private long size;
    private boolean reported;

    /**
     * @param keep     how many bytes of the output to keep for the report
     * @param listener called once, unless nothing was read
     */
    public SimCipherInputStream(InputStream in, Cipher cipher, int keep, Listener listener) {
        super(in, cipher);
        this.keep = keep;
        this.listener = listener;
    }

    @Override
    public String standsFor() {
        return "javax/crypto/CipherInputStream";
    }

    private void keep(byte[] data, int offset, int length) {
        start.write(data, offset, Math.max(0, Math.min(length, keep - start.size())));
        size += length;
    }

    private void report() {
        if (!reported && size > 0) {
            reported = true;
            listener.produced(start.toByteArray(), size);
        }
    }

    @Override
    public int read() throws IOException {
        int value = super.read();
        if (value < 0) {
            report();
        } else {
            keep(new byte[] {(byte) value}, 0, 1);
        }
        return value;
    }

    @Override
    public int read(byte[] buffer) throws IOException {
        return read(buffer, 0, buffer.length);
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        int count = super.read(buffer, offset, length);
        if (count < 0) {
            report();
        } else if (buffer != null) { // a null buffer skips, as the JDK's stream documents
            keep(buffer, offset, count);
        }
        return count;
    }

    @Override
    public long skip(long count) throws IOException {
        return super.skip(count);
    }

    @Override
    public int available() throws IOException {
        return super.available();
    }

    @Override
    public void close() throws IOException {
        try {
            super.close();
        } finally {
            report();
        }
    }

    @Override
    public boolean markSupported() {
        return false;
    }

    @Override
    public void mark(int limit) {}

    @Override
    public void reset() throws IOException {
        super.reset();
    }
}
