# HTTP/3 上行背压实施清单

规格：[requirements.md](requirements.md)；设计：[design.md](design.md)。只有取得测试证据后才标记完成。

| 编号 | 实施项 | 验证证据 | 状态 |
|---|---|---|---|
| BP-01 | `Invoker` / `ExchangeClient` / `Client` 增加可写性与一次性恢复回调 | 编译通过；`StickyClusterInvokerTest` 委托用例 | 完成 |
| BP-02 | `Http3Client` 按 256KiB/64KiB 水位（含 in-flight 字节）提供 `isWritable`/`whenWritable`，READY/终止路径正确回调，并允许单条超水位消息先写入 | `Http3BackpressureStateTest`、`Http3BackpressureIntegrationTest`、`Http3BackpressureBenchmark`、`Http3OutboundIntegrationTest`（2MiB 回推） | 完成 |
| BP-03 | SOCKS5 与 HTTP CONNECT 中继在不可写时 `autoRead(false)`，排空后恢复 | `RelayBackpressureTest` | 完成 |
| BP-04 | 集群、Filter 链、自动节点包装层透明委托，不改变选路/连接语义 | `proxy-cluster`、`proxy-local` 回归 | 完成 |
| BP-05 | 保留 `streamPendingHardLimit` 作为病态流兜底，不放宽默认值 | 配置未改动；代码审查 | 完成 |
| BP-06 | 真机不限速 30MB/64MB 上传复测 | 2026-12-06 zhh-2：30MB 200/31,457,280B/4.2s；64MB 200/67,108,864B/16.65s（首次因节点 8s 抖动在 55.8MB 中断，重试通过）；无 `pending queue limit exceeded` | 完成 |
| BP-07 | 下行背压：浏览器不可写时暂停隧道流读取，远端 tunnel 不可写时暂停目标 TCP 读取 | `WritabilityReadGateTest`、`ExchangeHandlerDownloadBackpressureTest`、`OutboundSessionDownloadBackpressureTest`；2026-12-06 zhh-2 OVH 100MB 快/慢下载均 200（慢速 1MB/s 完成 104,857,600B） | 完成（本地侧真机已验证；远端侧需部署新 `proxy-remote` 后复测） |
