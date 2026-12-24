package com.proxy.transport.http3;

import org.junit.jupiter.api.Test;
import java.util.concurrent.Executors;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Backpressure decisions that do not need a live QUIC channel. */
class Http3BackpressureStateTest {
    @Test void pendingAndSubmittedBytesShareOneStreamWatermark() {
        Http3StreamState stream = new Http3StreamState(1);
        stream.pendingBytes = Http3Client.BACKPRESSURE_HIGH_WATERMARK - 100;
        stream.inFlightBytes = 100;
        assertFalse(Http3Client.hasCapacity(stream));
        stream.inFlightBytes--;
        assertTrue(Http3Client.hasCapacity(stream));
    }

    @Test void connectionWakesUniqueLiveWaitersInOrderOnlyBelowLowWatermark() {
        Http3WriteBudget budget = new Http3WriteBudget(8, 16, 32);
        Http3StreamState first = new Http3StreamState(1);
        Http3StreamState closed = new Http3StreamState(2);
        Http3StreamState last = new Http3StreamState(3);
        assertTrue(budget.reserve(15));
        assertTrue(budget.isWritable());
        assertTrue(budget.reserve(1));
        assertFalse(budget.isWritable());
        assertTrue(budget.awaitCapacity(first));
        assertTrue(budget.awaitCapacity(first));
        assertTrue(budget.awaitCapacity(closed));
        assertTrue(budget.awaitCapacity(last));
        budget.remove(closed);
        assertFalse(budget.release(8));
        assertFalse(budget.isWritable());
        assertNull(budget.pollWritable());
        assertTrue(budget.release(1));
        assertSame(first, budget.pollWritable());
        assertTrue(budget.reserve(9));
        assertNull(budget.pollWritable());
        assertTrue(budget.release(16));
        assertSame(last, budget.pollWritable());
        assertNull(budget.pollWritable());
        assertFalse(budget.awaitCapacity(first));
        assertEquals(0, budget.usedBytes());
    }

    @Test void concurrentStreamsCannotOverbookTheConnection() throws Exception {
        Http3WriteBudget budget = new Http3WriteBudget(8, 16, 32);
        java.util.concurrent.ExecutorService workers = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger accepted = new AtomicInteger();
        try {
            for (int i = 0; i < 256; i++) {
                workers.submit(() -> {
                    start.await();
                    if (budget.reserve(1)) accepted.incrementAndGet();
                    return null;
                });
            }
            start.countDown();
            workers.shutdown();
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
            assertEquals(32, accepted.get());
            assertEquals(32, budget.usedBytes());
            assertFalse(budget.reserve(1));
            budget.release(32);
            assertTrue(budget.isWritable());
            assertEquals(0, budget.usedBytes());
        } finally {
            workers.shutdownNow();
        }
    }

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
