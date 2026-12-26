package com.proxy.exchange.backpressure;

import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WritabilityReadGateTest {

    /** EmbeddedChannel whose writability the test controls directly. */
    private static final class CapacityChannel extends EmbeddedChannel {
        volatile boolean writable = true;

        @Override public boolean isWritable() {
            return writable;
        }

        void setWritable(boolean value) {
            writable = value;
            pipeline().fireChannelWritabilityChanged();
        }
    }

    @Test void pausesSourceReadsWhileCapacityIsUnwritableAndResumesAfterDrain() {
        CapacityChannel capacity = new CapacityChannel();
        EmbeddedChannel source = new EmbeddedChannel();
        try {
            WritabilityReadGate.install(capacity, source);
            assertTrue(source.config().isAutoRead(), "healthy capacity must not pause reads");

            capacity.setWritable(false);
            assertFalse(source.config().isAutoRead(), "unwritable capacity must pause the source");

            capacity.setWritable(true);
            assertTrue(source.config().isAutoRead(), "drained capacity must resume the source");
        } finally {
            source.finishAndReleaseAll();
            capacity.finishAndReleaseAll();
        }
    }

    @Test void installPausesImmediatelyWhenCapacityIsAlreadyUnwritable() {
        CapacityChannel capacity = new CapacityChannel();
        capacity.writable = false;
        EmbeddedChannel source = new EmbeddedChannel();
        try {
            WritabilityReadGate.install(capacity, source);
            assertFalse(source.config().isAutoRead());
        } finally {
            source.finishAndReleaseAll();
            capacity.finishAndReleaseAll();
        }
    }

    @Test void installReusesTheSameGate() {
        CapacityChannel capacity = new CapacityChannel();
        EmbeddedChannel first = new EmbeddedChannel();
        EmbeddedChannel second = new EmbeddedChannel();
        try {
            WritabilityReadGate one = WritabilityReadGate.install(capacity, first);
            WritabilityReadGate two = WritabilityReadGate.install(capacity, second);
            assertTrue(one == two, "one gate per capacity channel");

            capacity.setWritable(false);
            assertTrue(first.config().isAutoRead(), "old source must no longer be controlled");
            assertFalse(second.config().isAutoRead(), "current source must be paused");
        } finally {
            first.finishAndReleaseAll();
            second.finishAndReleaseAll();
            capacity.finishAndReleaseAll();
        }
    }
}
