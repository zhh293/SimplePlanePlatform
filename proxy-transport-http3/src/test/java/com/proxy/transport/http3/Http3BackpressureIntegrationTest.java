package com.proxy.transport.http3;

import com.proxy.common.model.ProxyMessage;
import com.proxy.common.model.URL;
import com.proxy.common.transport.MessageHandler;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.DatagramSocket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** Exercises backpressure across a real native QUIC loopback connection. */
class Http3BackpressureIntegrationTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void drainingOrClosingOneStreamResumesAnIdleSibling(boolean closeBlocked) throws Exception {
        Http3LoopbackIntegrationTest.TestCertificates certificate =
                Http3LoopbackIntegrationTest.TestCertificates.create();
        int port;
        try (DatagramSocket socket = new DatagramSocket(0)) { port = socket.getLocalPort(); }
        PausingHandler handler = new PausingHandler();
        URL url = new URL("proxy", "localhost", port)
                .addParameter("cipher", "none")
                .addParameter("http3.initialStreamWindow", 65536L)
                .addParameter("http3.connectionHighWatermark", 131072L)
                .addParameter("http3.connectionLowWatermark", 65536L)
                .addParameter("http3.caFile", certificate.ca().getAbsolutePath())
                .addParameter("http3.certificateFile", certificate.certificate().getAbsolutePath())
                .addParameter("http3.privateKeyFile", certificate.privateKey().getAbsolutePath());
        Http3Server server = new Http3Server(url, handler);
        Http3Client client = null;
        try {
            server.start();
            client = new Http3Client(url, new IgnoringHandler());
            client.send(ProxyMessage.builder().streamId(7L).type(ProxyMessage.MessageType.CONNECT).build());
            assertTrue(handler.paused.await(5, TimeUnit.SECONDS));
            client.send(ProxyMessage.builder().streamId(8L).type(ProxyMessage.MessageType.CONNECT).build());
            assertTrue(handler.siblingReady.await(5, TimeUnit.SECONDS));
            assertTrue(client.isWritable(8L));
            // More than the paused receiver's flow credit, but below the stream high watermark.
            client.send(ProxyMessage.builder().streamId(7L).type(ProxyMessage.MessageType.DATA)
                    .data(new byte[192 * 1024]).build());
            assertFalse(client.isWritable(8L));
            CountDownLatch resumed = new CountDownLatch(1);
            client.whenWritable(8L, resumed::countDown);
            assertFalse(resumed.await(150, TimeUnit.MILLISECONDS));
            if (closeBlocked) {
                // Leave another record queued behind the blocked write.
                client.send(ProxyMessage.builder().streamId(7L).type(ProxyMessage.MessageType.DATA)
                        .data(new byte[96 * 1024]).build());
                client.closeStream(7L);
            } else {
                handler.resumeReading();
            }
            assertTrue(resumed.await(10, TimeUnit.SECONDS));
            assertTrue(client.isWritable(8L));
            if (!closeBlocked) assertTrue(handler.received.await(5, TimeUnit.SECONDS));
        } finally {
            if (client != null) client.close();
            server.close();
            certificate.delete();
        }
    }

    @Test void pausedReceiverMakesTheStreamUnwritableUntilItReadsAgain() throws Exception {
        Http3LoopbackIntegrationTest.TestCertificates certificate =
                Http3LoopbackIntegrationTest.TestCertificates.create();
        int port;
        try (DatagramSocket socket = new DatagramSocket(0)) { port = socket.getLocalPort(); }
        PausingHandler serverHandler = new PausingHandler();
        Http3Server server = null;
        Http3Client client = null;
        try {
            URL serverUrl = new URL("proxy", "localhost", port)
                    .addParameter("cipher", "none")
                    .addParameter("http3.initialStreamWindow", 65536L)
                    .addParameter("http3.certificateFile", certificate.certificate().getAbsolutePath())
                    .addParameter("http3.privateKeyFile", certificate.privateKey().getAbsolutePath());
            server = new Http3Server(serverUrl, serverHandler);
            server.start();

            URL clientUrl = new URL("proxy", "localhost", port)
                    .addParameter("cipher", "none")
                    .addParameter("http3.caFile", certificate.ca().getAbsolutePath());
            client = new Http3Client(clientUrl, new IgnoringHandler());
            client.send(ProxyMessage.builder().streamId(7L).type(ProxyMessage.MessageType.CONNECT)
                    .data(new byte[]{1}).build());
            assertTrue(serverHandler.paused.await(5, TimeUnit.SECONDS), "Server did not pause its stream");

            CountDownLatch writableAgain = new CountDownLatch(1);
            // Writes are submitted to the QUIC event loop, so writability changes
            // asynchronously. Yield after each send instead of racing the loop.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            boolean throttled = false;
            while (!throttled && System.nanoTime() < deadline) {
                client.send(ProxyMessage.builder().streamId(7L)
                        .type(ProxyMessage.MessageType.DATA).data(new byte[8192]).build());
                for (int retry = 0; retry < 20 && !throttled; retry++) {
                    throttled = !client.isWritable(7L);
                    if (!throttled) Thread.sleep(5);
                }
            }
            assertTrue(throttled, "Client kept writing while the receiver was not reading");
            client.whenWritable(7L, writableAgain::countDown);

            serverHandler.resumeReading();
            assertTrue(writableAgain.await(10, TimeUnit.SECONDS), "Drain signal was never delivered");
        } finally {
            if (client != null) client.close();
            if (server != null) server.close();
            certificate.delete();
        }
    }

    @ChannelHandler.Sharable
    private static final class PausingHandler extends ChannelInboundHandlerAdapter implements MessageHandler {
        private final CountDownLatch paused = new CountDownLatch(1);
        private final CountDownLatch siblingReady = new CountDownLatch(1);
        private final CountDownLatch received = new CountDownLatch(1);
        private volatile ChannelHandlerContext stream;

        @Override public void channelRead(ChannelHandlerContext ctx, Object message) {
            if (!(message instanceof ProxyMessage)) return;
            ProxyMessage frame = (ProxyMessage) message;
            if (frame.getStreamId() == 8L) {
                siblingReady.countDown();
            } else if (paused.getCount() > 0) {
                stream = ctx;
                ctx.channel().config().setAutoRead(false);
                paused.countDown();
            } else if (frame.getData() != null && frame.getData().length == 192 * 1024) {
                received.countDown();
            }
        }

        void resumeReading() {
            ChannelHandlerContext ctx = stream;
            if (ctx != null) ctx.channel().config().setAutoRead(true);
        }

        @Override public void onMessage(ProxyMessage message) { }
        @Override public void onError(Throwable cause) { }
        @Override public void onDisconnected() { }
    }

    @ChannelHandler.Sharable
    private static final class IgnoringHandler extends ChannelInboundHandlerAdapter implements MessageHandler {
        @Override public void channelRead(ChannelHandlerContext ctx, Object message) { }
        @Override public void onMessage(ProxyMessage message) { }
        @Override public void onError(Throwable cause) { }
        @Override public void onDisconnected() { }
    }
}
