# HTTP/3 上行背压设计

## 问题

```
浏览器 ──TCP──► RelayHandler ──invoke(DATA)──► ClusterInvoker ──► ClientInvoker
                                                                    │
                                                         Http3Client.pending（4MiB 上限）
                                                                    │
                                                              QUIC stream（受 1MiB 窗口 + CWND 限制）
```

`Http3Client.send()` 在 stream 不可写时把消息放入 pending；超过
`streamPendingHardLimit` 直接 `failStream`。本地中继使用默认 `autoRead=true`，
生产者永远跑得比 QUIC 排空快，因此突发上传必然触发上限。

## 信号链

复用已有的可写性，不新增流控实现：

```
Http3Client.isWritable(streamId)        ← pending 水位 + channel.isWritable()
        ▲
HeaderExchangeClient / ClientInvoker
        ▲
FilterInvoker / StickyClusterInvoker / Http3NodeController 包装层
        ▲
RelayHandler / HttpProxyRelayHandler    ← autoRead(false/true)
```

`whenWritable(streamId, listener)` 注册一次性恢复回调；回调可能运行在 QUIC
event loop，调用方负责切回自己的 event loop。

## 水位

`Http3Client` 常量（包内可见，便于单测）：

- 高水位 `256KiB`：`pendingBytes + inFlightBytes >= 256KiB` 或 channel 不可写
  → `isWritable=false`。
- 低水位 `64KiB`：READY、可写且 `pendingBytes + inFlightBytes < 64KiB`
  → 触发一次恢复回调。
- `inFlightBytes` 统计已提交到 QUIC event loop、但 write future 尚未完成的字节；
  防止 event loop 任务队列绕过水位。
- stream 未 READY 时允许预排队，上限仍为高水位；进入 READY 后由 `flushPending`
  排空并回调。
- 既有 `streamPendingHardLimit`（默认 4MiB）保留，仅用于病态流兜底。

## 中继行为

`RelayBackpressure` 由两个中继 handler 共用：

1. 每次发送后检查 `isWritable(streamId)`；
2. 不可写且未暂停：置 `paused`、`setAutoRead(false)`、注册恢复回调；
3. 回调：`ctx.executor().execute(...)` 切回浏览器线程，确认 channel 存活后
   `setAutoRead(true)`；
4. 下次读取后重新检查，天然形成滞回；流终止时由 `onStreamClosed` 关闭浏览器
   channel。

## 线程与终止

- `isWritable` / `whenWritable` 可在任意线程调用；`Http3StreamState` 锁保护水位，
  `writabilityListener` 为 volatile，一次性取出后清空。
- `failStream` / `closeState` 清空并触发监听器，避免暂停残留。
- 不改变 `send()` 的 fire-and-forget 语义，不引入 Future 或阻塞。

## 下行背压

下行方向不丢数据，而是利用两个容量点把压力反向传回目标连接：

```
浏览器 TCP（容量点 1）
        ▲ isWritable / channelWritabilityChanged
ExchangeHandler.handlePush ── 暂停读取 ──► HTTP/2/3 tunnel stream
                                            │ 接收窗口停止补充
                                            ▼
远端 tunnel stream（容量点 2）
        ▲ isWritable / channelWritabilityChanged
远端 OutboundSession.writeBack ── 暂停读取 ──► 目标 TCP
```

- 本地 `ExchangeHandler.handlePush` 在浏览器 channel 上安装
  `WritabilityReadGate`；浏览器不可写时对隧道 stream `setAutoRead(false)`，
  可写后恢复。
- 远端 `OutboundSession.setOutboundChannel` 在客户端 tunnel stream 上安装同一
  gate；stream 不可写时停止读取目标 TCP，排空后恢复。
- gate 只切换 `autoRead`，不缓存、不丢弃数据；传输层窗口负责把压力传回。
- UDP 仍保持原丢弃策略，不接入该 gate。

## 非目标

- `handlePush` 的丢包策略。
- 下行大文件真机验证（单元测试已覆盖开关逻辑，尚需真机复测）。
- QUIC 窗口调优、心跳。
