> **归档状态：🗄 外部存档（勿当现状）。** 原文由用户于 2026-11-28 提供作为参考，
> 路径 `C:/Users/jjuugk/Downloads/carplay_artwork_protocol_spec.md`。本仓库据此产出
> `封面协议规范对齐方案-20261128.md`、`封面协议未做项清单-20261128.md`、
> `封面延时诊断-20261129.md`；归档它作为以后修改歌词 / 封面信息时的外部参考凭证。
>
> **正文保持原文，不按本仓库结论修订。** 其中大量常量与本仓库实车证据冲突
> （分片 1800B / transferId 128..254 / 450ms 心跳 / 5s+30s 超时），
> 判断现状一律以 `docs/current/` 与源码为准。

---

# 无线 CarPlay 专辑封面（NowPlaying Artwork）全链路设计规范

> 本文档为独立、可直接交付给开发 Agent 实现的协议与架构设计说明，涵盖从手机端媒体封面采集、编码去重、会话编排、iAP2 NowPlaying 控制消息、iAP2 File Transfer 分片传输、iAP2 链路层多路复用、AirPlay 底层传输通道，到各级心跳、节流、超时与并发防死锁约束的完整逻辑。

---

## 1. 总体架构与端到端数据流

封面传输**不走蓝牙 RFCOMM iAP2**（蓝牙侧仅用于无线 CarPlay 引导与配网），而是在 Wi-Fi AirPlay 投屏会话建立后，运行在 **Virtual iAP2** 之上，由“控制会话（Control Session）宣告元数据与封面传输 ID + 文件传输会话（File Transfer Session）分片送图”两条逻辑信道协同完成。

```mermaid
flowchart TD
    A["手机媒体采集层<br/>MediaSessionManager + NotificationListener"] -->|"元数据 + 异步正方形JPEG + SHA-256"| B["媒体编排与世代防串扰层<br/>trackGeneration / 订阅门控 / 去重 / 450ms进度心跳"]
    B -->|"0x5001 曲目/心跳/封面宣告"| C["NowPlaying 与封面传输状态机<br/>0x5000/0x5001/0x5002 + File Transfer FSM"]
    B -->|"JPEG字节 + generation"| C
    C -->|"Control CSM (0x4040)"| D["iAP2 链路层引擎<br/>FF 5A 分帧 / Session多路复用 / 滑窗ACK/EAK/RTO"]
    C -->|"File Datagram (Session kind=1/fallback)"| D
    D -->|"通道A 优先: Type-130 TCP加密隧道"| E["车机端 AirPlay / iAP2 栈"]
    D -->|"通道B: RTSP POST /command iAPSendMessage"| E
    D -->|"通道C: AirPlay Event Channel iAPSendMessage"| E
```

### 分层职责边界（建议保持四层解耦）

1. **媒体采集与图像处理层**：只负责监听系统活跃 `MediaController`、黏性选台、异步拉取/裁剪/压缩封面 JPEG 与计算内容哈希，不感知 iAP2 或 AirPlay。
2. **会话与媒体编排层**：只负责维护 `trackGeneration`、订阅状态、功能开关、进度插值、450ms 心跳调度和过时封面拦截，通过抽象端口向协议层投递曲目与封面。
3. **iAP2 NowPlaying & File Transfer 协议层**：只负责 `0x5000`/`0x5001`/`0x5002` 编解码、封面 `transferId` 分配、两种发起模式（标准主动 `FT_SETUP` / 接收端主导跳过 `FT_SETUP`）、分片节流泵和双超时看门狗。
4. **iAP2 链路层 & AirPlay 承载通道层**：负责底层通道选择与加解密（Type-130 TCP 隧道 / RTSP `/command` / Event Channel）、`FF 5A` 帧同步、Session 表协商、滑窗流控与重同步。

---

## 2. 底层传输通道与多路复用（Channels）

### 2.1 三种 AirPlay 底层承载通道

AirPlay 配对并完成 `GET /info` 后，Virtual iAP2 链路字节流按车机能力映射到以下三种底层通道之一：

