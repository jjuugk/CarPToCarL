# AA 协议直连车机 + CarLife 本地劫持取画：可行性方案

> **结论（📐 调研方案，未实现）**：技术上可行，卡点不在 root，在**证书来源**和 **GPL 合规**。
> 取画链路（CarLife 本地劫持）一行不用改，只需在 `VideoSink` 位置换一个 AAP 实现；
> 但 AARE 协议栈是 GPL-3.0，不能并进当前 MIT 主仓，必须独立子项目/分支承载。

## 0. 目标与边界（用户已确认的场景）

- **车机侧**：原生支持 Android Auto（AAP）的车机，手机作为 AA Server 被车机连入。
- **手机侧**：跑 AADisplay 剥离出来的纯 Kotlin AAP 协议栈（App 进程，**无 root / 无 LSPosed**）。
- **画面源**：复用本项目现有的「本地 CarLife 劫持」——手机连 `127.0.0.1` 的 CarLife 引擎，
  拿它推来的 Annex-B H.264，不建虚拟屏、不投第三方 App。
- **不做**：第三方 App 投屏（那需要 system_server 注入 + root，是 AADisplay 的双虚拟屏路线）。

## 1. 架构：换出口，不换源

```
车机（原生 Android Auto Client）
    ↕  AAP：BT 发现 → WiFi AP / USB AOA → TLS（证书来自 Google CarService APK）
┌───────────────────────────────────────────────────────────┐
│ 手机 App（纯 App 进程，无 root）                            │
│                                                           │
│  AapSourceSession（AARE 协议栈，被 AADisplay 验证过）        │
│   ├─ VideoChannel  ←  AapVideoSink（新增，实现 VideoSink）  │
│   ├─ AudioChannel  ←  AapAudioBridge（新增）                │
│   └─ InputChannel  →  AapTouchRouter（新增）                │
│                            ↓                              │
│  CarLifeHijack（现有，不动）：7240/9340 回环                │
│   ├─ H.264 → VideoSink.submitH264()                        │
│   ├─ PCM   → CarLifeAudioSink                              │
│   └─ 触控  ← handleTouch()（现有 contain 坐标映射）          │
│                            ↕                              │
│  手机原生 CarLife 引擎（荣耀/百度版）                       │
└───────────────────────────────────────────────────────────┘
```

**为什么这是最小改动**：本项目 `video/VideoSink.kt` 的注释已经写明「将来第三种协议要接管画面，
实现本接口即可，不必改 carlife 一行」。AA 就是这第三种协议。当前实现是 AirPlay 的
`VideoSender`，新实现换成 AARE 的 `VideoChannel` 即可。

## 2. 两头接口对接（核心工作量）

### 2.1 项目出口：`VideoSink`（`app/src/main/java/.../video/VideoSink.kt`）

| 方法 | 语义 |
|---|---|
| `isRunning` | 发送端是否在跑，决定源缓存还是直送 |
| `seedCsd(annexB)` | 首帧前预置 SPS/PPS |
| `submitH264(data, keyFrame, sourceTimestampMs)` | 投递一帧 Annex-B；返回是否写出 |
| `onSourceRestart(reason)` | 源重建：清配置态、丢旧 IDR、拒收 P 帧 |
| `noteWriteStall()` | 写阻塞观测上报 |

### 2.2 AA 入口：`AvcSink` / `VideoChannel`（AADisplay `AapDisplayBridge.kt`）

AADisplay 里协议栈的视频入口是这段回调（已实证）：

```kotlin
val avcSink = AvcSink { bytes, ptsUs, key, config ->
    val ch = video ?: return@AvcSink
    if (config) { ch.sendCodecConfig(bytes, 0, bytes.size); return@AvcSink }
    val buf = acquireFrameBuf(bytes.size)   // aare 要求帧前留 10 字节线路头
    System.arraycopy(bytes, 0, buf, 10, bytes.size)
    ch.sendFrame(buf, 10, bytes.size, ptsUs, key) { releaseFrameBuf(it) }
}
```

