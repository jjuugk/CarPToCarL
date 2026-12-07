# 车机/接收端判据：怎么判断、为什么这样判断

> **一句话结论 + 状态**：✅ 本项目**不靠品牌名硬分支**——型号/品牌只做「先验提示」和少数
> 已实车证实的快路径，真正分派以**车机自报的能力清单**和**实测行为**为准；每条判据都带
> 可解释日志（`PROFILE:` / `PROTO 本轮档位：`），判错时能看出是哪条信号误导。
>
> 配套：[CARPLAY-CONNECTION-CODE-MAP.md](CARPLAY-CONNECTION-CODE-MAP.md)（代码入口）、
> [carplay-connection-layers-20261109.md](carplay-connection-layers-20261109.md)（分层架构）。

## 0. 两条铁律（来自 HID 描述符教训的推广）

写在 `iap2/ReceiverProfile.kt` 类注释里，改判据前先读：

1. **按能力分支，不按版本号/品牌硬编码**。srcvers / features 只做先验提示，真正分派以
   能力清单（`0x1D01` 收/发清单、audioFormats、hidDescriptors）与实测行为为准。
2. **判定必须可解释**。`describe()` 把依据写进日志，判错时一眼看出是哪条信号误导。

原因：同一品牌不同固件行为相反（奥迪 MIB3 3315 支持旧协议，4580 换成新栈），
不同品牌同一栈却行为一致（别克/凯迪拉克都是 Cinemo）。品牌判据一旦写死，
要么修一台坏一片，要么换固件就失效。

## 1. 三类信号与到达时机

`ReceiverProfile.Signals`（:51）全字段可空，到多少算多少，`classify()` 是纯函数：

| 信号 | 来源 | 时机 | 用途 |
|---|---|---|---|
| 身份名/型号/厂商 | `0x1D01` 身份帧 | 蓝牙 bring-up 早期 | 身份键 + 少数快路径 |
| 会发/可收消息清单（参 6/7） | `0x1D01` | 同上 | WiFi 代际、能力声明 |
| 语言/无线 CarPlay 组件/导航组件（参 12/24/30） | `0x1D01` | 同上 | **只进依据，不参与判定** |
| features 位图 / srcvers | mDNS TXT 或 `/info` | 端点解析期 | AirPlay 时代、配对策略 |
| 挑战长度偏好 / 拆链特征 / 静默 | 实车行为 | 整轮会话中 | 按车持久化学习 |

**参 12/24/30 为什么只进依据**：Cinemo 把组件写在 `0x11/0x12/0x18`，部分车机缺失或走私有
编号，拿它当硬分支会把已跑通的车型判进未知路径（`ReceiverProfile.kt:86-89`）。等有跨车型
实车证据再升级为判据。

## 2. 当前生效的判据表

### 2.1 协议代际（`ReceiverProfile.classify()` :84）

**AirPlay 时代 → 配对策略**（`PairingPolicy`）：

| 判据 | 结论 | 为什么 |
|---|---|---|
| features 无 bit38 `HK_PAIRING_AND_ENCRYPT` | `PRE_HOMEKIT` → `PLAINTEXT_ONLY`（`et=NONE`） | 老车机只认明文 + AES-CTR 屏幕流，继续配对会空转 120s |
| features 有 bit38 | `MODERN` → `REQUIRED`（先配对，失败降级） | 现代车机先配对 |
| 解析失败 | `UNKNOWN` → 先配对（保守） | **不能把「解析失败」当「不支持」**，否则正常车机被降级成明文 |

**WiFi 凭据代际**（`WifiGen`）：

| 判据 | 结论 | 为什么 |
|---|---|---|
| 清单声明 `0x5703`/`0x5702` | `LEGACY` | 有明确证据 |
| 两清单合计 ≥10 项且无 `0x57xx` | `NEW`（AP 信息由 `0x4301` 自带） | BMW iD9 形态 |
| 清单稀疏、无 `0x57xx` | `UNKNOWN` → 旧代优先 + 1s 后并行发 `0x4300` | **见下方翻案** |
| 两清单都没有 | `UNKNOWN` | 信号不足 |

