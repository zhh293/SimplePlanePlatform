package com.proxy.exchange.backpressure;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.util.AttributeKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Pauses a source channel's reads while a capacity channel is not writable.
 * <p>
 * Download direction has two capacity points:
 * <ul>
 *   <li>Local browser TCP socket: when it stops draining, the local tunnel
 *       stream must stop reading so the transport's receive window closes.</li>
 *   <li>Remote tunnel stream: when its send window is exhausted, the target
 *       TCP connection must stop being read.</li>
 * </ul>
 * This handler is installed on the capacity channel. It only observes
 * {@code channelWritabilityChanged} and toggles {@code autoRead} on the source
 * channel; it never buffers or drops application data.
 */
public final class WritabilityReadGate extends ChannelInboundHandlerAdapter {

    private static final Logger log = LoggerFactory.getLogger(WritabilityReadGate.class);
    private static final AttributeKey<WritabilityReadGate> KEY =
            AttributeKey.valueOf("proxy.writabilityReadGate");
    private static final String HANDLER_NAME = "writability-read-gate";

    private final Channel capacity;
    private volatile Channel source;
    private volatile boolean paused;
    private volatile boolean handlerReady;

    private WritabilityReadGate(Channel capacity, Channel source) {
        this.capacity = capacity;
        this.source = source;
    }

    /**
     * Installs (or reuses) a gate on {@code capacity} and points it at
     * {@code source}. Safe to call on every data message.
     */
    public static WritabilityReadGate install(Channel capacity, Channel source) {
        WritabilityReadGate gate;
        synchronized (capacity) {
            gate = capacity.attr(KEY).get();
            if (gate == null) {
                gate = new WritabilityReadGate(capacity, source);
                capacity.attr(KEY).set(gate);
            }
        }
        gate.attachSource(source);
        gate.installHandler();
        if (gate.handlerReady) gate.refresh();
        return gate;
    }

    private synchronized void attachSource(Channel newSource) {
        if (newSource == null || newSource == source) return;
        Channel old = source;
        source = newSource;
        if (paused) {
            if (old != null && old.isActive()) old.config().setAutoRead(true);
            if (newSource.isActive()) newSource.config().setAutoRead(false);
        }
    }

    private void installHandler() {
        if (handlerReady) return;
        Runnable task = () -> {
            if (handlerReady) return;
            try {
                if (capacity.isOpen() && capacity.pipeline().context(this) == null) {
                    capacity.pipeline().addLast(HANDLER_NAME, this);
                }
                handlerReady = true;
                refresh();
            } catch (RuntimeException unavailable) {
                // The pipeline is being torn down. No listener means no pause,
                // which is safer than pausing a source that can never resume.
                log.debug("Cannot install downstream read gate on {}", capacity, unavailable);
            }
        };
        if (capacity.eventLoop().inEventLoop()) {
            task.run();
        } else {
            try {
                capacity.eventLoop().execute(task);
            } catch (java.util.concurrent.RejectedExecutionException stopped) {
                // The capacity channel is shutting down. Do not pause the source
                // with no way to observe a later resume event.
            }
        }
    }

    /** Re-evaluates the current capacity state; public for deterministic tests. */
    public void refresh() {
        if (!capacity.isActive()) return;
        if (capacity.isWritable()) {
            resume();
        } else {
            pause();
        }
    }

    private synchronized void pause() {
        if (paused) return;
        paused = true;
        Channel target = source;
        if (target != null && target.isActive()) {
            log.debug("Downstream backpressure: pausing reads on {}", target);
            target.config().setAutoRead(false);
        }
    }

    private synchronized void resume() {
        if (!paused) return;
        paused = false;
        Channel target = source;
        if (target != null && target.isActive()) {
            log.debug("Downstream backpressure: resuming reads on {}", target);
            target.config().setAutoRead(true);
        }
    }

    @Override
    public void channelWritabilityChanged(ChannelHandlerContext ctx) throws Exception {
        refresh();
        super.channelWritabilityChanged(ctx);
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        // A closed capacity channel can never fire a writable event again.
        resume();
        super.channelInactive(ctx);
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) throws Exception {
        // Never leave the source permanently paused if the capacity channel
        // is removed before it drains.
        resume();
        super.handlerRemoved(ctx);
    }
}
