# CarPlay 连接代码地图（按层索引，对应 1.3.5）

> **一句话结论 + 状态**：✅ 本 App 在未 root 的 Android 手机上冒充 iPhone（CarPlay 发送端），
> 连接分五层（蓝牙 → 网络/发现 → iAP2 → AirPlay → 编排），每层都有**多条依车机能力选择的路径**；
> 本文是**代码视角**的入口/判据/状态机索引，架构视角见
> [carplay-connection-layers-20261109.md](carplay-connection-layers-20261109.md)，线格式见
> [PROTOCOL-NOTES.md](PROTOCOL-NOTES.md)。
>
> **怎么读**：出问题先按第 7 节定层，再到本文对应层找文件与行号；不要从报头往下通读。
> 车型/接收端判据**不在这里**，单独见 [HEADUNIT-DETECTION-RULES.md](HEADUNIT-DETECTION-RULES.md)。

## 1. 全链路一图

```
启动连接 SessionController.startConnection()          [:3508]
  │
  ├─ L1 蓝牙   Iap2BluetoothClient（主动连车机 …caff）  / Iap2BluetoothServer（等车机回连 …cafe）
  │              └─ 0x1D00/0x1D01 → MFi → 0x5703/0x4301 → 0x4E0E
  ├─ L2 网络   拿到 0x5703 → 静默入网 → 广播 _carplay-ctrl → 等车机 GET /connect
  │              └─ 发现 _airplay._tcp → 得到 7000 端口与公钥
  ├─ L3 iAP2   Iap2SenderSession（凭据/端点/控制会话）
  │              └─ 屏幕流起来后：VirtualIap2Link 在 AirPlay 事件通道重跑一遍控制会话
  ├─ L4 AirPlay /info → pair-setup → pair-verify → SETUP(110/100/102) → RECORD → 首帧
  └─ L5 编排   ConnectBudget 阶段计时 + 四类看门狗 + 换代作废旧记忆
```

## 2. L1 蓝牙链路：谁先动手

**两条入口同时开着，方向不同**（测试台能连不代表真车能连）：

| 入口 | 文件 | 方向 | UUID | 会话超时 |
|---|---|---|---|---|
| 主动 | `bt/Iap2BluetoothClient.kt` | 手机 → 车机 | 配件端 `00000000-deca-fade-deca-deafdecacaff`（:55） | 90s（:57） |
| 被动 | `bt/Iap2BluetoothServer.kt` | 车机 → 手机 | 手机端 `00000000-deca-fade-deca-deafdecacafe`（:57） | 60s（:59） |

`SessionController.ensureSessionObjects()` 里两个实例都装配（:3307、:3330），回调统一进
`onCarPlayEndpoint(endpoint, "车机回连" / "主动连车机")`。

### 2.1 出站循环的判据链（`Iap2BluetoothClient.connectLoop()` :377）

按顺序过闸，每一条都是实车踩出来的：

1. **手动断开冷却**（:402）：距上次手动断开 `< REACTIVATE_COOLDOWN_MILLIS=18s` 就等。
   依据：MIB3 4580 固件 `mediaDisconnectTimeout=15s`，15s 内重连只走
   `keepIAP2Session=1`（给凭据但不启动 projection），实测 1.2s 重连后 48s 无 mDNS。
2. **被动避让**（:414）：对端刚断开时先让车机回连 15s，避免双向 RFCOMM 碰撞。
3. **静默降噪**（:434）：入站活跃 / 会话已建立时不拨号；但**同一台车**的控制链路掉了例外
   （`BtSessionGate.linkRecoveryTarget()`），只对它补连，窗口 180s。
4. **候选筛选**（`candidateDevices()` :763）：已配对设备 → 目标 MAC 严格绑定 → SDP 缓存 →
   `PersonalAudioClassifier` 排除耳机/音箱 → `Iap2BluetoothDiscovery.attempt()` 排序。
5. **SDP 闸门**（:495）：所有模式都过。`awaitIap2Service()`（:225）两次 `fetchUuidsWithSdp` +
   等 `ACTION_UUID`；**没广播 = UNKNOWN（照旧直拨）**，明确返回且不含 `…caff` = MISSING。
   依据：凯迪拉克曾因没收到广播被跳过，13s 后指定同一地址却能连。
6. **断音频配置文件重试**（:563）：先保持 HFP/A2DP 直连一次，失败才断——顺序反了会在
   180ms 内失败（雪铁龙 R4 日志）。两个例外：`BtAudioHoldOption` 打开（MBUX 一断就拽 ACL）、
   个人音频设备（绝不为其断音频）。
7. **方向兜底**（:629）：SDP 层连续 `PASSIVE_FALLBACK_ROUNDS=2` 轮失败 →
   `awaitCarInitiated()`（:722）停掉主动探测 60s，让车机连我们的 `…cafe`。
   显式目标被 SDP 判死时**立即**转被动（MBUX 只走自己发起，主动拨会把控制器打到 `CONTROLLER_BUSY`）。