| 通道 | 适用场景与触发时机 | 封包与加密方式 | 保活与注意事项 |
|---|---|---|---|
| **通道 A：Type-130 TCP DataStream 独立隧道**（优先） | `GET /info` 启用了 `iAPChannel` 且非控制通道优先型车机；在屏幕 `SETUP` 之前同步建立 | 通过 RTSP `SETUP /` 申请 `type=130` 独立 TCP 端口；使用 HKDF-SHA512 派生独立收/发 ChaCha20-Poly1305 密钥，每帧外包 32B `APTransportPackage` 头（`"comm"` 载荷） | 收到 32B `"sync"` 包必须立刻回 32B `"rply"` 包（原样带回 8B `seq`）；写数据时必须先将黏连的 iAP2 输出拆成单个链路包逐包封装 |
| **通道 B：RTSP 控制通道 `POST /command`** | 控制通道承载型车机（或 Type-130 建连失败回退）；在屏幕 `SETUP 200 OK` 后主动发 `DETECT` 标记激活 | `POST /command`（`Content-Type: application/x-apple-binary-plist`），Body 为 `{"type":"iAPSendMessage","params":{"data":<单个iAP2链路包>}}`，走 AirPlay 控制通道 ChaCha20 加密 | 每次 `POST /command` 严格只放**一个** iAP2 链路包；若 RTSP 响应体以 `FF 5A` 或 `FF 55` 开头，需直接喂回链路层入站解析器；按 `controlGeneration` 丢弃旧代排队包 |
| **通道 C：AirPlay 反向事件通道（Event Channel）** | 车机主动向手机推送 iAP2 字节的入站通道；若控制通道与 Type-130 均未接管，手机也通过此通道回发 | 车机发来的 Binary Plist `{"type":"iAPSendMessage","params":{"data":<bytes>}}`；手机回发同格式命令 | 与通道 B 共用单包拆分逻辑 |

> **特殊兼容（裸 `0x4040` CSM 隧道模式）**：极少数车机在 Type-130 隧道建立后直接跳过 `FF 5A` 链路层而直传以 `0x40 0x40` 开头的裸 CSM 消息。检测到此模式后可直通 CSM 控制消息，但**无协商出的 File Transfer Session，封面传输必须自动关闭**（`hasFileSession == false`）。

#### 通道 A（Type-130 独立隧道）详细参数

1. **RTSP `SETUP /` 请求 Plist**：
   - `streams`: 单元素数组，包含：
     - `type`: `130`
     - `controlType`: `2`
     - `clientTypeUUID`: `"E9459FD0-BCAD-4C45-820F-1E72447EF2F2"`
     - `clientUUID`: 随机大写 UUID 字符串
     - `channelID`: `"02:XX:XX:XX:XX:XX-RCS-1"`（由配对标识或本机蓝牙 MAC 的 SHA-256 前 5 字节生成）
     - `seed`: 正整数随机数（例如 `(currentTimeMillis % 0x7FFF_FFFF) + 1`）
     - `streamConnectionID`: 随机正 64 位整数
     - `wantsDedicatedSocket`: `true`
     - `sendMessageAsIs`: `true`
   - 从响应 `streams[0].dataPort` 获取车机 TCP 端口并连接（开启 `TCP_NODELAY` 与 TCP KeepAlive）。
2. **双向 ChaCha20-Poly1305 密钥派生**（HKDF-SHA512，IKM = AirPlay 会话共享密钥 `sharedSecret`）：
   - `salt` = ASCII `"DataStream-Salt<seed>"`
   - 手机→车机写密钥（`writeKey`）：`info` = ASCII `"DataStream-Output-Encryption-Key"`
   - 车机→手机读密钥（`readKey`）：`info` = ASCII `"DataStream-Input-Encryption-Key"`
3. **隧道帧加密格式**：
   - 线上帧：`[u16 LE plainLen (同时作为 2B AAD)] + ChaCha20-Poly1305(key, nonce64(counter++), plain, aad)`（16B Poly1305 Tag 紧跟密文；读写 counter 独立从 0 递增；单帧上限 `0xFFFF`）。
4. **明文 32 字节 `APTransportPackage` 头布局**：
   - `[0..3]`：`u32 BE totalSize`（`32 + payloadLen`，校验范围 `32 .. 1MB`）
   - `[4..7]`：数据发送/保活请求为 `"sync"`；保活应答为 `"rply"`
   - `[8..15]`：全 `0`
   - `[16..19]`：承载 iAP2 数据时为 `"comm"`；保活包为全 `0`
   - `[20..27]`：`u64 BE packageSequence`（数据发送递增；收到 `"sync"` 保活包时将原 `[20..27]` 拷贝到 `"rply"` 包回发）
   - `[28..31]`：全 `0`
   - `[32..]`：单个完整 iAP2 链路包

---

### 2.2 iAP2 链路层帧格式与 Session ID 协商

#### 1. 链路检测标记与帧结构

