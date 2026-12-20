package dev.javabyte.env;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketOption;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.AlreadyConnectedException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.ConnectionPendingException;
import java.nio.channels.NoConnectionPendingException;
import java.nio.channels.NotYetConnectedException;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.nio.channels.UnresolvedAddressException;
import java.nio.channels.UnsupportedAddressTypeException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * A {@code SocketChannel} connected to nothing: a {@link SimSocket} with the channel interface.
 * The connection, the bytes the peer sends and the report of what was written are the
 * socket's, so a sample that uses channels is seen exactly as one that uses sockets.
 *
 * <p>The superclass is built without a selector provider and no operating-system channel
 * exists. Every method that can be overridden is; the final ones this class inherits
 * ({@code configureBlocking}, {@code register}, {@code close}) keep state in memory and call
 * back into the methods here. {@code register} casts its selector to the JDK's base class and
 * asks it to make the key, and the only selector a guest can hold is a {@link SimSelector},
 * which accepts no channel but one of these.
 *
 * <p>The peer's bytes are all there from the moment of connection and are followed by the end
 * of the stream, so a channel that is connected is always ready to read and to write. In
 * non-blocking mode {@code connect} returns false and {@code finishConnect} makes the
 * connection, which is the order selector loops are written for.
 */
public final class SimSocketChannel extends SocketChannel {

    private static final Set<SocketOption<?>> OPTIONS = Set.of(StandardSocketOptions.SO_SNDBUF,
            StandardSocketOptions.SO_RCVBUF, StandardSocketOptions.SO_KEEPALIVE, StandardSocketOptions.SO_REUSEADDR,
            StandardSocketOptions.SO_LINGER, StandardSocketOptions.TCP_NODELAY, StandardSocketOptions.IP_TOS);

    private final SimSocket socket;
    /** Option values: what a fresh Windows socket reports, until the program sets them. */
    private final Map<SocketOption<?>, Object> options = new HashMap<>(Map.of(
            StandardSocketOptions.SO_SNDBUF, 65536, StandardSocketOptions.SO_RCVBUF, 65536,
            StandardSocketOptions.SO_KEEPALIVE, false, StandardSocketOptions.SO_REUSEADDR, false,
            StandardSocketOptions.SO_LINGER, -1, StandardSocketOptions.TCP_NODELAY, false, StandardSocketOptions.IP_TOS, 0));
    private boolean inputShutdown;
    private boolean outputShutdown;
    /** Where a non-blocking {@code connect} was asked to go, until {@code finishConnect}. */
    private SocketAddress pending;

    public SimSocketChannel(NetworkSimulator network) throws IOException {
        super(null);
        this.socket = new SimSocket(network, this);
    }

    /** The operations a selector would find this channel ready for, whatever a key is interested in. */
    int readyOps() {
        if (!isOpen()) {
            return 0;
        }
        if (pending != null) {
            return SelectionKey.OP_CONNECT;
        }
        return socket.isConnected() ? SelectionKey.OP_READ | SelectionKey.OP_WRITE : 0;
    }

    private void requireOpen() throws ClosedChannelException {
        if (!isOpen()) {
            throw new ClosedChannelException();
        }
    }

    private void requireConnected() throws ClosedChannelException {
        requireOpen();
        if (!socket.isConnected()) {
            throw new NotYetConnectedException();
        }
    }

    @Override
    public boolean connect(SocketAddress remote) throws IOException {
        requireOpen();
        if (socket.isConnected()) {
            throw new AlreadyConnectedException();
        }
        if (pending != null) {
            throw new ConnectionPendingException();
        }
        if (!(remote instanceof InetSocketAddress address)) {
            throw new UnsupportedAddressTypeException();
        }
        if (address.isUnresolved()) {
            throw new UnresolvedAddressException();
        }
        if (isBlocking()) {
            establish(remote);
            return true;
        }
        pending = remote;
        return false;
    }

    @Override
    public boolean finishConnect() throws IOException {
        requireOpen();
        if (socket.isConnected()) {
            return true;
        }
        if (pending == null) {
            throw new NoConnectionPendingException();
        }
        SocketAddress remote = pending;
        pending = null;
        establish(remote);
        return true;
    }

