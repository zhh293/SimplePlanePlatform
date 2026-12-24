package com.proxy.transport.http3;

import com.proxy.common.crypto.Cipher;
import com.proxy.common.crypto.CipherConfig;
import com.proxy.common.model.ProxyMessage;
import com.proxy.common.model.URL;
import com.proxy.common.spi.ExtensionLoader;
import com.proxy.common.transport.Client;
import com.proxy.common.transport.MessageHandler;
import com.proxy.transport.http3.handler.Http3CipherDecodeHandler;
import com.proxy.transport.http3.handler.Http3CipherEncodeHandler;
import com.proxy.transport.http3.handler.Http3ProxyMessageDecoder;
import com.proxy.transport.http3.handler.Http3ProxyMessageEncoder;
import com.proxy.transport.http3.handler.Http3StreamHandler;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.ChannelPromise;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.handler.codec.quic.QuicStreamChannel;
import io.netty.util.concurrent.Future;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** Client implementation mapping each logical streamId to one HTTP/3 request stream. */
public final class Http3Client implements Client {
    private static final Logger log = LoggerFactory.getLogger(Http3Client.class);

    /**
     * The app-level queue is only the in-flight tail. The real "can write"
     * signal is {@link QuicStreamChannel#isWritable()}, which maps directly to
     * the QUIC stream capacity. Pending plus already-submitted-but-unfinished
     * bytes are counted here, so a slow QUIC event loop cannot bypass the
     * window. The 4 MiB/64 MiB hard limits below remain fail-safes. The
     * system-property overrides exist for reproducible A/B measurements.
     */
    static final long BACKPRESSURE_HIGH_WATERMARK =
            Long.getLong("proxy.http3.backpressureHighWatermark", 256 * 1024L);
    static final long BACKPRESSURE_LOW_WATERMARK =
            Long.getLong("proxy.http3.backpressureLowWatermark", 64 * 1024L);