> **翻案（2026-10-28）**：曾用「清单里有没有 `0x4300`/`0x4301`」判 NEW，错了。
> 奥迪 3315 清单含这两条却走旧协议（毫秒级回 `0x5703`）；大众车机同样含它们却是新版、
> 对 `0x5702` 只回链路 ACK。两份清单形态几乎一致，**清单本身分不开**。
> 因此改为 UNKNOWN + 发送端并行兜底：`0x5702` 发后 1s 无应答就同时发 `0x4300`，谁先回用谁
> （`LEGACY_WIFI_FIRST_WAIT_NANOS = 1_000_000_000`，`Iap2SenderSession.kt:462`）。
> 另一条铁律：**「有」不能证明「没有」**——清单只列 5 项的奥迪 3315 完全支持 `0x5702`。

### 2.2 车机是否主动发起（`AirPlayFeatures.supportsCarPlayControl()` :45）

bit37 `CARPLAY_CONTROL`：声明了才等车机发 ctrl 邀请 / `0x4301`；没声明的老车机只会等手机来连，
死等邀请是白等。null（解析失败）按旧行为处理。

### 2.3 0x4300 报文体形态（`AvailabilityBodyMemory.kt`）

四种形态：`DUAL_GROUPS`（双标识）→ `MODERN_NESTED`（嵌套，默认首选）→ `LEGACY_FLAT` → `NONE`。

| 判据 | 走哪条顺序 | 为什么 |
|---|---|---|
| `isCinemoStack() == true` | `GM_ORDER`：**双标识优先** | 别克 E2LB / 凯迪拉克收下只带 group1 的 `0x4300` 后只回链路 ACK、不发任何业务帧；缺 `group0`（有线标识）是共同点 |
| 其它 | `ORDER`：默认形态优先 | 保奥迪/宝马/测试台首包逐字节不变 |
| 车机声明能收 `0x4300` | 静默记忆**不再阻断发送**，且全静默时环形轮换三档 | BUICK_3138 三档各被判静默后就不发了，等于关掉唯一热点入口；写死 `order.first()` 又让三份字节完全一样 |

**`isCinemoStack()` 的判据**（`Iap2SenderSession.kt:618-629`）二选一：
- 身份里 manufacturer 含 `General Motors`；或
- `0x1D01` 的**全部**传输组件名都带 `Cinemo`。

> **必须是「全部」而不是「含一个」**（2026-11-16 修正）：宝马 MGU-81 的传输组件是
> `BMW 42056` / `BMW 42056 Wifi` / `CinemoHIDComponent`——它只是把媒体/HID 中间件换成
> Cinemo 组件，栈本身不是通用系。「含一个」会让它误吃双标识体 + 90s 宽限，与实测不符。

### 2.4 流顺序（`StreamOrderMemory.kt`）

| 判据 | 结论 | 为什么 |
|---|---|---|
| 用户开关 `forcedAudioFirst` | 一次 RECORD | 压过记忆：MBUX 在补发 RECORD 的同一毫秒拆链，归因链来不及写结论 |
| 记忆 `AUDIO_FIRST` / 型号快路径命中 | 音频优先 | 见下 |
| 默认 | RECORD 优先（保守默认） | 2026-10-17 那台奥迪 MIB3 实车：屏幕 SETUP 后 ~2s 内数据端口必须连上；音频 SETUP 往返 2091ms 时与 `Connection reset` 同一毫秒，5/5 复现。不是 DiPlay / PC 测试台结论，来源与边界见下 |

型号快路径 `KNOWN_AUDIO_FIRST = [magic-car-link, jybox, nbtevo, nbt-evo]`（:87）：
- JYBOX-80 / Magic-Car-Link：补发 RECORD 回非 200，还顺手关掉自己的 AirPlay 服务。
- BMW iD6（NBT Evo）：G38 实测补发 RECORD 回 200 后 **17ms** 通道关闭；F36 走音频优先
  稳定 3 分 15 秒。iD7/iD8 的 MGU **不在名单**，走「学」的路径。