    /** Makes the connection; a channel whose connection fails is closed, as a real one is. */
    private void establish(SocketAddress remote) throws IOException {
        try {
            socket.connect(remote);
        } catch (IOException refused) {
            close();
            throw refused;
        }
    }

    @Override public boolean isConnected() { return socket.isConnected(); }
    @Override public boolean isConnectionPending() { return pending != null; }

    @Override
    public int read(ByteBuffer dst) throws IOException {
        requireConnected();
        if (dst.isReadOnly()) {
            throw new IllegalArgumentException("Read-only buffer");
        }
        if (inputShutdown) {
            return -1;
        }
        if (!dst.hasRemaining()) {
            return 0;
        }
        InputStream in = socket.getInputStream();
        byte[] chunk = new byte[Math.min(dst.remaining(), 65536)];
        int count = in.read(chunk, 0, chunk.length);
        if (count > 0) {
            dst.put(chunk, 0, count);
        }
        return count;
    }

    @Override
    public long read(ByteBuffer[] dsts, int offset, int length) throws IOException {
        java.util.Objects.checkFromIndexSize(offset, length, dsts.length);
        requireConnected();
        long total = 0;
        for (int i = offset; i < offset + length; i++) {
            if (!dsts[i].hasRemaining()) {
                continue;
            }
            int count = read(dsts[i]);
            if (count < 0) {
                return total == 0 ? -1 : total;
            }
            total += count;
            if (dsts[i].hasRemaining()) {
                break;
            }
        }
        return total;
    }

    @Override
    public int write(ByteBuffer src) throws IOException {
        requireConnected();
        if (outputShutdown) {
            throw new ClosedChannelException();
        }
        byte[] chunk = new byte[src.remaining()];
        src.get(chunk);
        socket.getOutputStream().write(chunk, 0, chunk.length);
        return chunk.length;
    }

    @Override
    public long write(ByteBuffer[] srcs, int offset, int length) throws IOException {
        java.util.Objects.checkFromIndexSize(offset, length, srcs.length);
        requireConnected();
        long total = 0;
        for (int i = offset; i < offset + length; i++) {
            total += write(srcs[i]);
        }
        return total;
    }

    @Override
    public SocketChannel bind(SocketAddress local) throws IOException {
        requireOpen();
        return this;
    }

    @Override
    public <T> SocketChannel setOption(SocketOption<T> name, T value) throws IOException {
        requireOpen();
        requireSupported(name);
        options.put(name, value);
        return this;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getOption(SocketOption<T> name) throws IOException {
        requireOpen();
        requireSupported(name);
        return (T) options.get(name);
    }

    private static void requireSupported(SocketOption<?> name) {
        if (!OPTIONS.contains(java.util.Objects.requireNonNull(name))) {
            // What a real channel does for an option of another kind of socket. The trace is
            // emptied so that the bridge does not report it as a limit of the simulation.
            UnsupportedOperationException refused = new UnsupportedOperationException("'" + name + "' not supported");
            refused.setStackTrace(new StackTraceElement[0]);
            throw refused;
        }
    }

    @Override public Set<SocketOption<?>> supportedOptions() { return OPTIONS; }

    @Override
    public SocketChannel shutdownInput() throws IOException {
        requireConnected();
        inputShutdown = true;
        return this;
    }

    @Override
    public SocketChannel shutdownOutput() throws IOException {
        requireConnected();
        outputShutdown = true;
        socket.shutdownOutput();
        return this;
    }

    @Override public Socket socket() { return socket; }

    @Override
    public SocketAddress getRemoteAddress() throws IOException {
        requireOpen();
        return socket.getRemoteSocketAddress();
    }

    @Override
    public SocketAddress getLocalAddress() throws IOException {
        requireOpen();
        return socket.getLocalSocketAddress();
    }

    @Override
    protected void implCloseSelectableChannel() {
        pending = null;
        socket.close();
    }

    @Override
    protected void implConfigureBlocking(boolean block) {
        // Nothing to tell an operating system; isBlocking() is the superclass's to answer.
    }

    @Override
    public String toString() {
        return "java.nio.channels.SocketChannel[" + (!isOpen() ? "closed" : socket.isConnected()
                ? "connected local=" + socket.getLocalSocketAddress() + " remote=" + socket.getRemoteSocketAddress()
                : pending != null ? "connection-pending remote=" + pending : "unconnected") + "]";
    }
}