- **Detect Marker（6 字节）**：`FF 55 02 00 EE 10`
- **链路帧结构（`FF 5A`）**：
  - `[0..1]`：起始魔数 `0xFF 0x5A`
  - `[2..3]`：`u16 BE totalLength`（无载荷时为 `9`；有载荷时为 `9 + payload.size + 1`）
  - `[4]`：`controlByte` 位掩码：
    - `0x80`：`SYN`（同步）
    - `0x40`：`ACK`（确认）
    - `0x20`：`EAK`（扩展确认 / 选择重传请求）
    - `0x10`：`RST`（复位，收到即终止链路）
  - `[5]`：`sequence`（`u8`，0..255 回绕）
  - `[6]`：`acknowledgement`（`u8`，期望确认的对端最新有序序号）
  - `[7]`：`sessionId`（`u8`，SYN/纯ACK 帧为 `0`；数据帧填对应业务 Session ID）
  - `[8]`：`headerChecksum` = `(-sum(frame[0..7])) & 0xFF`（校验：`sum(frame[0..8]) & 0xFF == 0`）
  - `[9 .. len-2]`：`payload`（可选）
  - `[len-1]`：`payloadChecksum` = `(-sum(payload)) & 0xFF`（仅在有载荷时存在）

#### 2. `SynchronizationPayload` 与动态 Session 表协商

`SYN` / `SYN|ACK` 载荷格式（大端序，`10 + 3 * N` 字节）：
- `[0]`：`version = 1`
- `[1]`：`maxOutgoing`（手机回显 `SYN|ACK` 时声明 `0x7F` = 127；实际在途窗口取 `peer.maxRetransmissions > 0 ? min(localMaxOutgoing, peer.maxOutgoing) : localMaxOutgoing`）
- `[2..3]`：`u16 BE maxLength`（单链路帧最大总长，默认 `0xFFFF`）
- `[4..5]`：`u16 BE retransmissionTimeoutMillis`（默认 `4000`）
- `[6..7]`：`u16 BE acknowledgementTimeoutMillis`（默认 `500`）
- `[8]`：`maxRetransmissions`（默认 `4`）
- `[9]`：`maxAcknowledgements`（默认 `3`）
- `[10..]`：若干 3 字节 `SessionDescriptor`：`[u8 id][u8 kind][u8 version]`

**Session Kind 定义**：
- `kind = 0`：**Control Session**（默认本地 ID `10`，版本 `2`）——承载所有 `0x4040` CSM 控制消息（含 `0x5000`/`0x5001`/`0x5002`）。
- `kind = 1`：**File Transfer Session**（默认本地 ID `12`，版本 `2`）——专门承载专辑封面二进制分片。
- `kind = 2`：**External Accessory Session**（默认本地 ID `11`）。

**实车关键协商规则（必须严格遵守）**：
1. **原样回显车机 Session 表**：当手机作为 Responder 收到车机 `SYN` 时，回复 `SYN|ACK` 必须完整保留车机声明的 `sessions` 列表（不可强行改写车机的 Session ID 或版本号），仅将 `maxOutgoing` 设为 `0x7F`。
2. **动态采纳 Session ID**：
   - 控制会话 ID = 车机 `sessions` 中 `kind == 0` 的 `id`（找不到则回退 `10`）。
   - **文件传输会话描述符查找（两级回退）**：
     1. 优先找 `kind == 1 && id != controlId && id != 0`；
     2. 若无，则找第一个 `kind != 0 && id != controlId && id != 0`（兼容部分车机仅声明 `id=2, kind=2, version=1` 但复用于封面传输的场景）。
   - **区分两种模式标志**：`peerDeclaresFileTransfer = sessions.any { it.kind == 1 && it.id != controlId && it.id != 0 }`。该标志直接决定后续是否主动发送 `FT_SETUP`（见第 4 节）。
   - `hasNegotiatedFileSession` 仅在链路处于 `NORMAL` 态且上述文件传输描述符非空时为 `true`。
3. **最大文件载荷计算**：
   - `maxFilePayload = min((peerSync.maxLength ?: 0xFFFF) - 9 - 1, 1802)`（扣除 9B 链路头和 1B 载荷校验和，并封顶 `1802` 字节，从而确保数据分片体最大 `1800` 字节）。

---

## 3. NowPlaying 控制协议（Message ID & Parameter ID）

### 3.1 CSM 帧与 TLV 编码格式

所有 Control Session 消息遵循大端序 CSM 帧格式：
- **CSM 头（6 字节）**：`0x40 0x40 | u16 BE totalLen(含6B头) | u16 BE messageId | body`
- **TLV 参数（可嵌套）**：`u16 BE paramLen(含4B头) | u16 BE paramId | value`
- **字符串编码**：UTF-8 去除内部 `\0` 字符，按字节上限截断（不能截断多字节 UTF-8 字符的续字节 `(b & 0xC0) == 0x80`），末尾追加单个 `0x00` 终止符。

