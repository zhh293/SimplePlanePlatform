package com.proxy.remote.outbound;

import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OutboundSessionDownloadBackpressureTest {

    private static final class CapacityChannel extends EmbeddedChannel {
        private final io.netty.channel.ChannelInboundHandlerAdapter probe =
                new io.netty.channel.ChannelInboundHandlerAdapter();
        volatile boolean writable;

        CapacityChannel(boolean writable) {
            this.writable = writable;
            pipeline().addLast(probe);
        }

        @Override public boolean isWritable() {
            return writable;
        }

        io.netty.channel.ChannelHandlerContext context() {
            return pipeline().context(probe);
        }

        void setWritable(boolean value) {
            writable = value;
            pipeline().fireChannelWritabilityChanged();
        }
    }

    @Test void uploadAndDownloadPauseAndResumeIndependently() {
        CapacityChannel inbound = new CapacityChannel(true);
        CapacityChannel target = new CapacityChannel(false);
        OutboundSession session = new OutboundSession(inbound.context(), "example.com", 443, "test:2", 2L);
        try {
            assertTrue(session.setOutboundChannel(target));
            assertFalse(inbound.config().isAutoRead());
            assertTrue(target.config().isAutoRead());
            inbound.setWritable(false);
            assertFalse(target.config().isAutoRead());
            target.setWritable(true);
            assertTrue(inbound.config().isAutoRead());
            assertFalse(target.config().isAutoRead());
            inbound.setWritable(true);
            assertTrue(target.config().isAutoRead());
            target.setWritable(false);
            assertFalse(inbound.config().isAutoRead());
            target.setWritable(true);
            assertTrue(inbound.config().isAutoRead());
        } finally {
            session.close();
            inbound.finishAndReleaseAll();
            target.finishAndReleaseAll();
        }
    }

    @Test void pausesTargetReadsWhenTheTunnelStreamCannotAcceptMoreData() {
        CapacityChannel inbound = new CapacityChannel(true);
        EmbeddedChannel target = new EmbeddedChannel();
        OutboundSession session = new OutboundSession(
                inbound.context(), "example.com", 443, "test:1", 1L);
        try {
            assertTrue(session.setOutboundChannel(target));

            inbound.setWritable(false);
            assertFalse(target.config().isAutoRead(),
                    "unwritable tunnel must stop reading the target connection");

            inbound.setWritable(true);
            assertTrue(target.config().isAutoRead(),
                    "drained tunnel must resume reading the target connection");
        } finally {
            session.close();
            inbound.finishAndReleaseAll();
            target.finishAndReleaseAll();
        }
    }
}
