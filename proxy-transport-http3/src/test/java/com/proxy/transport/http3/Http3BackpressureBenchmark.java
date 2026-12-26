package com.proxy.transport.http3;

import com.proxy.common.model.ProxyMessage;
import com.proxy.common.model.URL;
import com.proxy.common.transport.MessageHandler;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.util.ReferenceCountUtil;
import org.junit.jupiter.api.Test;

import java.net.DatagramSocket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Manual A/B benchmark: compare the 64 KiB/16 KiB pending-queue trigger with the
 * previous 1 MiB/256 KiB trigger. Run with:
 *
 * <pre>
 * -Dtest=Http3BackpressureBenchmark
 * -Dproxy.http3.backpressureHighWatermark=1048576
 * -Dproxy.http3.backpressureLowWatermark=262144
 * </pre>
 */
class Http3BackpressureBenchmark {
    private static final int TOTAL_BYTES = 16 * 1024 * 1024;
    private static final int CHUNK_BYTES = 16 * 1024;
    private static final int ROUNDS = 10;
    private static final long READ_INTERVAL_MS = 2;
    private static final long STREAM_ID = 7;

    @Test
    void compareQueueTriggers() throws Exception {
        System.out.println("BENCH_CONFIG high=" + Http3Client.BACKPRESSURE_HIGH_WATERMARK
                + " low=" + Http3Client.BACKPRESSURE_LOW_WATERMARK);
        Http3LoopbackIntegrationTest.TestCertificates certificate =
                Http3LoopbackIntegrationTest.TestCertificates.create();
        List<Result> results = new ArrayList<>();
        try {
            runOnce(certificate, TOTAL_BYTES / 4);
            for (int round = 0; round < ROUNDS; round++) {
                Result result = runOnce(certificate, TOTAL_BYTES);
                results.add(result);
                System.out.printf(
                        "BENCH_ROUND %d high=%d consumerMs=%.1f producerMs=%.1f throughputMiBps=%.2f pauses=%d pauseMs=%.1f firstPauseBytes=%d received=%d%n",
                        round,
                        Http3Client.BACKPRESSURE_HIGH_WATERMARK,
                        ms(result.consumerNanos),
                        ms(result.producerNanos),
                        result.bytes / 1048576.0 / (result.consumerNanos / 1_000_000_000.0),
                        result.pauses,
                        result.pauseNanos / 1_000_000.0,
                        result.firstPauseBytes,
                        result.received);
            }
        } finally {
            certificate.delete();
        }
        results.sort(Comparator.comparingLong(result -> result.consumerNanos));
        Result median = results.get(results.size() / 2);
        System.out.printf(
                "BENCH_MEDIAN high=%d low=%d consumerMs=%.1f producerMs=%.1f throughputMiBps=%.2f pauses=%d pauseMs=%.1f firstPauseBytes=%d received=%d%n",
                Http3Client.BACKPRESSURE_HIGH_WATERMARK,
                Http3Client.BACKPRESSURE_LOW_WATERMARK,
                ms(median.consumerNanos),
                ms(median.producerNanos),
                median.bytes / 1048576.0 / (median.consumerNanos / 1_000_000_000.0),
                median.pauses,
                median.pauseNanos / 1_000_000.0,
                median.firstPauseBytes,
                median.received);
    }