### 3.2 NowPlaying 消息 ID 总览

| Message ID | 名称 | 方向 | 作用 |
|---|---|---|---|
| `0x5000` | `StartNowPlayingUpdates` | 车机 → 手机 | 订阅媒体更新；携带车机希望接收的属性白名单（含是否需要封面） |
| `0x5001` | `NowPlayingUpdate` | 手机 → 车机 | 上报媒体元数据、播放状态、450ms 进度心跳、封面传输 ID 宣告、或空闲停止态 |
| `0x5002` | `StopNowPlayingUpdates` | 车机 → 手机 | 取消订阅；手机必须立刻取消在途封面传输并停止上报 |
| `0x5003` | `SetNowPlayingInformation` | 车机 → 手机 | 车机下发播放信息回写（可选解析记录） |

### 3.3 `0x5000` 订阅白名单解析

- 若 `body` 为空，视为订阅全部默认属性：
  - `mediaAttributes` 默认全集：`{0x00, 0x01, 0x04, 0x06, 0x0C, 0x1A}`
  - `playbackAttributes` 默认全集：`{0x00, 0x01, 0x05, 0x06, 0x07, 0x0C}`
- 若 `body` 非空，解析顶层 TLV：
  - `id == 0x0000`（`GROUP_MEDIA_ITEM`）：提取子 TLV 的所有 `id` 组成 `mediaAttributes`（若子集为空则回退全集）。
  - `id == 0x0001`（`GROUP_PLAYBACK`）：提取子 TLV 的所有 `id` 组成 `playbackAttributes`（若子集为空则回退全集）。
- **封面订阅判定**：`wantsArtwork = (0x001A in sub.mediaAttributes) && hasNegotiatedFileSession`。
- **收到 `0x5000` 后的即时响应**：
  1. 先取消可能残留的旧封面传输，保存新订阅。
  2. 若手机当前有活跃曲目：先发完整 `0x5001` 曲目信息，再触发当前曲目封面传输（若 `wantsArtwork && artworkFeatureEnabled`）。
  3. 若手机当前**无**活跃曲目：立刻发一帧**空闲态 `0x5001`**（只带 `GROUP_PLAYBACK`，`status=0 Stopped, elapsed=0, shuffle=0, repeat=0, speed=0`，不带 `GROUP_MEDIA_ITEM`），让车机卡片迅速退出加载态。

### 3.4 `0x5001` 参数 ID 与编码表

#### Group `0x0000`：`MediaItemAttributes`（曲目信息组）

| Param ID | 字段名 | 类型 | 编码说明 |
|---|---|---|---|
| `0x0000` | `PersistentIdentifier` | `u64 BE` | 基于 `"$trackGeneration\u0001$title\u0001$artist\u0001$album\u0001$durationMs"` 计算的确定性 64 位哈希（若为 0 则改为 1），换歌必变 |
| `0x0001` | `Title` | UTF-8 + `\0` | 曲目标题 |
| `0x0004` | `PlaybackDurationInMilliseconds` | `u32 BE` | 曲目总时长（ms，下限 0） |
| `0x0006` | `AlbumTitle` | UTF-8 + `\0` | 专辑名 |
| `0x000C` | `Artist` | UTF-8 + `\0` | 歌手名 |
| `0x001A` | `MediaItemArtworkFileTransferIdentifier` | `u8` | **封面绑定核心 ID**：填入当前封面传输的 `transferId`（`128..254`）；心跳帧与无封面时不携带此字段 |

#### Group `0x0001`：`PlaybackAttributes`（播放状态组）

| Param ID | 字段名 | 类型 | 编码说明 |
|---|---|---|---|
| `0x0000` | `PlaybackStatus` | `u8` | `0` = Stopped（标题/歌手为空且时长 ≤ 0）；`1` = Playing；`2` = Paused |
| `0x0001` | `PlaybackElapsedTimeInMilliseconds` | `u32 BE` | 当前已播放进度（ms，播放中实时插值，暂停时冻结） |
| `0x0005` | `PlaybackShuffleMode` | `u8` | 固定 `0` |
| `0x0006` | `PlaybackRepeatMode` | `u8` | 固定 `0` |
| `0x0007` | `PlaybackAppName` | UTF-8 + `\0` | 宿主应用展示名（如 `"MediaBridge"`） |
| `0x000C` | `PlaybackSpeed` | `u16 BE` | `clamp(round(playbackRate * 100), 0, 65535)`，暂停/停止时为 `0` |

