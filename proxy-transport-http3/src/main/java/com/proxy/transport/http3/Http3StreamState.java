package com.proxy.transport.http3;

import com.proxy.common.model.ProxyMessage;
import io.netty.handler.codec.quic.QuicStreamChannel;

import java.util.ArrayDeque;
import java.util.Deque;

final class Http3StreamState {
    enum Phase { OPENING, WAITING_RESPONSE, READY, FAILED, CLOSED }

    final long streamId;
    boolean udp;
    final java.util.concurrent.atomic.AtomicInteger writes = new java.util.concurrent.atomic.AtomicInteger();
    final Deque<ProxyMessage> pending = new ArrayDeque<>();
    volatile QuicStreamChannel channel;
    volatile Phase phase = Phase.OPENING;
    long pendingBytes;
    /** Bytes submitted to the QUIC event loop whose write future is not done yet. */
    long inFlightBytes;
    long bufferedBytes() {
        return pendingBytes + inFlightBytes;
    }
    /** One-shot resume signal for an upstream producer paused by backpressure. */
    volatile Runnable writabilityListener;

    Http3StreamState(long streamId) {
        this.streamId = streamId;
    }
}
