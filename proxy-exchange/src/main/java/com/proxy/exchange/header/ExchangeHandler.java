package com.proxy.exchange.header;

import com.proxy.common.filter.Invocation;
import com.proxy.common.filter.Invoker;
import com.proxy.common.filter.Response;
import com.proxy.common.model.ProxyMessage;
import com.proxy.common.transport.FlowPermit;
import com.proxy.common.transport.MessageHandler;
import com.proxy.exchange.backpressure.WritabilityReadGate;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.util.AttributeKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 统一交换层消息处理器 —— 客户端与服务端共用
 * <p>
 * 设计灵感来自 Dubbo 的 ExchangeHandler：一个 Handler 同时处理请求和响应，
 * 通过构造时是否传入 {@link Invoker} 隐式区分角色：
 * <ul>
 *   <li>invoker != null → 服务端角色：收到请求 → invoke → 回写响应</li>
 *   <li>invoker == null → 客户端角色：收到响应 → DefaultFuture.received() 唤醒业务线程</li>
 * </ul>
 * </p>
 * <p>
 * 消息分发逻辑（统一入口 channelRead0）：
 * <ul>
 *   <li>requestId > 0 + 服务端：请求消息，构建 Invocation → invoke → 异步回写</li>
 *   <li>requestId > 0 + 客户端：响应消息，DefaultFuture.received() 唤醒业务线程</li>
 *   <li>requestId == 0：数据面消息（服务端透传/客户端按 streamId 路由写回浏览器）</li>
 * </ul>
 * </p>
 * <p>
 * 直接挂在 HTTP/2 Stream Pipeline 末端，统一处理客户端和服务端的所有消息。
 * </p>
 */
@ChannelHandler.Sharable
public class ExchangeHandler extends SimpleChannelInboundHandler<ProxyMessage> implements MessageHandler {

    private static final Logger log = LoggerFactory.getLogger(ExchangeHandler.class);

    /**
     * Channel Attribute Key —— 与 ProxyMessageDecoder 中的字符串必须完全相同。
     * Netty 的 AttributeKey.valueOf() 按名称复用实例，两处无需共享常量。
     */
    private static final AttributeKey<FlowPermit> PERMIT_KEY =
            AttributeKey.valueOf("proxy.flow.permit");

    /**
     * 服务端 Invoker 链引用（客户端为 null）
     */
    private final Invoker invoker;

    /**
     * streamId → 浏览器 ChannelHandlerContext 的路由表（客户端使用，服务端为 null）
     * <p>
     * 由 proxy-local 在启动时通过 setStreamRegistry() 注入，
     * 隧道建立/关闭时的注册/注销由 StreamChannelRegistry 管理。
     * </p>
     */
    private volatile ConcurrentHashMap<Long, ChannelHandlerContext> streamRegistry;
    private volatile ConcurrentHashMap<Long, com.proxy.common.exchange.DatagramReceiver> datagramRegistry;
    private final ConcurrentHashMap<Long, com.proxy.common.exchange.DatagramReceiver> ownedDatagrams = new ConcurrentHashMap<>();
    public void setDatagramRegistry(ConcurrentHashMap<Long, com.proxy.common.exchange.DatagramReceiver> receivers) {
        datagramRegistry = receivers;
    }
    private static final AttributeKey<Boolean> FRAMED_UDP = AttributeKey.valueOf("proxy.local.framedUdp");
    private static final AttributeKey<Long> STREAM_ID = AttributeKey.valueOf("proxy.logical.streamId");
    private static final AttributeKey<Boolean> UDP_ASSOCIATION = AttributeKey.valueOf("proxy.udp.association");
    private final ConcurrentHashMap<Long, PendingRequest> pendingRequests = new ConcurrentHashMap<>();
    // CONNECT futures finish before established streams; retain stream ownership until closure.
    private final java.util.Set<Long> ownedStreams = ConcurrentHashMap.newKeySet();
    private java.util.function.LongConsumer streamClosedListener = ignored -> { };

    public void setStreamClosedListener(java.util.function.LongConsumer listener) {
        streamClosedListener = java.util.Objects.requireNonNull(listener);
    }