> **四种 `0x5001` 报文形态**：
> 1. **完整曲目更新**：包含 `GROUP_MEDIA_ITEM`（若当前代封面已存在则附带 `0x001A`）+ `GROUP_PLAYBACK`；用于切歌、暂停/播放切换、首次订阅。
> 2. **独立封面宣告**：仅包含 `GROUP_MEDIA_ITEM` 且内部只有单个 TLV `0x001A = transferId`；在每次发起新封面传输前立刻发送，用于把新 `transferId` 绑定给车机。
> 3. **450ms 播放进度心跳**：**只包含 `GROUP_PLAYBACK`**，完全省略 `GROUP_MEDIA_ITEM` 与 `0x001A`（防止车机每 450ms 重新请求封面或画面闪烁）。
> 4. **空闲态更新**：只包含 `GROUP_PLAYBACK`（`status=0, elapsed=0, speed=0`），不含 `GROUP_MEDIA_ITEM`。

---

## 4. 专辑封面文件传输协议（File Transfer Datagram）

所有封面二进制数据包都作为 payload 发送在链路层协商出的 **File Transfer Session ID** 上。

### 4.1 Transfer ID 分配规则

- 类型：`u8`（单字节无符号整数）
- 取值区间：**`128 .. 254`** 循环递增（`id >= 254 ? 128 : id + 1`）。
- 避开 `0..127`（避免与车机自用/保留 ID 冲突）及 `255`。每次新封面传输分配全新 ID，使车机能精确区分新旧封面的异步回包。

### 4.2 Datagram 报文格式与全部 Opcode

所有 File Transfer Datagram 至少 2 字节：`[0] = transferId (u8)`，`[1] = flags / opcode (u8)`。解析对端回包时取 `opcode = datagram[1] & 0x0F`。

| Opcode / Flags | 名称 | 方向 | 报文结构 | 语义 |
|---|---|---|---|---|
| `0x04` | `FT_SETUP` | 手机 → 车机 | **固定 12 字节**：<br>`[0]` `transferId`<br>`[1]` `0x04`<br>`[2..9]` `u64 BE jpegSize`<br>`[10..11]` `0x00 0x02`（文件类型 `2 = NowPlayingArtworkData`） | 通知车机待传封面大小与类型，请求车机下发 `FT_START` |
| `0x01` | `FT_START` | 车机 → 手机 | `2B`: `[id][0x01]` | 车机就绪，允许手机开始（或从 `PAUSED` 恢复）发送数据分片 |
| `0x03` | `FT_PAUSE` | 车机 → 手机 | `2B`: `[id][0x03]` | 暂停分片发送（保留当前 `offset`，不取消传输，等待下一次 `FT_START` 续传） |
| `0x80` / `0x00` / `0x40` / `0xC0` | `FT_DATA` | 手机 → 车机 | `2B + chunkLen`:<br>`[0]` `transferId`<br>`[1]` `(first ? 0x80 : 0) \| (last ? 0x40 : 0)`<br>`[2..]` JPEG 分片字节 | `0x80`=首片、`0x00`=中间片、`0x40`=末片、`0xC0`=单片即完整文件 |
| `0x05` | `FT_SUCCESS` | 双向 | `2B`: `[id][0x05]` | 车机收完末片后发给手机；手机收到后置状态为 `DONE` 并**原样回发 `[id][0x05]`** 完成握手闭环 |
| `0x02` | `FT_CANCEL` | 双向 | `2B`: `[id][0x02]` | 任一方中止本次传输 |
| `0x06` | `FT_FAILURE` | 车机 → 手机 | `2B`: `[id][0x06]` | 车机接收失败（校验/内存错误等），手机清理当前传输并清空链路文件队列 |

### 4.3 双模发起流程（标准模式 vs 接收端主导模式）

```mermaid
sequenceDiagram
    participant App as 手机端 (Media + iAP2)
    participant Car as 车机端

    Car->>App: Control(0x5000) StartNowPlayingUpdates (含 0x001A)
    App->>Car: Control(0x5001) 完整曲目信息
    Note over App: 分配 transferId (128..254)<br/>取消上一张未完成的封面传输

    App->>Car: Control(0x5001) 仅 GROUP_MEDIA_ITEM(0x001A = id)

    alt 模式1: 车机 SYN 声明了 kind=1 (标准主动模式)
        App->>Car: FileSession FT_SETUP [id, 0x04, u64 size, 0x00, 0x02]
        Note over App: 状态 = AWAIT_START (受 5s 空闲 / 30s 总超时约束)
    else 模式2: 车机 SYN 未声明 kind=1 (接收端主导模式)
        Note over App: 跳过 FT_SETUP<br/>状态 = AWAIT_START (豁免 5s/30s 超时，等待车机拉取)
    end

    Car->>App: FileSession FT_START [id, 0x01]
    Note over App: 状态 = SENDING (模式2此时重置 startedAtMs)<br/>异步单线程按 15ms 节流 + 窗口背压分片发送

    loop 直到 offset == jpeg.size
        App->>Car: FileSession FT_DATA [id, flags(0x80/0x00/0x40/0xC0), chunk <= 1800B]
        opt 车机流控
            Car->>App: FileSession FT_PAUSE [id, 0x03]
            Car->>App: FileSession FT_START [id, 0x01]
        end
    end
    Note over App: 末片发出后状态 = AWAIT_SUCCESS

    Car->>App: FileSession FT_SUCCESS [id, 0x05]
    App->>Car: FileSession FT_SUCCESS [id, 0x05]
    Note over App: 状态 = DONE
```

