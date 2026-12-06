# HTTP/3 上行背压验证记录

日期：2026-12-03。环境：Windows 11，JetBrains Runtime 21.0.6，Maven 3.9.9。
命令均从仓库根目录执行，`JAVA_HOME` 指向该 JRE。

## 修复前真机复现（20.78.53.111）

通过桌面运行中的 `127.0.0.1:1080` 向 `https://speed.cloudflare.com/__up` 上传：

| 用例 | 结果 | 实际发出 |
|---|---|---|
| 30MB 不限速 ×4 | 全部连接重置 | 6.4–9.4MB |
| 30MB @3MB/s | 200 | 30MB |
| 64MB @3MB/s | 200 | 64MB |
| 64MB @6MB/s | 连接重置 | 40.6MB |

日志证据：`E:/SimplePlane/logs/proxy-local.log`

```
java.lang.IllegalStateException: HTTP/3 pending queue limit exceeded for stream ...
    at com.proxy.transport.http3.Http3Client.send(Http3Client.java:107)
Caused by: ... RelayHandler - Relay DATA failed for speed.cloudflare.com:443
```

远端 `/etc/simpleplane/remote.yml` 为 `initialStreamWindow: 1048576`；节点 RTT 约
150–193ms，与约 6MB/s 的稳态排空速度吻合，说明限速用例绕开了本地 4MiB 队列上限。

## 自动化测试

```
mvn -pl proxy-common,proxy-exchange,proxy-cluster,proxy-local,proxy-transport-http3 -am test
```

结果：**BUILD SUCCESS**，217 项，失败 0，错误 0，跳过 3。

| 模块 | Tests | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|
| proxy-common | 16 | 0 | 0 | 0 |
| proxy-exchange | 6 | 0 | 0 | 0 |
| proxy-transport-netty | 20 | 0 | 0 | 0 |
| proxy-transport-http3 | 32 | 0 | 0 | 0 |
| proxy-cluster | 14 | 0 | 0 | 0 |
| proxy-remote（-am 带入） | 44 | 0 | 0 | 1 |
| proxy-local | 85 | 0 | 0 | 2 |

新增用例：

- `Http3BackpressureStateTest`（3）：未 READY 时按高水位预排队；READY 无活动 channel
  不可写；pending 清零后重新评估。
- `Http3BackpressureIntegrationTest`（1）：本机原生 QUIC 回环中，服务端暂停读流后
  客户端 `isWritable` 变为 false；服务端恢复读取后 `whenWritable` 回调触发。
- `RelayBackpressureTest`（2）：不可写时 `autoRead=false` 且只注册一次恢复回调；
  恢复回调在 channel event loop 上重新开启读取；可写时不暂停。
- `StickyClusterInvokerTest#writabilityDelegatesToCurrentWithoutTouchingStandbys`：
  只向当前 Invoker 委托，不探测备用。

## 真机修复后复测

已于 2026-12-06 在 zhh-2 完成，结果见“2026-12-06 真机复测”一节。验收标准：
不限速 30MB、64MB 上传返回 200，日志不再出现 `pending queue limit exceeded`。

## 2026-12-05 水位调整 A/B

回环 HTTP/3、16MiB、16KiB 消息、慢消费者每 2ms 读一次，10 轮中位数：

| 窗口 | 吞吐 | 暂停次数 | 首次暂停时已提交 |
|---|---:|---:|---:|
| 64KiB / 16KiB | 25.32 MiB/s | 255 | 64KiB |
| 256KiB / 64KiB | 25.68 MiB/s | 90 | 256KiB |
| 1MiB / 256KiB | 26.72 MiB/s | 73 | 1MiB |

同时发现并修复：未把已提交但 future 未完成的字节计入窗口时，event loop
任务队列会绕过水位。最终采用 256KiB/64KiB。完整记录见
`docs/performance/http3-backpressure-window-2026-12-05.md`。

另修复单个大于水位的 `ProxyMessage` 无法排空的问题：`inFlightBytes == 0`
时允许先写入这一条，后续消息再等其 drain。`Http3OutboundIntegrationTest`
的 2MiB HTTP/3 回推用例恢复通过。

## 2026-12-05 下行背压

新增 `WritabilityReadGate`，在两个容量点接入 `autoRead` 开关：

- 本地 `ExchangeHandler.handlePush`：浏览器 channel 不可写时暂停隧道 stream
  读取；浏览器恢复可写后恢复。
- 远端 `OutboundSession.setOutboundChannel`：客户端 tunnel stream 不可写时
  暂停目标 TCP 读取；stream 排空后恢复。

自动化测试（`mvn -pl proxy-local -am -Dtest='!Http3OutboundIntegrationTest' ... test`）：

| 用例 | 覆盖 |
|---|---|
| `WritabilityReadGateTest`（3） | 立即暂停、排空恢复、容量 channel 复用同一 gate |
| `ExchangeHandlerDownloadBackpressureTest`（1） | 浏览器不可写时隧道 stream `autoRead=false`，可写后恢复 |
| `OutboundSessionDownloadBackpressureTest`（1） | tunnel stream 不可写时目标 TCP `autoRead=false`，可写后恢复 |

全量 `mvn -pl proxy-local -am test` 通过，包含 `proxy-local` 85 个测试
（2 skipped）及 `proxy-remote` 的 2MiB HTTP/3 回推用例。

## 2026-12-06 真机复测（zhh-2）

环境：Windows 11，桌面客户端注入 lease 后运行新 `proxy-local.jar`，节点
`20.78.53.111:9090`（subscription-zhh-2）。测试通过 `-x http://127.0.0.1:1080`。

### 上传

| 用例 | 结果 | 实际发出 | 耗时 | 速率 |
|---|---|---|---|---|
| 30MB 不限速 | 200 | 31,457,280B | 4.21s | 7.47MB/s |
| 64MB 不限速（首次） | 100，连接中断 | 55,787,520B | 23.91s | 2.33MB/s |
| 64MB 不限速（重试） | 200 | 67,108,864B | 16.65s | 4.03MB/s |

首次 64MB 与同时段 `ipv6.msftncsi.com` 的 8s 请求超时、QUIC 连接关闭/重连同时
发生，属于 zhh-2 已知的间歇性停顿；重试后完整通过。全程未出现
`pending queue limit exceeded`。

### 下载

| 用例 | 结果 | 实际收到 | 耗时 | 速率 |
|---|---|---|---|---|
| OVH 100MB 不限速 | 200 | 104,857,600B | 80.05s | 1.31MB/s |
| OVH 100MB `--limit-rate 1m` | 200 | 104,857,600B | 99.98s | 1.05MB/s |

慢速用例持续约 100s，强制浏览器端反复进入不可写状态；本地 `WritabilityReadGate`
的 `pausing reads` / `resuming reads` 在 DEBUG 日志中成对出现并最终恢复正常，
下载完整结束。

### 对照与限制

- Hetzner 100MB 和 Cloudflare 64MB 在 zhh-2 上仍会间歇性中断；使用**下行背压
  改动前的 jar** 在相同 `--limit-rate 1m` 条件下同样中断（6,422,272B/6.15s），
  Cloudflare 64MB 在改动前后也都失败。因此这不是下行 gate 引入的回归，而是
  节点/上游的既有问题（同时段可见 8s 请求超时）。
- 远端 `OutboundSession` 的 `WritabilityReadGate` 尚未部署到 zhh-2；本次真机
  只验证了本地侧（浏览器不可写 → 暂停隧道流读取）。远端侧（tunnel 不可写 →
  暂停目标 TCP 读取）需要部署新 `proxy-remote` 后复测慢消费者场景。