### 2.3 适配映射（新增 `AapVideoSink`）

| VideoSink | → AARE | 注意点 |
|---|---|---|
| `seedCsd(annexB)` | 拆 SPS/PPS → `ch.sendCodecConfig()` | 先于首帧；引擎自带 SPS 时会被覆盖 |
| `submitH264(data, key, ts)` | 拆 Annex-B NAL → `ch.sendFrame(buf, 10, size, ts*1000, key,回收)` | **10 字节 headroom 必须留**；PTS 毫秒→微秒；buffer 要池化复用（8Mbps/30fps 下每帧新数组 = ~35KB/s GC 压力） |
| `onSourceRestart()` | 清 AAP 配置态 + `requestKeyFrame()` | 帧计数器不能归零（nonce 复用会导致 AEAD 校验失败，与现有 AirPlay 实现同理） |
| `noteWriteStall()` | 计入 AAP 拥塞控制 | 可复用 AADisplay 的 60→30 降级策略 |

**待验证点**：AARE `VideoChannel.sendFrame` 期望的 access unit 是 Annex-B 起始码还是
AVCC 长度前缀——AADisplay 的编码器输出经 `EgressMediaSource.video` 归一化后才进 `AvcSink`，
需要在 M0 用 Google DHU 实测确认；若不一致，加一层 NAL 长度前缀转换（不改取画源）。

## 3. 连接链路（无需 root，但需 Google AA）

AADisplay 的 `AapSourceSession.start()` 流程（源码实证）：

1. `PhoneCertStore.ensureExtracted(app)` —— 从已安装的
   `com.google.android.projection.gearhead`（Google Android Auto）APK 提取 CarService **叶证书**，
   落到 `files/aap_certs/carservice/`；不把 Google 私钥打进包。
2. USB 监听（`UsbAccessoryTransport` / `AapUsbProbe`，AOA accessory）或
   无线监听（`WirelessAutoStarter` + BT 设备发现 → `WirelessConnector.connectWifi`）。
3. `AapSession(t, identity, PhoneDescription(...), callbacks, log, SessionOptions(...))` 建 TLS 会话。
4. 服务发现后绑定 `VideoChannel` / `AudioChannel` / 输入通道，回调里挂 `AapDisplayBridge.startFor()`。

**关键约束**：

- 目标车机必须原生支持 Android Auto。只有 CarLife / CarPlay 的车机不适用（选错了场景）。
- 用户手机**必须装过 Google Android Auto**用于证书提取；车机侧看到的是一个普通 AA 手机。
- 无线连接时车机 AP 通常无外网，需沿用 AADisplay 的
  `armCarAccessoryWifi` + `requestNetwork(CELLULAR)` 保蜂窝（否则导航断网）。
- 本项目已有的 ACK 停滞 / 厂商冻结对策（`canSend()` 时间闸）要同步评估——AARE 上游
  v1.6.0 已修过「从不 ACK 车机导致视频永久停摆」，与本项目踩过的坑同源。

## 4. 音频与触控

- **音频**：CarLife 引擎推 PCM → `CarLifeAudioSink`（现有）。现在这两路是
  「本机 USAGE_MEDIA 播放 → AudioPlaybackCapture → AirPlay RTP」。AA 下改为
  直接送 `AudioChannel.sendPcm()`，省掉播放/捕获往返；但必须按车机协商的
  `AudioConfiguration`（采样率/声道/编码）做适配——这是 AADisplay `AapAudioEgress` 已有的逻辑，
  可直接复用其格式协商与焦点重试（`FocusRetry`）。
- **触控**：车机 `PointerAction` / 方向盘键 → 归一化坐标 → 复用
  `CarLifeHijack.handleTouch()` 的 contain 映射回传 CarLife 9340。
  现有映射只处理 slot 0、24ms 节流，AA 侧多点/旋钮（`RelativeEvent`）需另接。

## 5. 合规红线（最重要的障碍）