### 4.4 传输状态机与异常处置

状态枚举：`AWAIT_START` → `SENDING` ⇄ `PAUSED` → `AWAIT_SUCCESS` → `DONE`。

1. **分片上限与防御**：
   - `chunkLimit = min(1800, maxFilePayload() - 2)`（2 字节给 `[id][flags]`）。
   - 若 `chunkLimit <= 0`（异常小 MTU），必须立即中止传输、清空待发队列并发送 `FT_CANCEL`，严禁陷入 `offset` 不前进的死循环。
2. **切歌 / 新封面 / 取消订阅时的旧任务清理**：
   - 只要 `trackGeneration` 变化、收到新封面、`0x5002` 退订、`sendIdle()` 或链路重同步：
     1. 锁内设置旧传输 `cancelled = true` 并置空 `activeTransfer`；
     2. **锁外**调用链路层 `cancelFileTransfers()` 移除所有积压在 `sendBacklog` 和 `unacknowledged` 中的文件会话帧（同时推进 ACK 地板防止滑窗卡死）；
     3. 若旧传输尚未 `DONE`，且**不是**“接收端主导模式仍停留在 `AWAIT_START`”，向车机发送 `[oldId][0x02]` (`FT_CANCEL`)。
3. **文件帧的链路层发送策略**：
   - 文件分片调用链路层 `sendFile(datagram, now, awaitAck = false)`：不挂入控制帧重传表，避免大体积封面阻塞控制指令；
   - 同时分片泵每发一片前轮询 `canSendFileNow()`（校验链路为 `NORMAL` 且 `sendBacklog` 为空且在途未确认控制帧未满窗），满窗时休眠至少 `5 ms` 让路给控制帧，每片正常间隔 `15 ms`。

---

## 5. 全链路心跳、轮询、节流与超时总表

| 层级 | 机制名称 | 周期 / 阈值 | 具体行为与设计目的 |
|---|---|---|---|
| **AirPlay 传输层** | RTSP `/feedback` 心跳 | 每 **`1,000 ms`**（超时 `5,000 ms`） | 发送空体 `POST /feedback`；若返回非 200 状态码，立即关闭控制 Socket 并判定投屏断开 |
| **AirPlay Type-130 隧道** | `"sync"` / `"rply"` 保活 | 车机触发即时应答 + TCP KeepAlive | 收到 32B `totalSize=32, tag4="sync"` 包立即回 32B `tag4="rply"` 并回填原 8B `seq` |
| **iAP2 链路层** | 链路 Pacer 定时器 | 每 **`200 ms`** | 驱动 `advanceTime(now)`（重传到期检查）、收发队列 drain，并顺带调用 `checkTimeout(now)` 检查封面超时 |
| **iAP2 链路层** | 握手重发定时器 | Marker **`1,000 ms`** / SYN **`500 ms`** | 协商态（`NEGOTIATING`）持续重试，进入 `NORMAL` 态立即清零 |
| **iAP2 链路层** | 帧重传 RTO & EAK | 采用车机 SYN 的 RTO，夹紧于 **`500..10,000 ms`**（默认 `4,000 ms`），最多 **`4`** 次 | 控制帧超时重传；收到 `EAK (0x20)` 立即定向重传最早缺失帧不等 RTO；允许有界 Peer Re-SYN（最多 `3` 次），每次重同步递增 `controlGeneration` 并重置封面通道 |
| **媒体编排层** | NowPlaying 播放进度心跳 | 每 **`450 ms`** | 调用 `sendHeartbeat(track)`，**只发 `GROUP_PLAYBACK`、省略 `GROUP_MEDIA_ITEM` 和 `0x001A`**；根据 `lastPositionUpdateTime` 与 `playbackRate` 线性插值 `elapsedMs`（暂停时冻结），进度流畅且零闪烁 |
| **封面传输层** | 分片发送节流（Pacing） | 每片 **`15 ms`**（窗满退避 `>= 5 ms`） | 独立单线程执行器异步分片，避免短时突发塞爆车机接收缓冲与阻塞控制帧 |
| **封面传输层** | 双重超时看门狗 | 空闲超时 **`5,000 ms`** / 总超时 **`30,000 ms`** | 任一超限立刻中止并发送 `FT_CANCEL`；**例外**：接收端主导模式下停在 `AWAIT_START` 阶段豁免超时（仅 5s 记一次日志），收到 `FT_START` 后重置 `startedAtMs` 重新计时 |
| **手机媒体采集层** | 系统媒体轮询兜底 | 每 **`1,000 ms`** + 回调即时刷新 | 配合 `MediaSessionManager` 与 `MediaController.Callback` 监听元数据/播放态变化；仅当字段变化或进度漂移 `> 1,500 ms` 时才发布新快照 |
| **手机媒体采集层** | 封面下载超时与失败冷却 | HTTP 超时 **`5,000 ms`** / 重试冷却 **`2,000 ms`** | 防止坏链或离线环境下高频重试封面拉取 |

