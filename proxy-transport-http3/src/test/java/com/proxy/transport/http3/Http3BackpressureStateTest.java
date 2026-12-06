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

    @Test void aSingleMessageLargerThanTheWindowIsAdmittedWhenNothingIsInFlight() {
        assertTrue(Http3Client.canSubmit(0, Http3Client.BACKPRESSURE_HIGH_WATERMARK + 1),
                "one oversized message must not deadlock behind the window");
        assertFalse(Http3Client.canSubmit(1, Http3Client.BACKPRESSURE_HIGH_WATERMARK),
                "a second message must wait for the in-flight tail to drain");
        assertTrue(Http3Client.canSubmit(Http3Client.BACKPRESSURE_HIGH_WATERMARK - 1, 1));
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
