package dev.javabyte.env;

import dev.javabyte.host.StandIn;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import javax.crypto.Cipher;
import javax.crypto.CipherOutputStream;

/**
 * What {@code new CipherOutputStream(out, cipher)} gives the sample: the JDK's stream, which
 * also keeps the start of what the sample writes into it and of what the cipher passes on.
 * The JDK's own stream calls the cipher from inside JDK code, where no stub sees the result,
 * so a payload decrypted or a file encrypted this way never appeared in the report.
 *
 * <p>Both sides are reported once, when the stream is closed: only then has the cipher's last
 * block gone out.
 */
public final class SimCipherOutputStream extends CipherOutputStream implements StandIn {

    /** Told what went through the stream: the start of each side, and each side's full length. */
    public interface Listener {
        void passed(byte[] writtenStart, long written, byte[] producedStart, long produced);
    }

    /** Sits between the JDK's stream and the sample's, keeping the start of what the cipher produced. */
    private static final class Tap extends OutputStream {
        private final OutputStream out;
        private final ByteArrayOutputStream start = new ByteArrayOutputStream();
        private final int keep;
        private long size;

        Tap(OutputStream out, int keep) {
            this.out = out;
            this.keep = keep;
        }

        @Override
        public void write(int value) throws IOException {
            out.write(value);
            if (start.size() < keep) {
                start.write(value);
            }
            size++;
        }

        @Override
        public void write(byte[] data, int offset, int length) throws IOException {
            out.write(data, offset, length);
            start.write(data, offset, Math.max(0, Math.min(length, keep - start.size())));
            size += length;
        }

        @Override
        public void flush() throws IOException {
            out.flush();
        }

        @Override
        public void close() throws IOException {
            out.close();
        }
    }

    private final Tap tap;
    private final ByteArrayOutputStream written = new ByteArrayOutputStream();
    private final int keep;
    private final Listener listener;
    private long writtenSize;
    private boolean reported;

    /**
     * @param keep     how many bytes of each side to keep for the report
     * @param listener called once, on close, unless nothing came out
     */
    public SimCipherOutputStream(OutputStream out, Cipher cipher, int keep, Listener listener) {
        this(new Tap(out, keep), cipher, keep, listener);
    }

    private SimCipherOutputStream(Tap tap, Cipher cipher, int keep, Listener listener) {
        super(tap, cipher);
        this.tap = tap;
        this.keep = keep;
        this.listener = listener;
    }

    @Override
    public String standsFor() {
        return "javax/crypto/CipherOutputStream";
    }

    @Override
    public void write(int value) throws IOException {
        super.write(value);
        if (written.size() < keep) {
            written.write(value);
        }
        writtenSize++;
    }

    @Override
    public void write(byte[] data) throws IOException {
        write(data, 0, data.length);
    }

    @Override
    public void write(byte[] data, int offset, int length) throws IOException {
        super.write(data, offset, length);
        written.write(data, offset, Math.max(0, Math.min(length, keep - written.size())));
        writtenSize += length;
    }

    @Override
    public void flush() throws IOException {
        super.flush();
    }

    @Override
    public void close() throws IOException {
        try {
            super.close();
        } finally {
            if (!reported && tap.size > 0) {
                reported = true;
                listener.passed(written.toByteArray(), writtenSize, tap.start.toByteArray(), tap.size);
            }
        }
    }
}