---

## 6. 手机端封面采集、图像处理与世代防串扰

### 6.1 媒体控制器黏性选台策略

1. 过滤本应用自身包名（防止自身音频保活会话污染正在播放信息）。
2. 按以下 4 级优先级选出唯一目标 `MediaController`：
   1. 上一次选中的控制器仍处于 `STATE_PLAYING` → 保持不变；
   2. 否则选列表中第一个 `STATE_PLAYING` 的控制器；
   3. 否则保持上一次选中的已暂停控制器（防止系统重排列表导致切走当前暂停歌曲）；
   4. 否则选第一个带有非空 `MediaMetadata` 的控制器。
3. 目标会话 Token 切换时立即清空封面缓存。

### 6.2 封面提取、外网路由与正方形压缩管线

1. **数据源优先级**：
   - 优先读取 `MediaMetadata.METADATA_KEY_ALBUM_ART`，次选 `METADATA_KEY_ART`（直接 `Bitmap`）；
   - 若无直接 Bitmap 或编码失败，再回退读取 `METADATA_KEY_ALBUM_ART_URI` / `METADATA_KEY_ART_URI`。
2. **网络下载关键细节（Wi-Fi 无外网场景必做）**：
   - 当手机 Wi-Fi 已连上车机 AP（无公网）时，普通 `URL.openConnection()` 会失败。
   - 对 `http` / `https` URI，必须通过 `ConnectivityManager` 查找同时具备 `NET_CAPABILITY_INTERNET` 与 `NET_CAPABILITY_VALIDATED` 的网络（如蜂窝移动网），调用 `validatedNetwork.openConnection(url)` 发起下载；同时支持 `content://`、`file://`、`android.resource://`。
   - 下载流设置严格字节上限 **`2 MB`**、连接与读取超时 **`5,000 ms`**。
3. **防重复编码缓存键**：
   - `cacheKey = "$packageName|$title|$artist|$album|$artUri|$bitmapSampleSignature"`
   - `bitmapSampleSignature`：硬件位图记 `"hw:${w}x$h"`；软件位图取 3×3 网格（`w/6, w/2, 5w/6` × `h/6, h/2, 5h/6`）9 个像素点做轻量哈希，避免同一张图在 1s 轮询时重复压缩。
4. **图像归一化与有界 JPEG 编码（独立异步单线程执行）**：
   - 解码 URI 字节流时先 `inJustDecodeBounds=true` 测尺寸，按短边计算 2 的幂次 `inSampleSize`（保留中心正方形至少 `600px`，同时保证长边解码后 `<= 4096px` 防 OOM）。
   - 若源 Bitmap 为 `Bitmap.Config.HARDWARE`，先拷贝为软件 `ARGB_8888` 再处理。
   - **中心正方形裁剪 + 缩放**：`side = min(w, h)`，居中裁出 `side × side`，再缩放到 `outSide = min(side, 600)`（即上限 **`600 × 600`**）。
   - **有界质量压缩**：初始 JPEG 质量 **`82`**，若编码结果 `> 256 KB` 则每次降 **`12`** 直到 **`46`**；若最低质量仍超 `256 KB` 则放弃该图。
   - 对最终 JPEG 计算 **`SHA-256`（小写十六进制）** 作为 `artworkHash`，回写缓存并触发一次即时快照刷新。

### 6.3 世代防串扰与去重（Generation Guard）

