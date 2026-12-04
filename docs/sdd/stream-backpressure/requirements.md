# HTTP/3 上行背压规格

实现见 [design.md](design.md)，任务与证据见 [tasks.md](tasks.md)，实测记录见 [verification.md](verification.md)。

## 背景

`20.78.53.111` 节点实测：不限速上传超过约 6–9MB 即被本地客户端重置。日志为
`HTTP/3 pending queue limit exceeded`（`Http3Client.send`），原因是本地 SOCKS/HTTP
中继持续读取浏览器数据，而 HTTP/3 单流发送队列（默认 4MiB）没有向 TCP 端反压。
限速 3MB/s 时 64MB 上传成功，说明链路与远端服务正常。

## 功能需求

- **BP-1 背压而非断流**：HTTP/3 stream 无发送余量时，proxy-local 必须暂停读取本地
  TCP，而不是调用 `failStream` 终止业务流。
- **BP-2 恢复**：stream 排空到低水位后必须恢复读取；恢复动作在浏览器 channel 的
  event loop 上执行。
- **BP-3 有界**：暂停期间缓冲必须有界；保留 `streamPendingHardLimit` 作为病态流
  的最后防线。
- **BP-4 终止安全**：流失败、流关闭或连接断开时必须解除暂停；浏览器连接由现有
  `onStreamClosed` 关闭，不得留下永久 0 窗口。
- **BP-5 路径一致**：SOCKS5（`RelayHandler`）与 HTTP CONNECT
  （`HttpProxyRelayHandler`）行为一致；TUN 经 SOCKS5 自动覆盖。
- **BP-6 无行为变化**：协议、加密、选路、超时、UDP 丢包语义不变。

## 非目标

- 下行（服务器 → 浏览器）背压；`handlePush` 的丢包策略不在本次范围。
- 调整 QUIC 流控窗口、心跳保活、服务端配置。

## 验收

- 单元：可写时不停读、不可写时暂停、恢复回调后继续读；集群/Invoker 委托正确。
- 回归：`proxy-common`、`proxy-cluster`、`proxy-local`、`proxy-transport-http3`
  既有测试全部通过。
- 真机：部署后不限速 30MB/64MB 上传不再出现 pending limit 重置；部署需单独确认。
