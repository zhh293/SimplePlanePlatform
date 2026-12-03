package com.proxy.transport.http3;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Backpressure decisions that do not need a live QUIC channel. */
class Http3BackpressureStateTest {
    @Test void preReadyStreamBuffersUntilHighWatermark() {
        Http3StreamState state = new Http3StreamState(1);
        assertTrue(Http3Client.hasCapacity(state));
        state.pendingBytes = Http3Client.BACKPRESSURE_HIGH_WATERMARK - 1;
        assertTrue(Http3Client.hasCapacity(state));
        state.pendingBytes = Http3Client.BACKPRESSURE_HIGH_WATERMARK;
        assertFalse(Http3Client.hasCapacity(state));
    }

    @Test void readyStreamWithoutActiveChannelIsNotWritable() {
        Http3StreamState state = new Http3StreamState(2);
        state.phase = Http3StreamState.Phase.READY;
        assertFalse(Http3Client.hasCapacity(state));
    }

    @Test void pendingBytesAreClearedBeforeAReadyStreamIsReevaluated() {
        Http3StreamState state = new Http3StreamState(3);
        state.phase = Http3StreamState.Phase.WAITING_RESPONSE;
        state.pendingBytes = Http3Client.BACKPRESSURE_HIGH_WATERMARK;
        assertFalse(Http3Client.hasCapacity(state));
        state.pendingBytes = 0;
        state.phase = Http3StreamState.Phase.READY;
        assertFalse(Http3Client.hasCapacity(state), "No channel means the stream cannot send yet");
    }
}
