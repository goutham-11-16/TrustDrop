# TrustDrop Benchmarks & Memory Profile

This document records **observed** local benchmarks, protocol buffer limits, and what remains to be measured on physical hardware.

---

## 1. Observed Local Loopback Benchmarks

Measured on Linux (`Node.js v22.22.1`, `127.0.0.1` loopback) using the actual TrustDrop backend signaling hub and streaming HTTP transfer pattern:

| Benchmark | Payload Size | Chunk Size | Observed Throughput | Elapsed | Process `heapUsed` | Process `rss` |
| --- | --- | --- | --- | --- | --- | --- |
| **HTTP Streaming (LAN-style)** | 256 MiB | 256 KiB + SHA-256 | **590.9 MB/s** | 0.43 s | 18.66 MB → 15.03 MB | 97.38 MB → 130.43 MB |
| **WSS Relay (`transfer:chunk`)** | 16 MiB | 64 KiB (`dataB64` JSON) | **41.8 MB/s** | 0.38 s | 18.27 MB → 36.33 MB | 111.60 MB → 183.33 MB |

> **Why WSS Relay is slower than HTTP/LAN**: Every `transfer:chunk` frame over the WebSocket relay is Base64-encoded (~33% overhead), wrapped in JSON, Zod-validated on the relay server, and rate-limited (`WS_CHUNK_MAX_PER_WINDOW = 2000` frames per `5000 ms`).

---

## 2. Streaming & Memory-Bound Design (Verified Constants)

To avoid loading multi-gigabyte files into RAM on phones or memory-constrained Android TVs, TrustDrop streams directly to/from disk (`RandomAccessFile` / chunked offsets) with bounded sliding windows:

- **Adaptive Chunk Tiers** (`DriveChunker.selectChunkSize` in `app/.../DriveEngine.kt`):
  - `< 1 MB` → `64 KiB`
  - `< 100 MB` → `256 KiB`
  - `< 10 GB` → `1 MiB`
  - `≥ 10 GB` → `4 MiB` (backend metadata cap: `MAX_TRANSFER_BYTES = 50 GiB`)
- **Wire Slice Caps**:
  - Local LAN HTTP slice: `256 KiB` (`LAN_MAX_SLICE_BYTES`)
  - WebRTC DataChannel slice: `32 KiB` (`WEBRTC_MAX_SLICE_BYTES`)
  - Max binary wire frame: `2 MiB` (`MAX_WIRE_FRAME_BYTES`)
  - WebSocket relay chunk cap: `115,000` Base64 chars (~85 KiB raw; clients send `64 KiB` chunks)
- **Sliding-Window Flow Control** (across Android, Desktop, and Web):
  - Max un-ACKed in-flight data: **1 MiB** (`FLOW_CONTROL_MAX_IN_FLIGHT_BYTES`)
  - Max un-ACKed in-flight chunks: **12** (Android/Web) / **16** (Desktop)
  - Receiver ACK cadence: every **4 chunks** or **256 KiB** (and immediately on completion)

---

## 3. Hardware & Field Gaps (Not Yet Measured in CI)

The following metrics are **not** fabricated or extrapolated—they require physical hardware & real-world network runs:

1. **2–10 GB Video Transfers to Physical Android TV (`MiTV_MOOQ3` / eMMC)**:
   - Expected bottleneck on physical TVs is **flash storage write speed + Wi-Fi throughput**, while heap remains bounded by the 1 MiB sliding window and 1 MiB chunk tier.
   - To measure on a connected TV over ADB during a 2–10 GB drop:
     ```bash
     adb shell dumpsys meminfo com.goutham.trustdrop
     ```
2. **Production LAN vs. WebRTC P2P vs. WSS Relay Fallback Rates**:
   - TrustDrop intentionally collects **no** analytics or telemetry (`App activity` / `Diagnostics` = none), so aggregate fallback percentages across user networks are not collected.
   - Each transfer records its resolved path (`LAN_DIRECT`, `WEBRTC_P2P`, or `TURN_RELAY`) locally in transfer history.