> **「2s 看门狗」的来源与边界**
>
> 这条写在 `SessionController.kt:8282`、`VideoSender.kt:296`、`StreamOrderMemory.kt:10`，
> 转述自 **2026-10-17 奥迪 MIB3 实车**（DELPHI / AUDI 4260，Audi_MMI_0000）那批日志：
> `音频 SETUP 往返 2091ms` 与 `EVENT 读取结束 - Connection reset` 落在同一毫秒，5 次实测
> 全部复现；派生记录见 `docs/archive/stream-order-audio-first-20261109.md:24-32`。
> 原始日志未留在仓库，当前可复核的是这些代码注释 / 归档文档，**不是 DiPlay，也不是电脑上
> WinPlay / xcertplay 测试台**——测试台只出现在 MFi 长度、`0x4301`、SYN 方向、pair-setup
> 等差异里；流顺序的两条死法分别来自奥迪实车与 JYBOX-80 实车（issue #14）。

**「2s 看门狗」约束的是「第一次主 RECORD」的时间，不是「不许补发第二次 RECORD」**——
两者常被混为一谈。看门狗要求屏幕 SETUP 后尽快进入数据/RECORD 阶段，所以音频 SETUP
不能排在**主 RECORD** 之前；音频流是在会话已激活后加入的，按 AirPlay 语义仍要补发一次
RECORD 把它纳入播放。

**MIB3H SW3874（CL37 / 2302700）明确要补发**，依据：
- `docs/archive/mib3-firmware-3874.md`：静态逆向只确认接收端 320.17.7 的 RTSP 方法表含
  RECORD（:33），**没有**任何「禁止重复 RECORD」的条款；
- `docs/archive/audi-mib3-ea-tunnel-20261104.md:93-103`：3874 实车
  （`Audi_MMI_8349` / `AUDI 4260`，`CL37_MIB3H_AU_AS_G4x_2302700PROD`）日志里
  `08:26:19.815 流加入会话，补发 RECORD`，会话随后正常运行（中途拆链是 EA 隧道
  `0xEA04` 写进未建立的会话导致，与 RECORD 无关），用户 08:28:29 手动断开；
- `CHANGELOG.md:2425-2428`：把补发关掉的 P1 实验中，车机对音频 SETUP 回 200、给端口，
  却从不监听 controlPort、从不排播 → **有画面没声音**；恢复补发后正常。
  同一形态在 2026-10-17 奥迪上实测过；
- AMcar 上游 `Release`（1.2.19，由 3801/3874 实车打磨）最新代码仍是固定两次 RECORD，
  `ScreenRecoveryPolicy` 明写不碰初始 SETUP/RECORD。

→ 3874 走**默认 RECORD 优先 + 补发**即可，不需要开音频优先；开音频优先（一次 RECORD）
在这台车上也不影响使用，但那是另一条可行路径，不是补发有害的证据。真正需要关补发的是
MBUX、JYBOX-80、BMW NBT Evo / MGU-81 那些有独立实测的车机。
>
> 因此「排前面必超时」只对**那台车机 / 那批固件**成立，不能推广成所有奥迪 MIB3 的禁令。
> 用户后续实车反馈：**打开「音频优先」开关不影响使用**。默认仍保持 RECORD 优先以兼容
> 历史车机，但新车型可以先用开关验证，再决定要不要改默认。

### 2.5 MFi 挑战长度（`MfiLengthMemory.kt`）

按车持久化四档：`succeeded` / `silent` / `rejected` / `hardRejected`。

- 基线顺序按身份标记 `LEGACY_RECEIVER_MARKERS = [audi, delphi, mib, harman, porsche]`
  （`Iap2SenderSession.kt:544`）→ 真车 20B 优先，测试台 32B 优先。
- **硬拒绝（挑战期间直接断链）真正剔除**，不像普通拒绝那样排最后仍兜底：BMW EntryEVO
  16B 实测断链后，外层在死链上发 `0xAA05` 会让整轮失败。
- 迟到应答会误记「成功」（DiPlay 32B 的应答记到 20B 头上，之后每轮 20B 都被断链），
  所以 `recordHardRejected()` 即使该档等于已记「成功」也必须推翻（:130）。

### 2.6 音频档位（`AudioProfilePicker` / `AudioProfileMemory`）

