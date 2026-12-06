# HTTP/3 Backpressure Window A/B (2026-12-05)

## Goal

Compare three application-level in-flight windows for `Http3Client`:

| High | Low |
|---:|---:|
| 64 KiB | 16 KiB |
| 256 KiB | 64 KiB |
| 1 MiB | 256 KiB |

The QUIC stream itself is gated by `QuicStreamChannel.isWritable()`, which maps to
`quiche_conn_stream_capacity()`. The app window only bounds the small in-flight
tail; the 4 MiB/64 MiB hard limits remain fail-safes.

## Setup

- Native QUIC loopback, `cipher=none`
- Server initial stream window: 128 KiB
- Payload: 16 MiB per round, 16 KiB `ProxyMessage.DATA` chunks
- Slow consumer: server sets `autoRead=false` and calls `ctx.read()` every 2 ms
- Producer pauses on `!client.isWritable(streamId)` and resumes via `whenWritable`
- 10 rounds per configuration, median reported

The benchmark is `Http3BackpressureBenchmark` under
`proxy-transport-http3/src/test/java`. It is intentionally not named `*Test`, so
it does not run in the normal Surefire suite.

## Results

| Window | Median throughput | Consumer median | Pauses | First pause at |
|---|---:|---:|---:|---:|
| 64 KiB / 16 KiB | 25.32 MiB/s | 632.0 ms | 255 | 65,536 B |
| 256 KiB / 64 KiB | 25.68 MiB/s | 623.1 ms | 90 | 262,144 B |
| 1 MiB / 256 KiB | 26.72 MiB/s | 598.8 ms | 73 | 1,048,576 B |

The 1 MiB run is only about 5% faster than the 256 KiB run and 4% faster than
the 64 KiB run; the spread across rounds was larger than those differences. The
clear differences are buffering and pause/resume count.

## In-flight accounting

The first benchmark attempt without in-flight accounting was invalid: the
64 KiB window could be bypassed because messages were submitted to the QUIC
event loop but their write futures had not completed yet. First-pause bytes
ranged from 1.9 MiB to 9.2 MiB even with a 64 KiB watermark.

`Http3StreamState.inFlightBytes` now counts submitted-but-unfinished writes and
is included in both the per-stream and per-connection windows. After that
change, the first pause lands exactly at the configured high watermark.

## Oversized message admission

The benchmark uses 16 KiB chunks, but callers can submit one `ProxyMessage` larger
than the window. The first implementation only flushed when
`inFlightBytes + bytes <= highWatermark`, so a single 2 MiB message stayed in
`pending` forever: nothing was in flight to complete and trigger another drain.

`Http3Client.canSubmit()` now admits one oversized message when `inFlightBytes == 0`;
subsequent messages wait for that tail to drain. The real `Http3OutboundIntegrationTest`
(2 MiB echo over HTTP/3) passes again.

## Conclusion

Use **256 KiB high / 64 KiB low** as the default. It matches the 1 MiB window's
throughput within measurement noise while using one quarter of the buffering and
far fewer pause/resume cycles than 64 KiB. 64 KiB is too aggressive for a
timer-limited consumer: it adds pauses without a throughput benefit.

The values can be temporarily overridden for repeat measurements:

```text
-Dproxy.http3.backpressureHighWatermark=1048576
-Dproxy.http3.backpressureLowWatermark=262144
```

## Caveat

The consumer is deliberately timer-limited to make backpressure observable. A
real relay drains TCP continuously, so the absolute numbers are not production
throughput; the relative buffering/pause behavior is the useful result.