    private static Result runOnce(Http3LoopbackIntegrationTest.TestCertificates certificate, int totalBytes)
            throws Exception {
        int port;
        try (DatagramSocket socket = new DatagramSocket(0)) {
            port = socket.getLocalPort();
        }
        SlowConsumer consumer = new SlowConsumer(totalBytes, READ_INTERVAL_MS);
        Http3Server server = null;
        Http3Client client = null;
        try {
            URL serverUrl = new URL("proxy", "localhost", port)
                    .addParameter("cipher", "none")
                    .addParameter("http3.initialStreamWindow", 128 * 1024L)
                    .addParameter("http3.initialConnectionWindow", 4 * 1024 * 1024L)
                    .addParameter("http3.certificateFile", certificate.certificate().getAbsolutePath())
                    .addParameter("http3.privateKeyFile", certificate.privateKey().getAbsolutePath());
            server = new Http3Server(serverUrl, consumer);
            server.start();

            URL clientUrl = new URL("proxy", "localhost", port)
                    .addParameter("cipher", "none")
                    .addParameter("http3.caFile", certificate.ca().getAbsolutePath());
            client = new Http3Client(clientUrl, new IgnoringHandler());
            client.send(ProxyMessage.builder().streamId(STREAM_ID)
                    .type(ProxyMessage.MessageType.CONNECT).data(new byte[]{1}).build());
            assertTrue(consumer.connected.await(10, TimeUnit.SECONDS), "CONNECT was not observed");

            long start = System.nanoTime();
            long sent = 0;
            long pauses = 0;
            long pauseNanos = 0;
            long firstPauseBytes = -1;
            byte[] payload = new byte[CHUNK_BYTES];
            while (sent < totalBytes) {
                if (!client.isWritable(STREAM_ID)) {
                    if (firstPauseBytes < 0) {
                        firstPauseBytes = sent;
                    }
                    CountDownLatch writable = new CountDownLatch(1);
                    client.whenWritable(STREAM_ID, writable::countDown);
                    long pauseStart = System.nanoTime();
                    assertTrue(writable.await(30, TimeUnit.SECONDS), "whenWritable timed out");
                    pauseNanos += System.nanoTime() - pauseStart;
                    pauses++;
                    continue;
                }
                int chunk = (int) Math.min(CHUNK_BYTES, totalBytes - sent);
                byte[] data = chunk == payload.length ? payload : Arrays.copyOf(payload, chunk);
                client.send(ProxyMessage.builder().streamId(STREAM_ID)
                        .type(ProxyMessage.MessageType.DATA).data(data).build());
                sent += chunk;
                Thread.yield();
            }
            long producerNanos = System.nanoTime() - start;
            assertTrue(consumer.done.await(60, TimeUnit.SECONDS),
                    "Consumer timed out after " + consumer.received.get() + " bytes");
            long consumerNanos = System.nanoTime() - start;
            return new Result(totalBytes, producerNanos, consumerNanos, pauses, pauseNanos,
                    firstPauseBytes, consumer.received.get());
        } finally {
            if (client != null) {
                client.close();
            }
            if (server != null) {
                server.close();
            }
            consumer.close();
        }
    }

    private static double ms(long nanos) {
        return nanos / 1_000_000.0;
    }

    private static final class Result {
        final long bytes;
        final long producerNanos;
        final long consumerNanos;
        final long pauses;
        final long pauseNanos;
        final long firstPauseBytes;
        final long received;

        Result(long bytes, long producerNanos, long consumerNanos, long pauses, long pauseNanos,
               long firstPauseBytes, long received) {
            this.bytes = bytes;
            this.producerNanos = producerNanos;
            this.consumerNanos = consumerNanos;
            this.pauses = pauses;
            this.pauseNanos = pauseNanos;
            this.firstPauseBytes = firstPauseBytes;
            this.received = received;
        }
    }

    @ChannelHandler.Sharable
    private static final class SlowConsumer extends ChannelInboundHandlerAdapter implements MessageHandler {
        final CountDownLatch connected = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(1);
        final AtomicLong received = new AtomicLong();
        private final int totalBytes;
        private final long intervalMs;
        private ScheduledFuture<?> pump;

        SlowConsumer(int totalBytes, long intervalMs) {
            this.totalBytes = totalBytes;
            this.intervalMs = intervalMs;
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object message) {
            if (!(message instanceof ProxyMessage)) {
                ctx.fireChannelRead(message);
                return;
            }
            ProxyMessage proxyMessage = (ProxyMessage) message;
            if (proxyMessage.getType() == ProxyMessage.MessageType.CONNECT) {
                ctx.channel().config().setAutoRead(false);
                connected.countDown();
                pump = ctx.executor().scheduleAtFixedRate(() -> {
                    if (ctx.channel().isActive() && done.getCount() > 0) {
                        ctx.read();
                    }
                }, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
            } else if (proxyMessage.getType() == ProxyMessage.MessageType.DATA
                    && proxyMessage.getData() != null
                    && received.addAndGet(proxyMessage.getData().length) >= totalBytes) {
                done.countDown();
                ctx.channel().config().setAutoRead(true);
            }
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) throws Exception {
            done.countDown();
            super.channelInactive(ctx);
        }

        void close() {
            if (pump != null) {
                pump.cancel(false);
            }
        }

        @Override public void onMessage(ProxyMessage message) { }
        @Override public void onError(Throwable cause) { }
        @Override public void onDisconnected() { }
    }

    @ChannelHandler.Sharable
    private static final class IgnoringHandler extends ChannelInboundHandlerAdapter implements MessageHandler {
        @Override
        public void channelRead(ChannelHandlerContext ctx, Object message) {
            ReferenceCountUtil.release(message);
        }

        @Override public void onMessage(ProxyMessage message) { }
        @Override public void onError(Throwable cause) { }
        @Override public void onDisconnected() { }
    }
}