8. **退避**（:661）：连续失败 `16s → 20s → 24s → 30s → 45s → 60s`（:87）。
   起点必须 > 15s 的车机移除计时器；车机靠近时 `requestImmediateRetry()` 截到最多 10s，
   60s 内只催一次。

### 2.2 门闸状态（`BtSessionGate`，同文件 :1020）

| 字段 | 作用 |
|---|---|
| `inboundActive` / `sessionActive` | 入站活跃 / CarPlay 会话已建立 → 出站静音 |
| `iap2Ready` | 控制链路 bring-up 完成，音频配置守卫据此收工 |
| `controlConnectCount` | 本轮车机是否真连进来（守卫只看本轮计数变化） |
| `bluetoothHandedOff` | `disableBluetooth` 交接完成，RFCOMM 断开属预期，不反向补拨 |
| `linkLostPeerAddress` / `linkLostAt` | 控制链路掉线，只对这台补连 180s |
| `manualStopAt` | 手动断开冷却起点（18s） |
| `remoteDisconnectAt` | 对端结束会话后的 15s 被动避让 |

### 2.3 身份与可见性

- `bt/BtCompatPrefs.kt`（默认**开**）+ `bt/BtIdentityProbe.kt`：注册两条占位 SDP
  （`2d8d2466…` CarPlay UUID、`02030302…` Wireless iAP v2），并把 iAP2 监听常开。
  车机在**配对/discovery 阶段**就给它打「不支持 Apple CarPlay」标签，晚了没用。
- `util/DeviceIdentity.kt`：真实蓝牙 MAC 解析顺序：手填 → sysfs → `Settings.Secure` →
  adapter 反射 → shell（:83）。车机在 `0x4300` 无线组与 `0x4E0E` 校验它是否等于实际 RFCOMM
  对端，占位 `02:00:00:00:00:00` 会被静默丢弃。
- `util/DeviceIdentity.ensureUsableBluetoothName()`（:244）：本机蓝牙名是「未知设备」等
  占位串时改成可用名（`setName()`，普通权限）。2026-12-28 起 **iAP2 `0x4E09`、MIB3 突发与
  AirPlay SETUP `name` 统一按这个手机蓝牙名自报**（`DeviceIdentity.deviceNameOr()`），不再写死 `iPhone`。

## 3. L2 网络与发现

**入网按「打扰程度」三级，永远从最安静的开始**（`SessionController.onWifiCredentials()`）：

| 顺位 | 做法 | 代码 |
|---|---|---|
| 1 复用 | 系统已连该热点（已保存/上轮残留）→ 只 `bindProcessToNetwork` | `tryReuseCarNetwork()` |
| 2 specifier | `WifiNetworkSpecifier`，系统有授权时静默满足 | `joinCarWifiSpecifier()` |
| 3 建议 | `WifiNetworkSuggestion` 等系统自己关联 | `joinSilentlyBySuggestion()` |

硬约束：**不得出现自家弹窗**；失败只记日志、自动重试 2 次（`net/SilentJoinPolicy.kt`），
避免吃掉车机 27s 的等待窗口。

发现是**双向**的，缺一半就互等：

```
手机 ──广播 _carplay-ctrl._tcp──▶ 车机   （net/CarPlayCtrlAdvertiser.kt）
        TXT: id=<真实蓝牙MAC>, srcvers=950.7.1；改了车机连探测都不发
车机 ──GET /ctrl-int/1/connect──▶ 手机   （SessionController.onCtrlInvite() :3115）
        （探测通过才下发 0x4301）
车机 ──广播 _airplay._tcp──▶ 手机        （net/CarPlayServiceBrowser.kt）
        TXT: deviceid / features / pk / pi / model
```

- `pi` 是接收端持久标识：同一台车机的 `pi` 变了 = 它的 AirPlay 服务进程重启过。
- `net/AirPlayFeatures.kt`：features 低 32 位在高 32 位之前（:23）；bit38 = 配对/加密，
  bit37 = 车机主动发起。**解析失败返回 null，按「保持旧行为」处理**，不能当「不支持」。
- `net/WifiLinkWatchdog.kt`：静默绑定没有 `onLost` 回调，靠 `watchLoss()` 补。

## 4. L3 iAP2 控制面

`iap2/Iap2SenderSession.run()`（:630）真车验证过的顺序：

```
0x1D00 → 0x1D01 → 0x1D02      识别（清单 → AccessoryDeclaration）
0xAA00 → 0xAA01 → 0xAA02 → 0xAA03 → 0xAA05    MFi（跳过校验，自报成功）
[车机 5 个订阅帧 + 0x6800 StartHID] → 回 0x6801
0x5702 → 0x5703                热点凭据（旧代）
0x4300 → 0x4301                AirPlay 端点（新代）
0x4E0D + 0x4E0E                无线可用 + 传输标识（真实 MAC）
```

关键约束：

