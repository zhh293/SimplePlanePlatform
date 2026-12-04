package com.proxy.common.filter;

import java.util.concurrent.CompletableFuture;

/**
 * 调用抽象 —— Filter 链中每一环都是一个 Invoker
 * <p>
 * 统一的调用接口，无论是 Filter 链中的某一环，
 * 还是最终的真实调用者（ClientInvoker），都实现此接口。
 * </p>
 */
public interface Invoker {

    /**
     * 执行调用
     *
     * @param invocation 调用上下文（目标地址、请求数据、附加参数等）
     * @return 异步结果
     * @throws ProxyException 调用异常
     */
    CompletableFuture<Response> invoke(Invocation invocation) throws ProxyException;

    /**
     * 是否可用
     *
     * @return true 表示可用
     */
    default boolean isAvailable() {
        return true;
    }

    /**
     * 获取当前活跃调用数
     *
     * @return 活跃调用数
     */
    default int getActiveCount() {
        return 0;
    }

    /**
     * 指定 stream 是否还能接收上行数据
     * <p>
     * 传输层据此向上游提供背压；默认始终可写。
     * </p>
     *
     * @param streamId 业务 stream ID
     * @return true 表示可继续写入
     */
    default boolean isWritable(long streamId) {
        return true;
    }

    /**
     * 注册 stream 恢复可写时的一次性回调
     * <p>
     * 回调可能运行在传输层 IO 线程，调用方需切换到自己的 event loop。
     * 默认忽略。
     * </p>
     *
     * @param streamId 业务 stream ID
     * @param listener 恢复回调
     */
    default void whenWritable(long streamId, Runnable listener) {
    }
}
