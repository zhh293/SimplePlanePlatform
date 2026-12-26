package com.proxy.transport.http3;

import java.util.LinkedHashSet;

/** One reservation per message, retained across pending -> in-flight transitions. */
final class Http3WriteBudget {
    private final long low;
    private final long high;
    private final long limit;
    private final LinkedHashSet<Http3StreamState> waiting = new LinkedHashSet<>();
    private long used;
    private boolean paused;

    Http3WriteBudget(long low, long high, long limit) {
        if (low <= 0 || low >= high || high > limit) {
            throw new IllegalArgumentException("Expected 0 < connection low < high <= hard limit");
        }
        this.low = low;
        this.high = high;
        this.limit = limit;
    }

    synchronized boolean reserve(long bytes) {
        if (bytes > limit - used) return false;
        used += bytes;
        if (used >= high) paused = true;
        return true;
    }

    /** The releasing stream may be different from every paused producer. */
    synchronized boolean release(long bytes) {
        used -= bytes;
        if (!paused || used >= low) return false;
        paused = false;
        return !waiting.isEmpty();
    }

    synchronized boolean isWritable() {
        return !paused;
    }

    synchronized long usedBytes() {
        return used;
    }

    // Check and register together so a concurrent drain cannot miss a waiter.
    synchronized boolean awaitCapacity(Http3StreamState stream) {
        if (!paused) return false;
        waiting.add(stream);
        return true;
    }

    synchronized void remove(Http3StreamState stream) {
        waiting.remove(stream);
    }

    // Never take a stream lock or invoke callbacks under the connection lock.
    synchronized Http3StreamState pollWritable() {
        if (paused || waiting.isEmpty()) return null;
        java.util.Iterator<Http3StreamState> iterator = waiting.iterator();
        Http3StreamState stream = iterator.next();
        iterator.remove();
        return stream;
    }
}
