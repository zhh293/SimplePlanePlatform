# HTTP/3 上行背压实施清单

规格：[requirements.md](requirements.md)；设计：[design.md](design.md)。只有取得测试证据后才标记完成。

| 编号 | 实施项 | 验证证据 | 状态 |
|---|---|---|---|
| BP-01 | `Invoker` / `ExchangeClient` / `Client` 增加可写性与一次性恢复回调 | 编译通过；`StickyClusterInvokerTest` 委托用例 | 完成 |
| BP-02 | `Http3Client` 按 1MiB/256KiB 水位提供 `isWritable`/`whenWritable`，READY/终止路径正确回调 | `Http3BackpressureStateTest`、`Http3BackpressureIntegrationTest` | 完成 |
| BP-03 | SOCKS5 与 HTTP CONNECT 中继在不可写时 `autoRead(false)`，排空后恢复 | `RelayBackpressureTest` | 完成 |
| BP-04 | 集群、Filter 链、自动节点包装层透明委托，不改变选路/连接语义 | `proxy-cluster`、`proxy-local` 回归 | 完成 |
| BP-05 | 保留 `streamPendingHardLimit` 作为病态流兜底，不放宽默认值 | 配置未改动；代码审查 | 完成 |
| BP-06 | 真机不限速 30MB/64MB 上传复测 | 待部署到桌面运行版本并重启代理后执行 | 待部署 |