    private final AtomicLong receivedMessages = new AtomicLong();
    private final AtomicLong submittedMessages = new AtomicLong();
    private final URL url;
    private final MessageHandler messageHandler;
    private final Http3Connection connection;
    private final ConcurrentHashMap<Long, Http3StreamState> streams = new ConcurrentHashMap<>();
    private final Http3WriteBudget budget;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final ScheduledExecutorService reconnectScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "http3-reconnect");
        thread.setDaemon(true);
        return thread;
    });

    public Http3Client(URL url, MessageHandler handler) {
        if (!(handler instanceof ChannelHandler)) {
            throw new IllegalArgumentException("MessageHandler must also implement ChannelHandler for HTTP/3 client pipeline: "
                    + handler.getClass().getName());
        }
        this.url = url;
        long limit = url.getParameter("http3.connectionPendingHardLimit", 67108864L);
        long high = url.getParameter("http3.connectionHighWatermark", Math.min(16L << 20, limit / 2));
        budget = new Http3WriteBudget(url.getParameter("http3.connectionLowWatermark", high / 2), high, limit);
        this.messageHandler = handler;
        createCipher(url); // Validate suite/key before connecting; stream state is never shared.
        this.connection = new Http3Connection(url);
        try {
            connection.connect();
            attachConnectionListener();
            if (Boolean.getBoolean("proxy.http3.diagnostics")) reconnectScheduler.scheduleWithFixedDelay(this::diagnostics, 3, 3, TimeUnit.SECONDS);
        } catch (Exception e) {
            connection.close();
            throw new IllegalStateException("Failed to establish HTTP/3 connection to " + url.getAddress(), e);
        }
    }

    @Override
    public void send(ProxyMessage message) {
        if (message == null) {
            throw new IllegalArgumentException("message must not be null");
        }
        if (!isAvailable()) {
            throw new IllegalStateException("HTTP/3 connection is not available");
        }
        submittedMessages.incrementAndGet();
        long streamId = message.getStreamId();
        Http3StreamState state = streams.get(streamId);
        if (state == null) {
            if (message.getType() != ProxyMessage.MessageType.CONNECT
                    && !message.getType().opensUdp()) {
                throw new IllegalStateException("No open HTTP/3 stream for " + streamId);
            }
            Http3StreamState candidate = new Http3StreamState(streamId);
            candidate.udp = message.getType().opensUdp();
            Http3StreamState existing = streams.putIfAbsent(streamId, candidate);
            state = existing != null ? existing : openStream(candidate);
        }
        synchronized (state) {
            if (state.phase == Http3StreamState.Phase.FAILED || state.phase == Http3StreamState.Phase.CLOSED) {
                throw new IllegalStateException("HTTP/3 stream is closed: " + streamId);
            }
            QuicStreamChannel channel = state.channel;
            long bytes = estimatedBytes(message);
            long streamLimit = url.getParameter("http3.streamPendingHardLimit", 4194304L);
            if (bytes > streamLimit - state.bufferedBytes() || !budget.reserve(bytes)) {
                IllegalStateException failure = new IllegalStateException(
                        "HTTP/3 pending queue limit exceeded for stream " + streamId);
                failStream(state, failure);
                throw failure;
            }
            if (state.phase == Http3StreamState.Phase.READY && channel != null
                    && channel.isActive() && channel.isWritable()
                    && state.pending.isEmpty()
                    && canSubmit(state.inFlightBytes, bytes)) {
                write(state, channel, message, bytes);
                return;
            }
            state.pending.addLast(message);
            state.pendingBytes += bytes;
        }
    }

    private Http3StreamState openStream(Http3StreamState state) {
        ChannelInitializer<QuicStreamChannel> initializer = new ChannelInitializer<QuicStreamChannel>() {
            @Override
            protected void initChannel(QuicStreamChannel channel) {
                Cipher cipher = createCipher(url);
                synchronized (state) {
                    if (closed.get() || streams.get(state.streamId) != state
                            || state.phase == Http3StreamState.Phase.CLOSED
                            || state.phase == Http3StreamState.Phase.FAILED) {
                        channel.shutdown(io.netty.handler.codec.http3.Http3ErrorCode.H3_REQUEST_CANCELLED.code())
                                .addListener(ignored -> channel.close());
                        return;
                    }
                    state.channel = channel;
                    state.phase = Http3StreamState.Phase.WAITING_RESPONSE;
                }
                channel.attr(io.netty.util.AttributeKey.<Long>valueOf("proxy.logical.streamId"))
                        .set(state.streamId);
                channel.config().setOption(ChannelOption.WRITE_BUFFER_WATER_MARK,
                        new WriteBufferWaterMark(
                                url.getParameter("http3.writeBufferLowWaterMark", 262144),
                                url.getParameter("http3.writeBufferHighWaterMark", 1048576)));
                channel.pipeline().addLast("h3-stream", new Http3StreamHandler(false, url,
                        () -> markReady(state), () -> closeState(state), () -> flushPending(state)));
                channel.pipeline().addLast("h3-cipher-decode", new Http3CipherDecodeHandler(cipher,
                        url.getParameter("http3.maxProxyMessageBytes", 8388608) + 65536));
                channel.pipeline().addLast("h3-decoder", new Http3ProxyMessageDecoder(
                        ExtensionLoader.getLoader(com.proxy.common.codec.Codec.class).getDefaultExtension(),
                        url.getParameter("http3.maxProxyMessageBytes", 8388608)));
                channel.pipeline().addLast("h3-cipher-encode", new Http3CipherEncodeHandler(cipher,
                        url.getParameter("http3.maxProxyMessageBytes", 8388608) + 65536));
                channel.pipeline().addLast("h3-encoder", new Http3ProxyMessageEncoder(
                        ExtensionLoader.getLoader(com.proxy.common.codec.Codec.class).getDefaultExtension(),
                        url.getParameter("http3.maxProxyMessageBytes", 8388608)));
                channel.pipeline().addLast("diagnostic-rx", new io.netty.channel.ChannelInboundHandlerAdapter() {
                    @Override public void channelRead(io.netty.channel.ChannelHandlerContext ctx, Object msg) throws Exception {
                        receivedMessages.incrementAndGet();
                        ctx.fireChannelRead(msg);
                    }
                });
                channel.pipeline().addLast("exchange-handler", (ChannelHandler) messageHandler);
            }
        };
        Future<QuicStreamChannel> future = connection.openStream(initializer);
        future.addListener(f -> {
            if (!f.isSuccess()) {
                failStream(state, f.cause());
            }
        });
        return state;
    }

    private void markReady(Http3StreamState state) {
        synchronized (state) {
            if (state.phase == Http3StreamState.Phase.FAILED || state.phase == Http3StreamState.Phase.CLOSED) {
                return;
            }
            state.phase = Http3StreamState.Phase.READY;
        }
        flushPending(state);
    }

    private void flushPending(Http3StreamState state) {
        QuicStreamChannel channel;
        synchronized (state) {
            channel = state.channel;
            if (state.phase != Http3StreamState.Phase.READY || channel == null || !channel.isActive()
                    || !channel.isWritable()) {
                return;
            }
            // Keep admission and write submission under the same lock: a new
            // fast-path DATA must not overtake this stream's queued DATA.
            while (!state.pending.isEmpty() && state.phase == Http3StreamState.Phase.READY
                    && channel.isActive() && channel.isWritable()) {
                ProxyMessage message = state.pending.peekFirst();
                long bytes = estimatedBytes(message);
                if (!canSubmit(state.inFlightBytes, bytes)) {
                    break;
                }
                state.pending.removeFirst();
                state.pendingBytes -= bytes;
                write(state, channel, message, bytes);
            }
        }
        notifyWritable(state);
    }

    /** Hands the queued pause listener back to the producer once the stream has drained. */
    private void notifyWritable(Http3StreamState state) {
        Runnable listener;
        synchronized (state) {
            listener = state.writabilityListener;
            if (listener == null || state.bufferedBytes() >= BACKPRESSURE_LOW_WATERMARK
                    || state.phase != Http3StreamState.Phase.READY
                    || state.channel == null || !state.channel.isActive()
                    || !state.channel.isWritable() || budget.awaitCapacity(state)) {
                return;
            }
            state.writabilityListener = null;
        }
        listener.run();
    }

    /**
     * A single message larger than the window must still be admissible when
     * nothing else is in flight; otherwise it would sit in {@code pending}
     * forever waiting for a drain that can never happen.
     */
    static boolean canSubmit(long inFlightBytes, long messageBytes) {
        return inFlightBytes == 0
                || inFlightBytes + messageBytes <= BACKPRESSURE_HIGH_WATERMARK;
    }

    /** Package-visible so backpressure decisions can be tested without native QUIC. */
    static boolean hasCapacity(Http3StreamState state) {
        synchronized (state) {
            if (state.bufferedBytes() >= BACKPRESSURE_HIGH_WATERMARK) return false;
            if (state.phase != Http3StreamState.Phase.READY) return true;
            return state.channel != null && state.channel.isActive() && state.channel.isWritable();
        }
    }

    private void write(Http3StreamState state, QuicStreamChannel channel, ProxyMessage message, long bytes) {
        if (message.getType() == ProxyMessage.MessageType.UDP_OPEN
                && !Boolean.TRUE.equals(channel.attr(Http3StreamHandler.UDP_OPEN_SUPPORTED).get())) {
            releaseBytes(bytes);
            failStream(state, new IllegalStateException("Remote does not support framed UDP"));
            return;
        }
        boolean counted = state.udp && message.getType() == ProxyMessage.MessageType.DATA;
        if (counted && state.writes.incrementAndGet() > 64) {
            state.writes.decrementAndGet();
            releaseBytes(bytes);
            log.debug("UDP drop: HTTP/3 stream {} write task limit", state.streamId);
            return;
        }
        // Both callers hold the stream lock. A write failure on the QUIC
        // loop and normal completion share the same release path.
        state.inFlightBytes += bytes;
        ChannelPromise promise = channel.newPromise();
        promise.addListener(f -> {
            finishWrite(state, bytes, counted);
            if (f.isSuccess()) flushPending(state);
            else failStream(state, f.cause());
        });
        try {
            // Always enqueue, including from the QUIC event loop. An inline
            // write there could otherwise jump ahead of a browser event loop's
            // earlier write that is still waiting in this executor's queue.
            channel.eventLoop().execute(() -> {
                try {
                    channel.writeAndFlush(message, promise);
                } catch (RuntimeException error) {
                    promise.tryFailure(error);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException failure) {
            // The stopped loop cannot run promise listeners.
            finishWrite(state, bytes, counted);
            failStream(state, failure);
        }
    }

    private void finishWrite(Http3StreamState state, long bytes, boolean counted) {
        if (counted) state.writes.decrementAndGet();
        synchronized (state) {
            state.inFlightBytes -= bytes;
            releaseBytes(bytes);
        }
    }

    private void closeState(Http3StreamState state) {
        boolean notify;
        synchronized (state) {
            notify = state.phase != Http3StreamState.Phase.CLOSED && state.phase != Http3StreamState.Phase.FAILED;
            if (state.phase != Http3StreamState.Phase.FAILED) {
                state.phase = Http3StreamState.Phase.CLOSED;
            }
            releasePending(state);
        }
        streams.remove(state.streamId, state);
        if (notify) messageHandler.onStreamClosed(state.streamId, null);
        signalListener(state);
    }

    private void failStream(Http3StreamState state, Throwable cause) {
        failStream(state, cause, false);
    }

    private void failStream(Http3StreamState state, Throwable cause, boolean expectedClose) {
        synchronized (state) {
            if (state.phase == Http3StreamState.Phase.FAILED || state.phase == Http3StreamState.Phase.CLOSED) return;
            state.phase = Http3StreamState.Phase.FAILED;
            releasePending(state);
        }
        streams.remove(state.streamId, state);
        QuicStreamChannel channel = state.channel;
        if (channel != null && channel.isActive()) {
            channel.shutdown(io.netty.handler.codec.http3.Http3ErrorCode.H3_REQUEST_CANCELLED.code())
                    .addListener(ignored -> channel.close());
        }
        messageHandler.onStreamClosed(state.streamId, cause);
        signalListener(state);
        if (expectedClose) log.debug("UDP stream {} closed by caller", state.streamId);
        else log.warn("HTTP/3 stream {} failed locally: {}", state.streamId,
                    cause != null ? cause.getMessage() : "unknown");
    }

    private void releasePending(Http3StreamState state) {
        budget.remove(state);
        releaseBytes(state.pendingBytes);
        state.pending.clear();
        state.pendingBytes = 0;
    }

    private void releaseBytes(long bytes) {
        if (budget.release(bytes)) scheduleResumes();
    }

    // Release can happen under a stream lock. Defer cross-stream work and
    // recheck both watermarks as producers resume in FIFO order.
    private void scheduleResumes() {
        if (closed.get()) return;
        try {
            reconnectScheduler.execute(() -> {
                for (int i = 0; i < 16; i++) {
                    Http3StreamState stream = budget.pollWritable();
                    if (stream == null) return;
                    notifyWritable(stream);
                }
                scheduleResumes();
            });
        } catch (java.util.concurrent.RejectedExecutionException stopped) {
            if (!closed.get()) throw stopped;
        }
    }

    private void attachConnectionListener() {
        connection.channel().closeFuture().addListener(f -> {
            if (closed.get()) {
                return;
            }
            List<Http3StreamState> snapshot = new ArrayList<>(streams.values());
            for (Http3StreamState state : snapshot) {
                failStream(state, f.cause());
            }
            messageHandler.onDisconnected();
            scheduleReconnect();
        });
    }

    private void scheduleReconnect() {
        reconnectScheduler.schedule(() -> {
            if (closed.get() || connection.isActive()) {
                return;
            }
            try {
                connection.connect();
                attachConnectionListener();
                log.info("HTTP/3 QUIC reconnect succeeded to {}", url.getAddress());
            } catch (Exception e) {
                log.warn("HTTP/3 QUIC reconnect failed: {}", e.getMessage());
                scheduleReconnect();
            }
        }, 500, TimeUnit.MILLISECONDS);
    }

    private void diagnostics() {
        try {
            io.netty.handler.codec.quic.QuicChannel channel = connection.channel();
            if (channel == null) return;
            int opening = 0, waiting = 0, ready = 0;
            for (Http3StreamState state : streams.values()) {
                if (state.channel == null) opening++;
                else if (state.phase == Http3StreamState.Phase.READY) ready++;
                else waiting++;
            }
            log.info("QUIC_DIAG channel={} active={} parentActive={} writable={} opening={} waiting={} ready={} buffered={} submitted={} received={} streamCredit={}",
                    channel.id(), channel.isActive(), channel.parent().isActive(), channel.isWritable(), opening, waiting, ready,
                    budget.usedBytes(), submittedMessages.get(), receivedMessages.get(),
                    channel.peerAllowedStreams(io.netty.handler.codec.quic.QuicStreamType.BIDIRECTIONAL));
            channel.collectStats().addListener(f -> {
                if (f.isSuccess()) {
                    io.netty.handler.codec.quic.QuicConnectionStats st = (io.netty.handler.codec.quic.QuicConnectionStats) f.getNow();
                    log.info("QUIC_STATS channel={} recv={} sent={} lost={} retrans={} sentBytes={} recvBytes={}", channel.id(), st.recv(), st.sent(), st.lost(), st.retrans(), st.sentBytes(), st.recvBytes());
                }
            });
            channel.collectPathStats(0).addListener(f -> { if (f.isSuccess()) log.info("QUIC_PATH channel={} {}", channel.id(), f.getNow()); });
        } catch (Throwable error) { log.warn("QUIC diagnostics failed", error); }
    }

    private static long estimatedBytes(ProxyMessage message) {
        return 32L + (message.getHost() == null ? 0 : message.getHost().length() * 3L)
                + (message.getData() == null ? 0 : message.getData().length);
    }

    private static Cipher createCipher(URL url) {
        Cipher cipher = ExtensionLoader.getLoader(Cipher.class).newExtension(url.getParameter("cipher", "none"));
        String key = url.getParameter("cipherKey", "");
        cipher.init(key.isEmpty() ? new CipherConfig() : new CipherConfig(key.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        return cipher;
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            reconnectScheduler.shutdownNow();
            for (Http3StreamState state : new ArrayList<>(streams.values())) {
                failStream(state, new IllegalStateException("HTTP/3 client closed"), state.udp);
            }
            streams.clear();
            connection.close();
        }
    }

    @Override
    public void closeStream(long streamId) {
        Http3StreamState state = streams.remove(streamId);
        if (state != null) {
            failStream(state, new IllegalStateException("HTTP/3 stream closed by caller"), state.udp);
        }
    }

    @Override
    public boolean isAvailable() {
        return !closed.get() && connection.isActive();
    }

    @Override
    public boolean isWritable(long streamId) {
        Http3StreamState state = streams.get(streamId);
        return state == null || (hasCapacity(state) && budget.isWritable());
    }

    @Override
    public void whenWritable(long streamId, Runnable listener) {
        Http3StreamState state = streams.get(streamId);
        if (state == null || listener == null) return;
        synchronized (state) {
            state.writabilityListener = listener;
        }
        // The stream may have drained between the isWritable check and this call.
        flushPending(state);
    }

    private static void signalListener(Http3StreamState state) {
        Runnable listener;
        synchronized (state) {
            listener = state.writabilityListener;
            state.writabilityListener = null;
        }
        if (listener != null) listener.run();
    }

    @Override
    public int getActiveStreamCount() {
        int count = 0;
        for (Http3StreamState state : streams.values()) {
            QuicStreamChannel channel = state.channel;
            if (state.phase == Http3StreamState.Phase.READY && channel != null && channel.isActive()) {
                count++;
            }
        }
        return count;
    }
}
