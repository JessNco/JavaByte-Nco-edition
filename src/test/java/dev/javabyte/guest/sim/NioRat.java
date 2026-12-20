package dev.javabyte.guest.sim;

import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousSocketChannel;
import java.nio.channels.CompletionHandler;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;

/**
 * Simulated remote-access tool that talks to its servers through {@code java.nio} instead of
 * {@code java.net.Socket}, in the three ways client code is written: a blocking
 * {@code SocketChannel}, a non-blocking one driven by a {@code Selector}, and an
 * {@code AsynchronousSocketChannel} with a completion handler.
 */
public final class NioRat {

    public static void main(String[] args) throws Exception {
        blocking();
        selecting();
        asynchronous();
        System.out.println("done");
    }

    /** One request and one reply over a blocking channel. */
    private static void blocking() throws Exception {
        try (SocketChannel channel = SocketChannel.open()) {
            boolean connected = channel.connect(new InetSocketAddress("blocking.nio.test", 7001));
            int sent = channel.write(text("HELLO blocking\n"));
            ByteBuffer reply = ByteBuffer.allocate(64);
            int count = channel.read(reply);
            System.out.println("blocking " + connected + " " + channel.isConnected() + " " + sent + " " + count
                    + " [" + text(reply) + "] end=" + channel.read(ByteBuffer.allocate(8))
                    + " " + channel.getRemoteAddress() + " " + (channel.socket().getChannel() == channel));
        }
    }

    /** The usual selector loop: connect, send when writable, read until the server hangs up. */
    private static void selecting() throws Exception {
        Selector selector = Selector.open();
        SocketChannel channel = SocketChannel.open();
        channel.configureBlocking(false);
        boolean immediate = channel.connect(new InetSocketAddress("selector.nio.test", 7002));
        channel.register(selector, SelectionKey.OP_CONNECT, "session");
        StringBuilder trace = new StringBuilder("selecting " + immediate + " " + channel.isConnectionPending());
        StringBuilder received = new StringBuilder();
        while (channel.isOpen()) {
            if (selector.select(5_000) == 0) {
                trace.append(" timeout");
                break;
            }
            for (Iterator<SelectionKey> keys = selector.selectedKeys().iterator(); keys.hasNext();) {
                SelectionKey key = keys.next();
                keys.remove();
                SocketChannel ready = (SocketChannel) key.channel();
                if (key.isConnectable()) {
                    trace.append(" connect=").append(ready.finishConnect()).append('/').append(key.attachment());
                    key.interestOps(SelectionKey.OP_WRITE);
                } else if (key.isWritable()) {
                    trace.append(" wrote=").append(ready.write(text("HELLO selector\n")));
                    key.interestOps(SelectionKey.OP_READ);
                } else if (key.isReadable()) {
                    ByteBuffer buffer = ByteBuffer.allocate(4);
                    int count = ready.read(buffer);
                    if (count < 0) {
                        trace.append(" eof");
                        key.cancel();
                        ready.close();
                    } else {
                        buffer.flip();
                        received.append(StandardCharsets.US_ASCII.decode(buffer));
                    }
                }
            }
        }
        selector.close();
        System.out.println(trace + " [" + received.toString().trim() + "] open=" + selector.isOpen());
    }

    /** Connect and write through futures, read through a completion handler. */
    private static void asynchronous() throws Exception {
        AsynchronousSocketChannel channel = AsynchronousSocketChannel.open();
        channel.connect(new InetSocketAddress("async.nio.test", 7003)).get();
        int sent = channel.write(text("HELLO async\n")).get();
        ByteBuffer buffer = ByteBuffer.allocate(64);
        String[] result = new String[1];
        channel.read(buffer, "attached", new CompletionHandler<Integer, String>() {
            @Override
            public void completed(Integer count, String attachment) {
                result[0] = count + " " + attachment + " [" + text(buffer) + "]";
            }

            @Override
            public void failed(Throwable error, String attachment) {
                result[0] = "failed " + error;
            }
        });
        for (int i = 0; i < 50 && result[0] == null; i++) {
            Thread.sleep(10);
        }
        System.out.println("async " + sent + " " + result[0] + " " + channel.getRemoteAddress());
        channel.close();
    }

    private static ByteBuffer text(String text) {
        return ByteBuffer.wrap(text.getBytes(StandardCharsets.US_ASCII));
    }

    /** What a buffer holds after a read, as text. */
    private static String text(ByteBuffer buffer) {
        buffer.flip();
        return StandardCharsets.US_ASCII.decode(buffer).toString().trim();
    }
}
