package dev.javabyte.env;

import dev.javabyte.vm.VirtualMachine;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.SocketOption;
import java.nio.ByteBuffer;
import java.nio.channels.AlreadyConnectedException;
import java.nio.channels.AsynchronousSocketChannel;
import java.nio.channels.CompletionHandler;
import java.nio.channels.NotYetConnectedException;
import java.nio.channels.UnresolvedAddressException;
import java.nio.channels.UnsupportedAddressTypeException;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * An {@code AsynchronousSocketChannel} connected to nothing, over a {@link SimSocketChannel}.
 *
 * <p>The superclass is built without a provider; there is no channel group and no thread pool.
 * Every operation is carried out at once, since the simulated peer's answer is already there:
 * the future a method returns is complete, and a completion handler is run as a task of its own
 * on the emulator's scheduler, as a real one runs on a pool thread after the call that
 * started the operation has returned. Timeouts never expire for the same reason.
 */
public final class SimAsyncSocketChannel extends AsynchronousSocketChannel {

    /** An operation's outcome: a value, or the exception it failed with. */
    private interface Operation<V> {
        V perform() throws IOException;
    }

    private final SimSocketChannel channel;

    public SimAsyncSocketChannel(NetworkSimulator network) throws IOException {
        super(null);
        this.channel = new SimSocketChannel(network);
    }

    /** Performs an operation and gives its outcome as a completed future. */
    private static <V> Future<V> future(Operation<V> operation) {
        try {
            return CompletableFuture.completedFuture(operation.perform());
        } catch (IOException failed) {
            return CompletableFuture.failedFuture(failed);
        }
    }

    /**
     * Performs an operation and hands its outcome to the handler, later: the handler is queued
     * as a guest task, so that it runs after the caller has gone on, and a handler that starts
     * the next operation does not nest inside the one before.
     */
    private static <V, A> void complete(Operation<V> operation, A attachment, CompletionHandler<V, ? super A> handler) {
        if (handler == null) {
            throw new NullPointerException("'handler' is null");
        }
        V value = null;
        IOException failure = null;
        try {
            value = operation.perform();
        } catch (IOException failed) {
            failure = failed;
        }
        V result = value;
        IOException error = failure;
        Runnable completion = () -> {
            if (error != null) {
                handler.failed(error, attachment);
            } else {
                handler.completed(result, attachment);
            }
        };
        VirtualMachine vm = VirtualMachine.current();
        if (vm == null) {
            completion.run(); // only reachable from host code, in tests
        } else {
            vm.scheduler.submit("async-channel", null, completion);
        }
    }

    /** The checks {@code connect} makes before anything is attempted; they throw at the call, as on a JDK channel. */
    private void checkConnect(SocketAddress remote) {
        if (channel.isOpen() && channel.isConnected()) {
            throw new AlreadyConnectedException();
        }
        if (!(remote instanceof InetSocketAddress address)) {
            throw new UnsupportedAddressTypeException();
        }
        if (address.isUnresolved()) {
            throw new UnresolvedAddressException();
        }
    }

    private void checkConnected() {
        if (channel.isOpen() && !channel.isConnected()) {
            throw new NotYetConnectedException();
        }
    }

    private Void doConnect(SocketAddress remote) throws IOException {
        channel.connect(remote);
        return null;
    }

    @Override
    public Future<Void> connect(SocketAddress remote) {
        checkConnect(remote);
        return future(() -> doConnect(remote));
    }

    @Override
    public <A> void connect(SocketAddress remote, A attachment, CompletionHandler<Void, ? super A> handler) {
        checkConnect(remote);
        complete(() -> doConnect(remote), attachment, handler);
    }

    @Override
    public Future<Integer> read(ByteBuffer dst) {
        checkConnected();
        return future(() -> channel.read(dst));
    }

    @Override
    public <A> void read(ByteBuffer dst, long timeout, TimeUnit unit, A attachment, CompletionHandler<Integer, ? super A> handler) {
        checkConnected();
        complete(() -> channel.read(dst), attachment, handler);
    }

    @Override
    public <A> void read(ByteBuffer[] dsts, int offset, int length, long timeout, TimeUnit unit, A attachment,
            CompletionHandler<Long, ? super A> handler) {
        java.util.Objects.checkFromIndexSize(offset, length, dsts.length);
        checkConnected();
        complete(() -> channel.read(dsts, offset, length), attachment, handler);
    }

    @Override
    public Future<Integer> write(ByteBuffer src) {
        checkConnected();
        return future(() -> channel.write(src));
    }

    @Override
    public <A> void write(ByteBuffer src, long timeout, TimeUnit unit, A attachment, CompletionHandler<Integer, ? super A> handler) {
        checkConnected();
        complete(() -> channel.write(src), attachment, handler);
    }

    @Override
    public <A> void write(ByteBuffer[] srcs, int offset, int length, long timeout, TimeUnit unit, A attachment,
            CompletionHandler<Long, ? super A> handler) {
        java.util.Objects.checkFromIndexSize(offset, length, srcs.length);
        checkConnected();
        complete(() -> channel.write(srcs, offset, length), attachment, handler);
    }

    @Override
    public AsynchronousSocketChannel bind(SocketAddress local) throws IOException {
        channel.bind(local);
        return this;
    }

    @Override
    public <T> AsynchronousSocketChannel setOption(SocketOption<T> name, T value) throws IOException {
        channel.setOption(name, value);
        return this;
    }

    @Override public <T> T getOption(SocketOption<T> name) throws IOException { return channel.getOption(name); }
    @Override public Set<SocketOption<?>> supportedOptions() { return channel.supportedOptions(); }

    @Override
    public AsynchronousSocketChannel shutdownInput() throws IOException {
        channel.shutdownInput();
        return this;
    }

    @Override
    public AsynchronousSocketChannel shutdownOutput() throws IOException {
        channel.shutdownOutput();
        return this;
    }

    @Override public SocketAddress getRemoteAddress() throws IOException { return channel.getRemoteAddress(); }
    @Override public SocketAddress getLocalAddress() throws IOException { return channel.getLocalAddress(); }
    @Override public boolean isOpen() { return channel.isOpen(); }
    @Override public void close() throws IOException { channel.close(); }

    @Override
    public String toString() {
        return channel.toString().replace("SocketChannel", "AsynchronousSocketChannel");
    }
}