`docs/current/LEGAL-NOTES.md` 明确写着本项目 **MIT + 全部依赖 Apache-2.0/MIT，无 GPL 传染**。
而 AAP 协议栈来源 `vendor/aare-aap` 是 [prototux/AARE](https://github.com/prototux/AARE)
**GPL-3.0-or-later**（pinned v1.6.0），AADisplay 自身也是 GPL 生态。

| 路径 | 做法 | 评价 |
|---|---|---|
| **A（推荐）** | 独立子项目 / 独立分支，GPL-3.0 单独发布；只在 IPC 边界与 MIT 主仓通信 | 合规清晰，主仓保持 MIT；代价是两个 App / 两套构建 |
| B | 自研 AAP 协议栈（按行为/格式复刻，不逐行翻译） | 可保持 MIT，但 AAP 握手+加密+多通道工作量巨大，且证书问题仍在 |
| C | 把 AARE 直接 vendoring 进主仓 | ⛔ 不可用：触发 GPL 传染，推翻项目第 5 节审计结论 |

另外注意：证书提取涉及 Google APK 的密钥材料，属「个人研究互操作」边界；
`LEGAL-NOTES.md` 第 2 节对「规避技术措施」已有中高风险标注，商业化前需律师过一遍。

## 6. 里程碑（先证伪再投入）

| 阶段 | 目标 | 通过标准 |
|---|---|---|
| M0 | Google DHU（PC 冒充车机）跑通 AARE + 证书提取 | DHU 出 AA 主屏，确认 `sendFrame` 帧格式与 headroom |
| M1 | 接 `AapVideoSink`：`CarLifeHijack` → DHU | 车机看到 CarLife 引擎画面，无花屏/关键帧洪泛 |
| M2 | 音频 + 触控闭环 | 车机有声、触点映射正确、方向盘键可用 |
| M3 | 真车（支持 AA 的车机）验证 | 证书被车机接受、无线/USB 建连稳定、断连重连不卡死 |
| M4 | 稳定性：ACK 停滞、USB suspend、蜂窝保活 | 复用现有看门狗 + AARE v1.6.0 的 `canSend()` 时间闸 |

**M0 不过就不要往下做**——它同时证伪三件事：证书可用性、帧格式、车机发现机制。

## 7. 结论

- 你之前那句「单屏采集推流不需要 root」在这个方案里**成立**：AAP 协议栈纯 App 进程，
  取画来自本地 CarLife 引擎回环，全程不碰 system_server / 虚拟屏 / root。
- 但「无 root」换来的代价是**两个硬门槛**：必须有 Google AA 证书、必须有支持 AA 的车机；
  再加上 GPL 合规必须拆成独立项目。
- 相比现在走 AirPlay 协议投 CarLife 画面，AA 直连的**唯一实质收益**是兼容原生 AA 车机；
  如果你的目标车机本来就不支持 AA，这条路没有意义，应继续走现有 CarLife/AirPlay 链路。

## 8. 依据

- AADisplay `AADisplay-Split-Lite-Carplay` 分支：`AGENTS.md`、`docs/EXECUTION.md`、
  `docs/AAP_NATIVE.md`、`vendor/aare-aap/README.md`、
  `aap/AapDisplayBridge.kt`、`aap/AapSourceSession.kt`、`egress/ProjectionEgress.kt`
- 本项目：`docs/current/carlife-hijack-integration.md`、`docs/current/LEGAL-NOTES.md`、
  `app/src/main/java/.../video/VideoSink.kt`
- 调研日期：2026-12-07

## 9. 实际落地状态（2026-12-07 晚，维护者拍板打破「无 GPL 传染」后）

方案从「独立 GPL 子项目」改为**直接进主仓**，并已落地（本地提交，未推送）：

**已完成（本机验证）**：
- `:aap` 独立 JVM module 原样搬入 AARE v1.6.0 协议核（18 Kotlin + 275 protobuf 生成类）。
  仅 `AapSession.kt` 4 处根包引用改成 import 短名（Kotlin 2.0.21 编译器限制，逻辑零变化）。
- `AapSessionHost`（会话编排）+ `AapFrameBridge`（M0 帧适配转正）：服务发现建 channels、
  自签证书握手、Annex-B 帧 10B headroom 池化、config 只推一次、源重启不重置帧计数。
- app 层 `AapVideoSink` / `AapAudioSink` / `AapLinkManager`：实现主仓 sink 接口，
  注册进 `LinkRouter` 的 AA 槽位；设置页加「用 Android Auto 协议连接（实验）」开关（默认关）。
- **回环单测 `AapBridgeLoopbackTest` 绿**：真实 AARE 会话 + HeadUnitSimulator 端到端，
  车机侧收到 SPS/PPS 与 IDR 逐字节一致。编译 / 全量单测 / 合规守卫均通过。
- GPL 合规：`NOTICE` §7 收录 AARE 声明，`LEGAL-NOTES.md` §5.1 记录决策。

### 9.1 第二轮补齐（2026-12-07 深夜，四项 M3 代码路径落地）

上一轮留下的四项"未做"已在本轮全部落地代码路径（本机可编译 + 纯 JVM 单测，
**真车行为仍需有设备时验证**）：

- **连接层 Transport**：搬入 AADisplay 的 `HeadUnitNetwork` / `WirelessConnector` /
  `UsbAccessoryTransport` 到 `app/.../aap/transport/`。裁掉 3 处 LSPosed `CoreApi` 调用
  （cellular 策略 sweep、`armCarAccessoryWifi`、realtime boost）——普通 App 用
  `ConnectivityManager.requestNetwork` + `WifiNetworkSpecifier` 已能达到同等"蜂窝保上网"效果。
  `UsbAccessoryTransport` 的隐藏 API `SystemProperties` 改反射读取。`AapLinkManager.connectDefault()`
  扫描已配对无线 AA 车机（RFCOMM→bootstrap→TCP 5277）或已附着 USB accessory，设置页选 AA 时后台触发。
- **Google AA 证书**：搬入 `PhoneCertStore` + `AaApkKeyExtractor`（纯 Android PackageManager + Base64，
  无 LSPosed 依赖），`install(context)` 时主动提取；`connect()` 默认 provider 取 CarService 叶证书
  （CarService 优先、自签兜底）。本机无 AA APK 时走自签路径。
- **触控回注**：抽出 `TouchMapper`（aap module，纯 JVM）做 AA PointerAction→逐槽 down 边沿翻译，
  维护 pointerId→slot(0/1) 稳定映射，处理 DOWN/POINTER_DOWN/MOVED/POINTER_UP/UP 与"最后 UP 后补
  POINTER_UP"的幽灵防护。坐标按 CarLife canvas 夹紧。**坐标域（touch panel vs 内容区裁剪）
  各厂商不同，仍需真车采样决定是否要引入 AADisplay 那套 normW/content rect 归一化表。**
- **音频重采样**：`PcmResampler`（aap module，纯 JVM）把 CarLife 48k PCM 线性插值重采样到
  AA 协商的 samplingRate/numberOfChannels（16k/32k/44.1k/48k、单/双声道互转），
  `AapAudioSink.attachChannels` 从各 AudioChannel 的协商 config 读目标格式，PTS 按实际采样数推进。

**本轮新增单测**：`PcmResamplerTest` 6 项（零拷贝/降采样/声道互转/插值/异常参数）、
`TouchMapperTest` 5 项（单点/双指稳定/三指忽略/幽灵 UP/reset）全绿；连同上一轮回环测试，
`:aap:test` 共 12 项通过。全量编译 / 单测 / 合规守卫通过。

**真机仍需验证**（本机无 adb / 无 AA 车机）：车机是否接受证书链、RFCOMM/WiFi bootstrap 在实车
时序下的稳定性、USB AOA 权限请求、触控坐标域归一化、重采样后音画同步。代码路径已就位。

**关键边界**：默认 CarPlay 时逐字节旧行为——AA 协议核虽静态编进 APK（所以 GPL 义务与
是否选用无关），但不选 AA 就不实例化会话、不往 AA sink 投任何数据。
