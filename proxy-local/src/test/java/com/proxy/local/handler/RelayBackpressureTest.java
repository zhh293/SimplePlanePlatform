package com.proxy.local.handler;

import com.proxy.common.filter.Invocation;
import com.proxy.common.filter.Invoker;
import com.proxy.common.filter.Response;
import com.proxy.common.model.ProxyMessage.MessageType;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RelayBackpressureTest {
    private static final class Gate implements Invoker {
        final List<Invocation> calls = new CopyOnWriteArrayList<>();
        volatile boolean writable = true;
        volatile Runnable listener;

        public CompletableFuture<Response> invoke(Invocation invocation) {
            calls.add(invocation);
            return CompletableFuture.completedFuture(Response.ok());
        }

        @Override public boolean isWritable(long streamId) { return writable; }

        @Override public void whenWritable(long streamId, Runnable action) { listener = action; }
    }

    @Test void pausesLocalReadsUntilStreamReportsCapacity() {
        Gate gate = new Gate();
        EmbeddedChannel browser = new EmbeddedChannel(new RelayHandler(gate, "target", 443, 9L));
        try {
            gate.writable = false;
            browser.writeInbound(Unpooled.wrappedBuffer(new byte[64]));

            assertFalse(browser.config().isAutoRead(), "Congested stream must stop local reads");
            assertEquals(MessageType.DATA, gate.calls.get(0).getType());
            Runnable resume = gate.listener;
            assertTrue(resume != null, "Pause must register exactly one resume signal");

            gate.writable = true;
            resume.run();
            browser.runPendingTasks();
            assertTrue(browser.config().isAutoRead(), "Drained stream must resume local reads");
        } finally {
            browser.finishAndReleaseAll();
        }
    }

    @Test void writableStreamNeverPausesOrRegistersASignal() {
        Gate gate = new Gate();
        EmbeddedChannel browser = new EmbeddedChannel(new RelayHandler(gate, "target", 443, 10L));
        try {
            browser.writeInbound(Unpooled.wrappedBuffer(new byte[64]));

            assertTrue(browser.config().isAutoRead());
            assertNull(gate.listener);
        } finally {
            browser.finishAndReleaseAll();
        }
    }
}