- **单调递增 `trackGeneration`**：
  - 定义曲目身份键：`key = "$packageName|$title|$artist|$album|$durationMs"`。
  - 会话重置、曲目清空或 `key` 变化时，`trackGeneration++` 并清空 `lastArtworkSentGen` / `lastArtworkSentHash`。
- **发送门控**：
  - 仅当 `mediaSubscribed && receiverWantsArtwork && artworkFeatureEnabled` 同时为真时才发送封面。
  - 若 `artwork.trackGeneration < currentTrackGeneration`（旧歌异步下载迟到），直接丢弃。
  - 若 `(lastArtworkSentGen == trackGeneration && lastArtworkSentHash == artworkHash)`（同一首歌同一张图已发过），直接跳过不重传。
  - 封面发送顺序严格在曲目元数据 `0x5001` 之后；运行中动态开启/关闭封面功能开关时，立即重置去重标记并按需补发曲目与封面。

---

## 7. 并发模型与防死锁硬性约束

实现时极易在“桥接/链路锁（`BridgeLock`）”与“封面通道锁（`MediaChannelLock`）”之间产生 **AB-BA 死锁**：
- 方向 A（入站线程）：持 `BridgeLock` 解析链路帧 → 回调 `onFileTransferReply()` / `onSubscription()` 尝试获取 `MediaChannelLock`。
- 方向 B（业务/分片线程）：持 `MediaChannelLock` 发曲目/发分片/检查超时 → 调用 `sendControl()` / `sendFileDatagram()` / `cancelPendingFiles()` / `canSendFileNow()` / `maxFilePayload()` 尝试获取 `BridgeLock`。

**必须遵守的解耦铁律**：
1. **入站链路由 `postActions` 延后派发**：链路层持 `BridgeLock` 完成状态更新后，将 `onFileTransferReply(bytes)`、`onSubscription(sub)`、`reset()` 等动作收集到局部列表，**完全释放 `BridgeLock` 后**再逐条执行。
2. **出站通道锁外执行所有外部回调**：封面通道内部仅在持 `MediaChannelLock` 时做纯内存状态机切换、摘取待取消传输和拷贝分片字节；所有外部调用（`sendControl`、`sendFileDatagram`、`cancelPendingFiles`、`canSendFileNow`、`maxFilePayload`、`hasFileSession`、`peerDeclaresFileTransfer`）**一律在释放 `MediaChannelLock` 后调用**。
3. **分片发送与取消原子协作**：每个 `ActiveTransfer` 持独立 `AtomicBoolean cancelled` 与 `AtomicBoolean workerActive`；取消时先置 `cancelled = true` 并从状态机摘除，后台分片线程在每个循环步检查 `cancelled` 与 `activeTransfer === transfer`，确保旧线程立即退出且不与新传输交叉发包。

---

## 8. 交付验收清单（供开发 Agent 编写测试）

1. **订阅与空闲态**：`0x5000` 空 body / 仅部分属性 / 不含 `0x001A` 解析正确；无曲目订阅发空闲 `0x5001`；`0x5002` 退订立刻取消在途传输。
2. **心跳不闪图**：`450 ms` 进度心跳仅含 `GROUP_PLAYBACK`，绝对不包含 `GROUP_MEDIA_ITEM` 与 `0x001A`；播放中进度递增、暂停时冻结。
3. **双模封面传输**：
   - 标准模式（`peerDeclaresFileTransfer = true`）：`0x5001(0x001A)` → 12B `FT_SETUP`（`fileType=2`）→ 等 `FT_START` → 分片标志位 `0x80 / 0x00 / 0x40`（单片 `0xC0`）→ 收 `FT_SUCCESS` 并回发 `FT_SUCCESS`。
   - 接收端主导模式（`peerDeclaresFileTransfer = false`）：跳过 `FT_SETUP`，`AWAIT_START` 超过 5s 不超时，收到 `FT_START` 后正常分片并在超时起算点重置计时。
4. **流控与异常**：`FT_PAUSE` 暂停后 `FT_START` 从原 `offset` 续传；`FT_CANCEL` / `FT_FAILURE` 清理状态并清链路队列；`maxFilePayload <= 2` 立即安全中止不死循环；5s 空闲超时与 30s 总超时均触发 `FT_CANCEL`。
5. **世代防串扰与图像处理**：旧歌异步迟到封面被 `trackGeneration` 拦截；同歌同哈希不重发；非正方形大图正确中心裁剪为正方形且 `<= 600×600`、`<= 256 KB`。
6. **并发压测**：双线程高并发交替驱动 `BridgeLock + onFileTransferReply` 与 `sendTrack + sendArtwork + wantsArtwork`，5 秒内无死锁、无异常完成。
