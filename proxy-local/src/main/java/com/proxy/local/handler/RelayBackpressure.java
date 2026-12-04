package com.proxy.local.handler;

import com.proxy.common.filter.Invoker;
import io.netty.channel.ChannelHandlerContext;

import java.util.concurrent.RejectedExecutionException;

/**
 * 上行背压：HTTP/3 stream 无发送余量时暂停读取本地 socket，排空后恢复。
 * <p>
 * 每个中继 handler 持有一个实例；暂停与恢复都在浏览器 channel 的 event loop 上执行。
 * 流的终止由 onStreamClosed 关闭浏览器 channel，不依赖本类清理。
 * </p>
 */
final class RelayBackpressure {
    private final Invoker invoker;
    private final long streamId;
    private boolean paused;

    RelayBackpressure(Invoker invoker, long streamId) {
        this.invoker = invoker;
        this.streamId = streamId;
    }

    void afterSend(ChannelHandlerContext ctx) {
        if (paused || !ctx.channel().isActive() || invoker.isWritable(streamId)) return;
        paused = true;
        ctx.channel().config().setAutoRead(false);
        invoker.whenWritable(streamId, () -> {
            try {
                ctx.executor().execute(() -> {
                    if (!paused) return;
                    paused = false;
                    if (ctx.channel().isActive()) ctx.channel().config().setAutoRead(true);
                });
            } catch (RejectedExecutionException ignored) {
                // Channel is shutting down; no reader remains to resume.
            }
        });
    }
}