- 收到 `0x5703` **立刻入网并广播 ctrl 服务**；等 `0x4301` 之后再广播 = 双方互等死锁。
- `0x4301` 可能晚到（奥迪 MMI 0000 实测 2 分 35 秒）：`onLateEndpoint()`（:6445）热更新端点，
  否则车机等 15 秒无人连入就拆整条 RFCOMM。
- 控制会话在屏幕流建立后**再跑一遍**，但载体换成 `airplay/VirtualIap2Link` 的 Wi-Fi 事件通道。
  **方向不能对调**：出站写到事件通道上车机不读（Frida + Honda HFT 实测）。

按车选择路径的四个"记忆类"都在这一层和 L4，逐一列在
[HEADUNIT-DETECTION-RULES.md](HEADUNIT-DETECTION-RULES.md) 第 4 节。

## 5. L4 AirPlay 会话

```
TCP 7000（来自 0x4301）
  GET  /info            能力清单（audioFormats / features / model）
  POST /pair-setup      SRP-6a + ed25519（X-Apple-HKP: 2）
  POST /pair-verify     Curve25519 + HKDF → ControlKeys（X-Apple-HKP: 2, X-Apple-PD: 1）
  SETUP type=110        屏幕流
  RECORD                开流
  SETUP type=100/102    音频流（100 PCM / 102 AAC-LC）
```

- `airplay/AirPlayClient.kt`：pre-HomeKit 车机跳过配对走 `et=NONE` 明文（:276）；
  加密 SETUP 被拒后降级明文（:305）；`/info` 可能慢应答 3.3s，不算死链。
- `airplay/StreamOrderMemory.kt`：RECORD 优先 vs 音频优先，见车型专题。
- `airplay/AudioProfilePicker.kt` + `AudioProfileMemory.kt`：按 `/info` 的 `audioFormats`
  协商，不是按品牌猜。
- `airplay/IapTunnelCompat.kt:31`：`iAPChannel` 门控**只有明确否定才拒绝**——真 iPhone 在
  奥迪上成功会话的协商结果是 `iAPChannel FeatureKey = 0`，不能据此断定没参与。
- `airplay/TimingServer.kt` + `WallClockTimingOption.kt`：NTP 式对时；默认关的开关让 timesync
  应答 t2/t3 用墙钟 NTP64，修 DiPlay 0.2.22 把单调时长当绝对 NTP 导致的一放音乐就拆链。

## 6. L5 编排与看门狗

`SessionController` 是**进程级单例**，管线所有权/日志/计时都在它手里，Activity 只挂屏。

阶段预算（`util/ConnectBudget.kt`）：

| 阶段 | 预算 | 说明 |
|---|---|---|
| ENDPOINT 等 0x4301 | 5 min | 车机可能很晚才开窗口 |
| WIFI 加入热点 | 60 s | 实测同机型 15.73s |
| PAIRING | 120 s | 窗口内每 2s 重试 |
| SETUP | 30 s | 屏幕 + 音频两条流 |
| FIRST_FRAME | 20 s | 超时推一帧提示帧 |

看门狗：`WifiLinkWatchdog`（WiFi 被动断）、音频自愈（`audioSelfHealTick()`）、
`service/FreezeWatch` + `ProcFreeze`（进程冻结恢复）、`CarPlayUplinkHealth`（车机端 CarPlay
退出判定，连续两轮无 0x4301）、`ProtocolAudit`（按轮收协议异常）。

## 7. 症状 → 层 → 文件

| 症状 | 层 | 先看的代码/日志 |
|---|---|---|
| 车机侧不出现「已连接」 | L1 | `Iap2BluetoothClient` 的 SDP 闸门、音频配置守卫；日志 `BT-C:` / `BT-PROFILE:` |
| 出站一直失败但车机能连别人 | L1 | `awaitCarInitiated()` 是否触发；`BT-C: 目标 SDP 里没有 …caff` |
| 长时间停在「等车机连接信息」 | L2 | `_airplay._tcp` / `7000` 是否 `ECONNREFUSED`；日志 `NSD:` |
| 连上 10~12s 自动断开 | L3 | 控制会话是否只回空 ACK；`VirtualIap2Link` 出站通道方向 |
| 有链路没画面 | L4 | `/pair-verify` 结果、SETUP 返回码、`STREAM: 顺序 = …` |
| 有画面没声音 | L4/数据面 | `audioFormats` 协商结果、`type=100` 还是 `102` |
| 各层都对但不收敛 | L5 | `STAGE:` 汇总、`RETRY:`、换代作废记录 |

## 8. 不改代码先看这三个

1. `SessionController.startConnection()`（:3508）—— 编排顺序
2. `Iap2BluetoothClient.connectLoop()`（:377）—— 方向选择与退避
3. `Iap2SenderSession.run()`（:630）—— 协议序列与按车分派点

> 相关：[HEADUNIT-DETECTION-RULES.md](HEADUNIT-DETECTION-RULES.md)（车型判据与原因）、
> [PROTOCOL-MODULES.md](PROTOCOL-MODULES.md)（协议聚合层）、
> [auto-wake-channels.md](auto-wake-channels.md)（自动拉起通道）。
