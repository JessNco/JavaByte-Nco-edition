package dev.javabyte.env;

import java.nio.channels.CancelledKeyException;
import java.nio.channels.ClosedSelectorException;
import java.nio.channels.IllegalSelectorException;
import java.nio.channels.SelectableChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.spi.AbstractSelectableChannel;
import java.nio.channels.spi.AbstractSelectionKey;
import java.nio.channels.spi.AbstractSelector;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * A {@code Selector} over simulated channels. It asks no operating system anything: a key is
 * ready for whatever its {@link SimSocketChannel} says it is ready for.
 *
 * <p>The superclass is built without a selector provider. The only channels it accepts are
 * the emulator's own; nothing else a guest can hold is a selectable channel.
 *
 * <p>The methods here never wait. {@code select()} with nothing ready returns 0, as a select
 * that was woken up does. The waiting a program expects (until a key is ready, the timeout
 * passes or another thread calls {@code wakeup}) is done by the stub for {@code select}, on the
 * emulator's scheduler and in virtual time, around {@link #wouldSelect()}.
 */
public final class SimSelector extends AbstractSelector {

    private final Set<SelectionKey> keys = new LinkedHashSet<>();
    private final Set<SelectionKey> selected = new LinkedHashSet<>();
    private boolean wokenUp;

    public SimSelector() {
        super(null);
    }

    /**
     * True if a select would return at once: a registered channel is ready for something its
     * key is interested in, {@code wakeup} was called, or the selector is closed.
     */
    public synchronized boolean wouldSelect() {
        if (wokenUp || !isOpen()) {
            return true;
        }
        for (SelectionKey key : keys) {
            if (key.isValid() && ((Key) key).ready() != 0) {
                return true;
            }
        }
        return false;
    }

    /** True if any key is still registered: with none, nothing can ever make a select return. */
    public synchronized boolean hasKeys() {
        return !keys.isEmpty();
    }

    @Override
    protected SelectionKey register(AbstractSelectableChannel channel, int ops, Object attachment) {
        if (!(channel instanceof SimSocketChannel simulated)) {
            throw new IllegalSelectorException();
        }
        Key key = new Key(this, simulated, ops);
        key.attach(attachment);
        synchronized (this) {
            requireOpen();
            keys.add(key);
        }
        return key;
    }

    private void requireOpen() {
        if (!isOpen()) {
            throw new ClosedSelectorException();
        }
    }

    @Override
    public synchronized Set<SelectionKey> keys() {
        requireOpen();
        return Collections.unmodifiableSet(keys);
    }

    /** As on a JDK selector, keys can be removed from this set by the program but not added. */
    @Override
    public synchronized Set<SelectionKey> selectedKeys() {
        requireOpen();
        return new java.util.AbstractSet<>() {
            @Override public java.util.Iterator<SelectionKey> iterator() { return selected.iterator(); }
            @Override public int size() { return selected.size(); }
            @Override public boolean contains(Object key) { return selected.contains(key); }
            @Override public boolean remove(Object key) { return selected.remove(key); }
            @Override public void clear() { selected.clear(); }
        };
    }

    @Override
    public synchronized int selectNow() {
        requireOpen();
        wokenUp = false;
        // A cancelled key leaves the selector at the next selection, not at cancel().
        Set<SelectionKey> cancelled = cancelledKeys();
        synchronized (cancelled) {
            for (SelectionKey key : cancelled) {
                keys.remove(key);
                selected.remove(key);
                deregister((AbstractSelectionKey) key);
            }
            cancelled.clear();
        }
        int updated = 0;
        for (SelectionKey each : keys) {
            Key key = (Key) each;
            int ready = key.isValid() ? key.ready() : 0;
            if (ready == 0) {
                continue;
            }
            if (selected.add(key)) {
                key.readyOps = ready;
                updated++;
            } else if ((key.readyOps | ready) != key.readyOps) {
                key.readyOps |= ready;
                updated++;
            }
        }
        return updated;
    }

    @Override public int select(long timeout) {
        if (timeout < 0) {
            throw new IllegalArgumentException("Negative timeout");
        }
        return selectNow();
    }

    @Override public int select() { return selectNow(); }

    @Override
    public synchronized Selector wakeup() {
        wokenUp = true;
        return this;
    }

    @Override
    protected synchronized void implCloseSelector() {
        for (SelectionKey key : keys) {
            key.cancel();
        }
        for (SelectionKey key : keys) {
            deregister((AbstractSelectionKey) key);
        }
        keys.clear();
        selected.clear();
    }

    /** A channel's registration with a selector. */
    private static final class Key extends AbstractSelectionKey {
        private final SimSelector selector;
        private final SimSocketChannel channel;
        private int interestOps;
        private int readyOps;

        Key(SimSelector selector, SimSocketChannel channel, int interestOps) {
            this.selector = selector;
            this.channel = channel;
            this.interestOps = interestOps;
        }

        /** What the channel is ready for now, of what this key is interested in. */
        int ready() {
            return channel.readyOps() & interestOps;
        }

        @Override public SelectableChannel channel() { return channel; }
        @Override public Selector selector() { return selector; }

        @Override
        public int interestOps() {
            requireValid();
            return interestOps;
        }

        @Override
        public SelectionKey interestOps(int ops) {
            requireValid();
            if ((ops & ~channel.validOps()) != 0) {
                throw new IllegalArgumentException();
            }
            interestOps = ops;
            return this;
        }

        @Override
        public int readyOps() {
            requireValid();
            return readyOps;
        }

        private void requireValid() {
            if (!isValid()) {
                throw new CancelledKeyException();
            }
        }
    }
}
