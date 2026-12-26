package com.proxy.exchange.header;

import com.proxy.common.model.ProxyMessage;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExchangeHandlerDownloadBackpressureTest {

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

        ChannelHandlerContext context() {
            return pipeline().context(probe);
        }

        void setWritable(boolean value) {
            writable = value;
            pipeline().fireChannelWritabilityChanged();
        }
    }

    @Test void pausesTunnelReadsWhenBrowserCannotDrain() {
        CapacityChannel browser = new CapacityChannel(false);
        EmbeddedChannel tunnel = new EmbeddedChannel();
        try {
            ExchangeHandler handler = new ExchangeHandler();
            ConcurrentHashMap<Long, ChannelHandlerContext> registry = new ConcurrentHashMap<>();
            registry.put(9L, browser.context());
            handler.setStreamRegistry(registry);
            tunnel.pipeline().addLast(handler);

            tunnel.writeInbound(ProxyMessage.builder()
                    .streamId(9L)
                    .type(ProxyMessage.MessageType.DATA)
                    .data(new byte[64])
                    .build());

            assertFalse(tunnel.config().isAutoRead(),
                    "unwritable browser must stop tunnel reads and propagate flow control");

            browser.setWritable(true);
            assertTrue(tunnel.config().isAutoRead(), "drained browser must resume tunnel reads");
        } finally {
            tunnel.finishAndReleaseAll();
            browser.finishAndReleaseAll();
        }
    }
}