    private static final class PendingRequest {
        final long streamId;
        final DefaultFuture future;
        PendingRequest(long streamId, DefaultFuture future) {
            this.streamId = streamId;
            this.future = future;
        }
    }

    // The UDP first packet is one-way: ownership must outlive the send itself.
    void ownDatagramStream(long id, com.proxy.common.transport.Client transport) {
        ChannelHandlerContext local = streamRegistry == null ? null : streamRegistry.get(id);
        if (local == null || !local.channel().isActive() || !ownedStreams.add(id)) {
            throw new IllegalStateException("No active local channel for UDP stream " + id);
        }
        local.channel().closeFuture().addListener(done -> {
            transport.closeStream(id);
            onStreamClosed(id, null);
        });
    }

    void trackRequest(long requestId, long streamId, DefaultFuture future, boolean cancelWithBrowser) {
        if (cancelWithBrowser) ownedStreams.add(streamId);
        if (cancelWithBrowser && datagramRegistry != null) {
            com.proxy.common.exchange.DatagramReceiver receiver = datagramRegistry.get(streamId);
            if (receiver != null) ownedDatagrams.put(streamId, receiver);
        }
        PendingRequest pending = new PendingRequest(streamId, future);
        pendingRequests.put(requestId, pending);
        future.whenComplete((response, error) -> pendingRequests.remove(requestId, pending));
        ChannelHandlerContext browser = streamRegistry != null ? streamRegistry.get(streamId) : null;
        if (cancelWithBrowser && browser != null) {
            io.netty.channel.ChannelFutureListener cancel = ignored ->
                    future.completeExceptionally(new java.nio.channels.ClosedChannelException());
            browser.channel().closeFuture().addListener(cancel);
            future.whenComplete((response, error) -> browser.channel().closeFuture().removeListener(cancel));
        }
    }

    // ==================== 构造器 ====================

    /**
     * 客户端构造 —— 不传 invoker，只处理响应和推送路由
     */
    public ExchangeHandler() {
        this(null);
    }

    /**
     * 通用构造 —— 传入 invoker 表示服务端角色
     *
     * @param invoker 已封装 Filter 链的调用器（服务端传入，客户端传 null）
     */
    public ExchangeHandler(Invoker invoker) {
        this.invoker = invoker;
    }

