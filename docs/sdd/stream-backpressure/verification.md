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

未执行。需要构建新 `proxy-local.jar`、替换桌面运行版本资源并重启代理；该步骤会
短暂中断用户网络，待确认后执行。验收标准：不限速 30MB、64MB 上传返回 200，
日志不再出现 `pending queue limit exceeded`。