按 `/info` 的 `audioFormats` 位图协商，不按品牌：媒体 102 `MainHighAudio` 优先于 100，
导航 101 `AltAudio` 独立流。AAC-LC 48k 排在 44.1k 前（奥迪 Q4 3873 实车 3~5 分钟开始卡顿）。

### 2.7 其它点状判据

| 位置 | 判据 | 原因 |
|---|---|---|
| `AirPlayClient.kt:276` | features 无 bit38 → `et=NONE` 明文 | 老车机配对空转 |
| `AirPlayClient.kt:2583` | `model == "MB_D-M-6"` | 特定车机的音频行为特判 |
| `IapTunnelCompat.kt:31` | `iAPChannel` 只有**明确否定**才拒绝 | 真 iPhone 成功会话协商结果是 `FeatureKey=0` |
| `DeviceIdentity.kt:49` | 占位名（`未知设备` 等）净化 | 车机把占位串原样上屏，HMI 认不出 |
| `PersonalAudioClassifier.kt` | CoD + 名字兜底排除耳机 | Android 16 常拿不到 `bluetoothClass` |
| `BtCompatPrefs.kt` | SDP 占位记录 + 监听常开（默认开） | 宝马 iD6 在 discovery 阶段就打「不支持」标签 |

## 3. 按车持久化记忆的公共约定

五个 Memory 类（`MfiLengthMemory`、`AvailabilityBodyMemory`、`StreamOrderMemory`、
`AudioProfileMemory`、`PairingMemory`）都用**同一套身份键**：

```
receiverKey = name + model + manufacturer 小写、非字母数字折叠成下划线、截断 64 字符
```

（`MfiLengthMemory.receiverKey()` :51，其余复用它）。

**换代作废旧记忆**（`protocol/ProtocolGeneration.kt`）：
- 观察 `era` + `wifiGen`，只有「已知 → 已知且不同」才算换代；
- `UNKNOWN → 已知` 是**信号补齐**（0x1D01 与 mDNS 到达顺序不同），不算变更，
  否则每台车第一次连都误报换代并白白清掉 MFi 记忆；
- 真换代时 `MfiLengthMemory.forget()`，回到基线重新学习——否则「升级固件后这台车突然连不上」。

## 4. 为什么这样判断连接方式：三条实证原则

1. **实测行为 > 自报声明**。车机清单说「能收 0x4300」却静默、说「不含 0x5702」却秒回
   `0x5703`——两次翻案都指向同一件事：声明只能证明「有」，不能证明「没有」。
   所以最终兜底永远是**并行发、谁先回用谁**，把判决权交给车机的实际应答。
2. **修一台车不能改坏已通的链路**。所有新分支要么是失败兜底（静默/超时后才走），
   要么按能力门控（Cinemo 栈、声明可收），默认路径保持奥迪/宝马/测试台逐字节不变。
3. **学出来的结论按车存、换代作废**。品牌快路径只收录「已被实车证实」的型号，
   其余靠一轮失败换长期正确（流顺序、挑战长度、报文体都是这个模式），
   并且判定依据必须能一行日志说清。

## 5. 加新判据前的检查清单

- [ ] 判据来自能力清单/实测行为，还是品牌名？后者要有实车证据且写进快路径名单。
- [ ] 会不会改变已跑通车型的**首包字节**？会的话改成失败兜底或能力门控。
- [ ] `describe()` / `dispatchSummary()` 能否一行说清本轮走了哪条、为什么？
- [ ] 信号缺失时是「保守走旧行为」还是被误判成「不支持」？
- [ ] 换代时旧记忆会不会把新车锁在老参数上（`ProtocolGeneration.observe()`）？
- [ ] 单测/纯 JVM（无 Context）下是否退化为固定档位，不污染其它用例？

> 历史取证：[gm-4300-dual-identifier-20261107.md](../archive/gm-4300-dual-identifier-20261107.md)、
> [buick-e2lb-availability-silence.md](../archive/buick-e2lb-availability-silence.md)、
> [stream-order-audio-first-20261109.md](../archive/stream-order-audio-first-20261109.md)、
> [carplay-no-projection-conditions.md](../archive/carplay-no-projection-conditions.md)、
> [PROJECT-GUIDE.md](PROJECT-GUIDE.md) §7 冲突红线。