    // ==================== 核心分发逻辑 ====================

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, ProxyMessage message) throws Exception {
        if (message == null || message.getType() == null) {
            log.warn("Received null message or null type, ignoring");
            return;
        }
        if (invoker != null && message.getType() == ProxyMessage.MessageType.UDP_OPEN) {
            if (message.getRequestId() != 0 || message.getStreamId() == 0
                    || ctx.channel().attr(STREAM_ID).get() != null) {
                FlowPermit unused = ctx.channel().attr(PERMIT_KEY).getAndSet(null);
                if (unused != null) unused.release();
                ctx.close();
                return;
            }
            ctx.channel().attr(FRAMED_UDP).set(true);
        }
        if (message.getStreamId() != 0) ctx.channel().attr(STREAM_ID).set(message.getStreamId());

        // 读取并清除 Channel Attribute 中的 FlowPermit（ProxyMessageDecoder 在 fireChannelRead 前写入）
        // 背压关闭或客户端 pipeline 无 BackpressureHandler 时 attr 为 null → 使用 NOOP
        FlowPermit permit = ctx.channel().attr(PERMIT_KEY).getAndSet(null);
        if (permit == null) {
            permit = FlowPermit.NOOP;
        }

        long requestId = message.getRequestId();
        // 性能关键：数据面（requestId==0，DATA 帧）每帧都会进入此处，高频大流量下
        // 同步写日志会阻塞唯一的 IO EventLoop 线程，导致吞吐骤降。故数据面降级为 debug，
        // 仅控制面（requestId>0，CONNECT/DISCONNECT）保留 info 便于排查。
        if (requestId > 0) {
            log.info("channelRead0: type={}, requestId={}, streamId={}, invoker={}, channel={}",
                    message.getType(), requestId, message.getStreamId(),
                    invoker != null ? "SERVER" : "CLIENT", ctx.channel());
        } else if (log.isDebugEnabled()) {
            log.debug("channelRead0: type={}, requestId={}, streamId={}, invoker={}, channel={}",
                    message.getType(), requestId, message.getStreamId(),
                    invoker != null ? "SERVER" : "CLIENT", ctx.channel());
        }

        if (requestId > 0) {
            if (invoker != null) {
                handleRequest(ctx, message, permit);
            } else {
                handleResponse(message, requestId);
                permit.release();  // 客户端路径：NOOP，无实际操作
            }
        } else {
            if (invoker != null) {
                handleServerData(ctx, message, permit);
            } else {
                handlePush(ctx, message);
                permit.release();  // 客户端路径：NOOP，无实际操作
            }
        }
    }

    // ==================== 服务端逻辑 ====================

    /**
     * 服务端处理控制面请求（requestId > 0：CONNECT/DISCONNECT）
     */
    private void handleRequest(ChannelHandlerContext ctx, ProxyMessage message, FlowPermit permit) {
        Invocation invocation = toInvocation(message, ctx);

        CompletableFuture<Response> future;
        try {
            future = invoker.invoke(invocation);
        } catch (Exception e) {
            log.error("Invoker.invoke() threw exception for requestId={}, type={}",
                    message.getRequestId(), message.getType(), e);
            permit.release();  // 同步异常时立即释放
            writeErrorResponse(ctx, message.getRequestId(), e.getMessage());
            return;
        }

        future.whenComplete((response, throwable) -> {
            permit.release();  // 无论成功/失败，invoke 完成即归还信用
            if (throwable != null) {
                log.error("Invoker chain completed exceptionally for requestId={}",
                        message.getRequestId(), throwable);
                writeErrorResponse(ctx, message.getRequestId(), throwable.getMessage());
                return;
            }
            if (response == null) {
                return;
            }
            ProxyMessage reply = ProxyMessage.builder()
                    .requestId(message.getRequestId())
                    .streamId(message.getStreamId())
                    .type(ProxyMessage.MessageType.CONNECT_RESPONSE)
                    .status(response.getStatus())
                    .message(response.getErrorMessage())
                    .data(response.getData())
                    .build();
            if (ctx.channel().isActive()) {
                io.netty.channel.ChannelFuture write = ctx.writeAndFlush(reply);
                if (message.getType() == ProxyMessage.MessageType.DISCONNECT
                        || ((message.getType() == ProxyMessage.MessageType.CONNECT
                        || message.getType() == ProxyMessage.MessageType.UDP_CONNECT) && !response.isSuccess())) {
                    write.addListener(done -> {
                        if (done.isSuccess()) finishOutput(ctx);
                        else ctx.close();
                    });
                }
            }
        });
    }

    /**
     * 服务端处理数据面消息（requestId == 0：DATA 透传）
     */
    private void handleServerData(ChannelHandlerContext ctx, ProxyMessage message, FlowPermit permit) {
        Invocation invocation = toInvocation(message, ctx);

        CompletableFuture<Response> future;
        try {
            future = invoker.invoke(invocation);
        } catch (Exception e) {
            if (message.getType() == ProxyMessage.MessageType.UDP_OPEN) ctx.close();
            log.error("DATA invoke failed: streamId={}", message.getStreamId(), e);
            permit.release();  // 同步异常时立即释放
            return;
        }

        future.whenComplete((response, throwable) -> {
            permit.release();  // DATA 快速路径：future 已立即完成，本行同步执行
            if (message.getType() == ProxyMessage.MessageType.UDP_OPEN
                    && (throwable != null || (response != null && !response.isSuccess()))) ctx.close();
            if (throwable != null) {
                log.error("DATA invoke completed exceptionally: streamId={}",
                        message.getStreamId(), throwable);
            }
        });
    }

    // ==================== 客户端逻辑 ====================

    /**
     * 客户端处理控制面响应（requestId > 0）
     */
    private void handleResponse(ProxyMessage message, long requestId) {
        log.info("CLIENT received response: requestId={}, type={}, status={}",
                requestId, message.getType(), message.getStatus());
        Response response;
        if (message.getStatus() == Response.OK || message.getStatus() == 0) {
            response = Response.ok(message.getData());
        } else {
            response = Response.error(
                    message.getMessage() != null ? message.getMessage() : "Remote error");
        }
        // Local metadata only: distinguishes an actual remote reply from local send errors/timeouts.
        response.getAttachments().put("remoteResponse", Boolean.TRUE);
        DefaultFuture.received(requestId, response);
    }

    /**
     * 客户端处理数据面推送（requestId == 0）
     * <p>
     * 按 streamId 从注册表查找对应的浏览器 ctx，将数据写回。
     * 如果收到 DISCONNECT 类型，关闭浏览器连接并注销。
     * </p>
     */
    private void handlePush(ChannelHandlerContext inboundCtx, ProxyMessage message) {
        long udpId = message.getStreamId();
        com.proxy.common.exchange.DatagramReceiver receiver = datagramRegistry == null ? null : datagramRegistry.get(udpId);
        if (receiver != null) {
            if (!ownedStreams.contains(udpId) || ownedDatagrams.get(udpId) != receiver) return;
            if (message.getType() == ProxyMessage.MessageType.DATA) {
                receiver.onDatagram(message.getData() == null ? new byte[0] : message.getData());
            } else if (message.getType() == ProxyMessage.MessageType.DISCONNECT) {
                onStreamClosed(udpId, null);
            }
            return;
        }
        if (streamRegistry == null) {
            log.debug("Received push but no streamRegistry configured: type={}, streamId={}",
                    message.getType(), message.getStreamId());
            return;
        }

        long streamId = message.getStreamId();
        if (streamId == 0) {
            log.warn("Received push with requestId=0 and streamId=0 (invalid), discarding");
            return;
        }

        ChannelHandlerContext browserCtx = streamRegistry.get(streamId);
        if (browserCtx == null) {
            log.debug("No browser channel for streamId={}, discarding ({} bytes)",
                    streamId, message.getData() != null ? message.getData().length : 0);
            return;
        }

        if (!browserCtx.channel().isActive()) {
            log.debug("Browser channel for streamId={} inactive, unregistering", streamId);
            streamRegistry.remove(streamId);
            return;
        }

        // 将目标服务器的响应数据写回浏览器
        byte[] data = message.getData();
        if (Boolean.TRUE.equals(browserCtx.channel().attr(FRAMED_UDP).get())) {
            if (!ownedStreams.contains(streamId)) return;
            if (message.getType() == ProxyMessage.MessageType.DATA && browserCtx.channel().isWritable()) {
                browserCtx.writeAndFlush(data == null ? Unpooled.EMPTY_BUFFER : Unpooled.wrappedBuffer(data));
            }
        } else if (data != null && data.length > 0) {
            // Download backpressure: the browser TCP socket is the capacity
            // endpoint. If it stops draining, stop reading this tunnel stream;
            // the transport (HTTP/2/HTTP/3) then stops replenishing its window,
            // which propagates the pressure back to the remote outbound side.
            WritabilityReadGate.install(browserCtx.channel(), inboundCtx.channel());
            browserCtx.writeAndFlush(Unpooled.wrappedBuffer(data));
        }

        // 如果是 DISCONNECT 类型，关闭浏览器连接并注销
        if (message.getType() == ProxyMessage.MessageType.DISCONNECT) {
            log.debug("Received DISCONNECT for streamId={}, closing browser channel", streamId);
            onStreamClosed(streamId, null);
        }
    }

    // ==================== 生命周期 ====================

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        Long streamId = ctx.channel().attr(STREAM_ID).get();
        if (invoker == null && streamId != null) {
            onStreamClosed(streamId, new java.nio.channels.ClosedChannelException());
        }
        if (invoker != null) {
            log.debug("Server stream channel inactive: {}", ctx.channel());
        } else {
            // A stream only fails its own requests; parent disconnect fails this client's requests.
            log.debug("Client stream channel inactive: {}", ctx.channel());
        }
        super.channelInactive(ctx);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) throws Exception {
        log.error("Exception in stream channel: {}", ctx.channel(), cause);
        if (invoker == null) {
            Long streamId = ctx.channel().attr(STREAM_ID).get();
            if (streamId != null) onStreamClosed(streamId, cause);
        }
        ctx.close();
    }

    // ==================== Setter ====================

    /**
     * 注入 streamId → 浏览器 ctx 的路由表（客户端使用）
     */
    public void setStreamRegistry(ConcurrentHashMap<Long, ChannelHandlerContext> streamRegistry) {
        this.streamRegistry = streamRegistry;
        log.info("ExchangeHandler: streamRegistry injected (size={})",
                streamRegistry != null ? streamRegistry.size() : 0);
    }

    // ==================== MessageHandler 接口（兼容 Transporter 签名） ====================

    @Override
    public void onMessage(ProxyMessage message) {
        // channelRead0 已处理，保留空实现满足接口
    }

    @Override
    public void onError(Throwable cause) {
        log.error("Connection error reported", cause);
        if (invoker == null) {
            failPending(cause);
        }
    }

    @Override
    public void onDisconnected() {
        log.warn("Connection disconnected reported");
        if (invoker == null) {
            failPending(new RuntimeException("Connection disconnected"));
        }
    }

    private void failPending(Throwable cause) {
        for (PendingRequest pending : pendingRequests.values()) pending.future.completeExceptionally(cause);
        for (Long streamId : ownedStreams.toArray(new Long[0])) onStreamClosed(streamId, cause);
    }

    @Override
    public void onStreamClosed(long streamId, Throwable cause) {
        boolean owned = ownedStreams.remove(streamId);
        if (owned && datagramRegistry != null) {
            com.proxy.common.exchange.DatagramReceiver receiver = ownedDatagrams.remove(streamId);
            if (receiver != null) {
                datagramRegistry.remove(streamId, receiver);
                receiver.onClosed(cause);
            }
        }
        Throwable failure = cause != null ? cause : new java.nio.channels.ClosedChannelException();
        for (PendingRequest pending : pendingRequests.values()) {
            if (pending.streamId == streamId) pending.future.completeExceptionally(failure);
        }
        if (owned && streamRegistry != null) {
            ChannelHandlerContext browser = streamRegistry.remove(streamId);
            if (browser != null) browser.close();
        }
        if (owned) streamClosedListener.accept(streamId);
    }

    // ==================== 工具方法 ====================

    /**
     * 将 ProxyMessage 转换为 Invocation（服务端使用）
     */
    private Invocation toInvocation(ProxyMessage message, ChannelHandlerContext ctx) {
        Invocation invocation = new Invocation(
                message.getHost(),
                message.getPort(),
                message.getData(),
                message.getType()
        );
        invocation.setAttachment("requestId", message.getRequestId());
        String sessionKey = String.valueOf(message.getStreamId());
        if (message.getType().opensUdp()) {
            ctx.channel().attr(UDP_ASSOCIATION).set(true);
        }
        if (Boolean.TRUE.equals(ctx.channel().attr(UDP_ASSOCIATION).get())) {
            sessionKey = "udp:" + ctx.channel().id().asLongText() + ":" + sessionKey;
        }
        invocation.setAttachment("streamId", sessionKey);
        if (Boolean.TRUE.equals(ctx.channel().attr(FRAMED_UDP).get())) {
            invocation.setAttachment("framedUdp", true);
        }
        invocation.setAttachment("rawStreamId", message.getStreamId());
        invocation.setAttachment("inboundCtx", ctx);
        return invocation;
    }

    /**
     * 回写错误响应（服务端使用）
     */
    private void writeErrorResponse(ChannelHandlerContext ctx, long requestId, String errorMessage) {
        if (ctx.channel().isActive()) {
            ProxyMessage reply = ProxyMessage.builder()
                    .requestId(requestId)
                    .type(ProxyMessage.MessageType.CONNECT_RESPONSE)
                    .status(Response.ERROR)
                    .message(errorMessage != null ? errorMessage : "Internal server error")
                    .build();
            ctx.writeAndFlush(reply).addListener(done -> {
                if (done.isSuccess()) finishOutput(ctx);
                else ctx.close();
            });
        }
    }

    private static void finishOutput(ChannelHandlerContext ctx) {
        if (ctx.channel() instanceof io.netty.channel.socket.DuplexChannel) {
            ((io.netty.channel.socket.DuplexChannel) ctx.channel()).shutdownOutput().addListener(done -> {
                if (!done.isSuccess()) ctx.close();
            });
        } else {
            ctx.close();
        }
    }
}
