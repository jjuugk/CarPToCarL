# CarPToCarL 版本流水（CHANGELOG）

> 逐版变更、现场证据与结论更正的完整记录在本文，按版本倒序。
> 项目是什么、怎么用、兼容性见 [`README.md`](README.md)；现行结论与排障决策见
> [`docs/current/PROJECT-GUIDE.md`](docs/current/PROJECT-GUIDE.md)；项目体检见
> [`docs/current/PROJECT-STATUS.md`](docs/current/PROJECT-STATUS.md)。
>
> **读法**：版本条目记录「当时改了什么、为什么改」，其中部分结论后来被推翻。
> 判断**当前代码行为**一律以 `docs/current/` 下的规范文档和源码为准；
> 历史排障证据在 [`docs/archive/`](docs/archive/README.md)，不要直接照抄旧条目。
>
> **号码规则（2026-12-22 收紧）**：版本号里**不出现数字 4**——任何一段含 `4` 一律跳过，
> 也就是说 `1.3.24` 不用、直接发 `1.3.25`（`1.4.0`、`4.0.0` 同样跳过）。
> 旧规则仅禁连续两个 `4`，现改为跳过所有含 `4` 的版本号。
> `app/build.gradle.kts` 里有一段 `require` 强制执行：撞号时构建立刻失败，
> 不会出现「发完版才发现号码犯忌」。

---

### 1.3.30 —— 2027-01-01（同步上游 AARE 协议核，扩展可连接车机）

- **AA 协议核全量对齐上游 `prototux/AARE` main（`9a82bb05`）**：`aap/` 协议核（不含 `host/` 接入层）22 个 Kotlin 文件与上游保持一致，并合入 28 个上游核单测；仅保留 `AapSession.kt` 的 Kotlin 2.0.21 编译器适配（4 处全限定 protobuf 引用改 import 短名，等价改写、不改协议行为）。本项目只在画面/声音/触摸/按键映射宿主接入层做适配，协议核行为不再本地定制。
- **上游带来的车机兼容扩展**：
  - `AapSession`：TLS 建立后仍接受明文 `ServiceDiscoveryResponse`（AA 1.5 / Sony XAV 一类），新增未知发现字段日志（配合 `UnknownFields.kt`），便于排查「车机不列服务」；
  - `MediaChannels`：新增 `checkAckStall()` / `giveUpOnAcks()`（ACK 窗口停滞时不再永久停等）、`startOnFocus`（先拿投影焦点再 START）、`assumeProjectedIfUnanswered()` 兜底与 `onVideoFocusMessage` 回调；
  - `WirelessBootstrap`：新增 `sessionConnected()` / `setupRestarted`，识别车机在 TCP 未就绪时重启 WPP 握手，并脱敏 MAC/SSID 日志；
  - `PinStore` / `ProtocolTrace`：新增 MAC、USB 序列号脱敏；另并入 `pcm/Pcm`、`pcm/PacedPcmQueue`、`wireless/SdpThrottle` 等上游新增文件。
- **宿主层适配（协议核零改动）**：`AapSessionHost` 透传上游 `VideoChannel.startOnFocus = true`，主屏视频先申请投影焦点、收到 PROJECTED 再 START（1 秒后 `assumeProjectedIfUnanswered()` 兜底），恢复与 1.3.29 一致的起步时序，规避奥迪 MIB3H 等车机在 START 早于 HMI 进入投影态时弹提示窗口；移除核内既有本地行为/诊断定制（`startAfterFocus`、`AcklessRecovery`、`awaitKeyFrame`、设备列表/UserSwitch 应答、TLS 与帧解析诊断元数据），同步清理 `start_after_focus` 实验开关及设置项，诊断改用上游 `report()` 与宿主帧计数。
- **画面行为边界**：取画、居中 1:1 摆位、重编码与 Annex-B 逐字节投递未变；START 时序与 ACK 停滞恢复改由上游语义驱动。1.3.31 曾尝试的 CBR 恒定码率因实测画面无改善已回滚，重编码配置与 1.3.29 一致。
- **本次发布验证**：JDK 17 / Gradle 8.10.2 下合规守卫、`testReleaseUnitTest`、`lintVitalRelease`、`assembleRelease` 与 `:aap:test`、`app:testDebugUnitTest` 均通过；`versionCode=10330`，签名 SHA-256 `8e5b727f…eef2bd` 与 1.3.29 一致，可直接覆盖升级。新增车型的实车回归仍待用户确认。

### 1.3.29 —— 2026-12-28（设备名真机化、蓝牙常连开关、奥迪 PPC 起步门控）

- **协议自报设备名改为手机蓝牙名**：`DeviceIdentity.deviceNameOr(context, override)` 统一取手机蓝牙名；`Iap2SenderSession` 的 `0x4E09`、`BtSession`、`VirtualIap2Link`、`AirPlayClient.buildSessionSetupBody()` 的 `name` 均改为真机名；保留 `model="iPhone14,2"` / `osName="iPhone OS"` 以维持 iAP2/AirPlay 画像；体检文案与协议对照文档同步。
- **新增「保持蓝牙连接」开关（默认关）**：参考 CarMode 策略，打开后 RECORD 成功不再发 `POST /command disableBluetooth`、不标记蓝牙交接；`BtHandoffDelayOption.delayMsOrNull()` 在常连时不再触发延迟断链。
- **常连开关打开时只断媒体音频**：`BtProfiles.disconnectMediaAudio()` 仅断 A2DP / LE Audio，保留 HFP 通话与 RFCOMM；建链前、配对后、`BT-GUARD`、RECORD 后补断均按此策略执行，避免常连模式手机仍被媒体音频抢占。
- **回退 1.3.27 全局响应方起步，改为奥迪 PPC 门控**：1.3.27 把两条真车蓝牙链路无条件切为响应方起步（问题 #29），本次回退为非 PPC 按原版主动起步、原版链路协商连续失败 ≥5 次才兜底切响应方；识别到奥迪 PPC（`hcp3_e3_1_2` / `TQ3C` / `exynosauto9` / `Audi_MMI_5247` / Harman Becker，取 `0x1D01` 或 `/info`）才直接响应方起步。新增 `AudiPpcSignature`、`Iap2ResponderGate` 与门控单测。
- **本次发布验证**：JDK 17 / Gradle 8.10.2 下合规守卫、`testReleaseUnitTest`（1384 项 0 失败）、`lintVitalRelease`、`assembleRelease` / `assembleDebug` 均通过；`versionCode=10329`，签名 SHA-256 `8e5b727f…eef2bd` 与 1.3.28 一致，可直接覆盖升级。release APK 3,563,979 字节，SHA-256 `ac282970…851b8`；debug APK 7,974,521 字节，SHA-256 `57a78d00…a8413`。PPC 门控与常连开关实车回归待确认。

### 1.3.28 —— 2026-12-28（体检与入网检查补齐定位权限检测，解释 SSID 快路径降级）

- **定位权限检测补齐**：实测「有定位权限能读真实 SSID → 3s 提前复用车机热点；没有 → 约 20s 慢路径」。Android 13+ 入网只要求 `NEARBY_WIFI_DEVICES`，不再要 `ACCESS_FINE_LOCATION`，导致读不到真实 SSID 时静默退到慢路径且界面无任何解释。
- **连接前体检（13 → 14 项）**：新增 `LOCATION_PERMISSION("「位置信息」权限", Severity.WARNING)`，与原有 `LOCATION_SERVICE` 共用 `canReadWifiSsid()` 判据，明确写出「读不到真实 SSID → 无法按 SSID 提前复用 → 慢路径约 15~20s」；不升级为 BLOCKING、不新增自家弹窗。
- **一键获取可补齐**：`PermissionRepair.missingPermissions()` 在 Android 13+ 一并申请 `ACCESS_FINE_LOCATION`，`Step.PERMISSIONS` 文案同步更新；`MainActivity.ensureBluetoothReady()` 与 `SessionController.joinCarWifiOnce()` 在连接前 / 入网前各打一行降级日志，不改入网决策。
- **遗留边界**：13+ 首次连接权限申请仍只含 `NEARBY_WIFI_DEVICES` 等必选权限，FINE_LOCATION 需通过体检页「一键获取」补；`refreshPreflight()` 仅按 BLOCKING 变红，WARNING 项视觉上仍是次要提示。
- **本次发布验证**：JDK 17 / Gradle 8.10.2 下 `testReleaseUnitTest`（1373 项 0 失败）、`lintVitalRelease`、`assembleRelease` 与合规守卫均通过；`versionCode=10328`，签名 SHA-256 `8e5b727f…eef2bd` 与 1.3.27 一致，可直接覆盖升级。APK 3,552,427 字节，SHA-256 `f6f15c3e…6107`。连接耗时与实车回归待确认。

### 1.3.27 —— 2026-12-28（蓝牙 iAP2 完整改响应方起步，修复换代奥迪 A5L 协商秒断）

- **蓝牙 iAP2 完整切响应方起步（issue #29）**：`Iap2LinkChannel` 新增 `responderStart` 参数，`Iap2BluetoothClient` / `Iap2BluetoothServer` 两条真车蓝牙链路均置 `true`——只发 `FF 55 02 00 EE 10` DETECT marker，等车机发 SYN 后回 SYN|ACK，不再主动发我方 SYN。此前换代奥迪 A5L（1.3.25 日志 `Audi_MMI_5247`）在 RFCOMM 建立后收到我方 `ctl=0x80` 纯 SYN 即 3~25ms 内 0 字节回包关闭；issue #29 中用户实测的 `engine.startResponder()` 一行改动此前只留在实验分支 `exp/iap2-responder-mode`，1.3.26 合并的是 LSP 版本分叉解析与默认关闭的 EAK/按序重组，未覆盖这一秒断形态。
- **单测**：新增 `Iap2LinkChannelResponderTest`，验证 responder 起步在车机 SYN 前只发 marker、收到车机 SYN 后回 `0xC0` SYN|ACK 并进入 NORMAL，同时验证默认发起方行为不变（供回环单测的 mock 配件端使用）。
- **风险提示**：全局响应方起步不再主动向等 SYN 的配件端发起协商，DiPlay/xcertplay 等「手机先发 SYN」形态需实车回归。
- **本次发布验证**：JDK 17 / Gradle 8.10.2 下 `testReleaseUnitTest`（1371 项 0 失败）、`lintVitalRelease`、`assembleRelease` 与合规守卫均通过；`versionCode=10327`，签名 SHA-256 `8e5b727f…eef2bd` 与 1.3.26 一致，可直接覆盖升级。APK 3,551,339 字节，SHA-256 `ecd1628e…579e6`。实车回归待确认。

### 1.3.26 —— 2026-12-25（车联自动拉起独立开关 + 蓝牙交接延迟 + iAP2 补齐）

- **车联自动拉起独立开关**：首页「车联画面源」卡片新增「自动拉起车联」开关（默认开），与「画面源接管」开关解耦。关闭后连接时不再自动拉起车联入口，但点击「拉起车联画面源」按钮仍可手动拉起；接管开关只决定是否启动本地 CarLife 守候，关闭自动拉起不影响常驻劫持。偏好存储升到 `car_link_launch_v2`，丢弃旧版与接管开关共用时写入的 false，升级后按默认开生效。
- **延迟关闭蓝牙（默认开，CarLife 稳定性测试开关）**：`BtHandoffDelayOption` / `BtHandoffDelayPolicy` 新增设置项「延迟关闭蓝牙 · CarLife 链接稳定性测试」。首帧 RECORD 200 后先看本会话 CarLife 送达帧数：>10 帧立刻按原版发 `disableBluetooth`，否则最多延迟 4 秒（100ms 轮询，超阈值提前放行，会话取消/换代即退出）。仅影响 CarLife 交接时序，可关回原版。
- **iAP2 OOB 蓝牙配对二次连接交换**：按 iAP2 定义补齐 `0x00B0~0x00B4` 五条消息的 TLV 编解码与方向；仅在 `0x1D01` 声明支持 `OOBBTPairing` 时触发，未声明车机逐字节不变。从 `0x1D01` 蓝牙传输组件（参17）按 componentId 反查车机 BT MAC；支持注入 `LinkKeyProvider`，root 设备只读提取 Bluedroid LinkKey，无真实 key 时发 `0x00B4` 体面中止、绝不发伪造 key；保活阶段迟到 OOB 帧回 `0x00B4` 收尾，失败不打断主 bring-up。
- **iAP2 链路补齐 SYN 版本分叉解析与可选按序重组/EAK**：支持 version≥2 的 LSP 扩展头与显式 sessionCount、会话项 `unrel` 标志、参数合法性夹取与 noAck 识别；新增默认关闭的 `strictReordering` 严格按序重组/主动 EAK 路径，默认行为保持原有可靠有序承载策略不变（已通车型默认报文逐字节不动）。
- **本次发布验证**：JDK 17 / Gradle 8.10.2 下 `assembleRelease`、`testReleaseUnitTest`（1369 项 0 失败）、`lintVitalRelease` 与合规守卫均通过；`versionCode=10326`，签名 SHA-256 `8e5b727f…eef2bd` 与 1.3.25 一致，可直接覆盖升级。APK 3,551,359 字节，SHA-256 `4e62f402…d48f7a56`。连接、音频、CarLife 交接与 OOB 配对仍待实车回归。

### 1.3.25 —— 2026-12-22（车联画面源自动拉起 + 热点入网误判修复）

- **首页「车联画面源」卡片**：识别系统车联入口（荣耀/三星/vivo 系统页、小米 CarWith、OPPO Car+）并校验 Activity 的 enabled/exported/权限，不退化成通用 launcher/chooser；提供手动拉起与本地 CarLife 劫持开关。
- **自动拉起判据改为「开始连接时有没有画面源」**：没有就拉起，有就不拉。已接管判据为 7240 连上引擎且实测帧率 >10fps（1 秒滚动窗口，>2s 无帧归 0），只连上但低帧率（欢迎页/心跳帧）仍允许拉起恢复；每轮只拉一次，提交 intent 前二次复核，避免重开系统车联页重启引擎切断活链路。去掉了旧「近 2 分钟成功投屏」窗口与两类入口区分（窗口一过会变成没画面却不拉引擎）。
- **第二屏出画与开关整体屏蔽**：`DisplayPrefs.CLUSTER_VIDEO_DISABLED=true` 总闸，`clusterVideo()` 恒 false、设置页整行隐藏，会话层不再 SETUP type=111 / 建仪表发送端 / 推第二屏帧；AirPlay SETUP 的 `altScreen` 能力声明与主屏链路不动（已通车型逐字节保护），恢复时改回总闸常量与布局可见性即可。协议层另补 `showUI`/`stopUI` 与地图 URL 解析、iAP2 HUD 三项机制与转向码切 Apple 规范。
- **热点入网误判修复**：读不到 SSID 时不再一律判「没有任何 WiFi 网络」，新增按本轮 `0x4301` 网关同 /24 认领兜底（`ADOPT_BY_SUBNET` → `AdoptNow`，只补一次绑定，不发 specifier / 不 release 已有关联），掐断「连着→误判没连→拆掉→重入网超时」循环；新增车机热点凭据预热，命中校验改查真实网络状态而非只比缓存 SSID 字符串。纯逻辑单测覆盖 /24 认领、不同段、无网关不猜、SSID 明确时不覆盖。
- **号码规则收紧**：由「禁连续两个 4」改为「跳过所有含数字 4 的版本号」，`1.3.24` 跳过发 `1.3.25`；`app/build.gradle.kts` 的 `require` 与项目文档同步更新。
- **本次发布验证**：JDK 17 / Gradle 8.10.2 下 `assembleRelease`、`testReleaseUnitTest`（1350 项 0 失败）、`lintVitalRelease` 与合规守卫均通过；`versionCode=10325`，签名 SHA-256 `8e5b727f…eef2bd` 与 1.3.22 一致，可直接覆盖升级。连接、音频、第二屏与实车热点仍待实车回归。

### 1.3.23 —— 2026-12-19（第 2 屏投仪表改为默认关闭开关）

- 今天早上的仪表屏投屏（CarPlay Alt Screen，type=111）改为**默认关闭**的显式开关：设置页「显示 → 投屏到仪表 / 第 2 屏」，下次连接起效。
- 两道门缺一不可：用户开关 **AND** 车机 SETUP 声明 `altScreen` 且 `/info displays[]` 给出第二块带 uuid 的屏。车机不支持时开开关也不会投，日志写明原因；主屏链路不受影响。
- 会话层在选屏、SETUP type=111、VideoConfig 画布和发送器工厂四处统一用同一判据，避免「开关关了却残留重建副屏流」。
- 本版只打 debug 验证包（`CarPToCarL-1.3.23-debug.apk`）：`:app:testDebugUnitTest` 全量与合规守卫通过，第二屏真车出画仍待实车确认。

### 1.3.22 —— 2026-12-18（CarLife 本地劫持回环自查与反编译对照）

- **98311 待决逃生补版本门**：1.3.21 新增的 pending 超时逃生只判断 98386 的经验信号，没检查版本协商是否完成。视频口在 `MD_VERSION_MATCH` 之前重连并压 pending 时，等满 2s 会把 98311 抢在版本匹配前发出。逃生判定加入 `versionMatched`，并在放行后复检门禁；补单测钉住「版本未匹配等再久也不逃生」。
- **反编译对照 CarLife+ 8.8.5 引擎**：音频 12B 头与媒体/TTS 包类型、媒体初始化/触控/视频编码参数/设备信息的 protobuf 字段号、`MEDIA_SAMPLE_RATE=1 → 48k`、featureConfig 的 KEY_*，都与本地回环实现一致。
- **两处描述更正**：`65570` 官方名是 `MSG_CMD_MIC_RECORD_WAKEUP_START`，不是 98386 的线上 ACK；引擎收到 98386 后只在内部派发 1007/1008，不回确认报文。代码保留「经验信号 + 2s 超时逃生」行为，仅更正注释与日志。当前文档里的触控消息 ID 更正为 0x68001 复合 / 0x68002 DOWN / 0x68003 UP / 0x68004 MOVE / 0x68008 硬键；代码常量本来就是对的。历史 MGU-81 注释澄清为「手机侧引擎」，不是车机里的引擎。
- **本次发布验证**：JDK 17 / Gradle 8.10.2 下 `assembleRelease`、`testReleaseUnitTest`、`lintVitalRelease` 与合规守卫均通过（测试结果见发版日志）。仅涉及本地回环协议的判定与文案，未改坐标映射/手势逻辑；连接、音频与重连仍需实车回归。

### 1.3.21 —— 2026-12-18（连接时序与 CarLife 编码死锁修复）

- **CarLife 引擎不出帧死锁修复**：`restartEncoding()` 重建编码器时只等 600ms 就下发 98311，常早于 98386 特征配置 ACK（实测 550~750ms），导致 98311 被有序初始化门禁压成 pending、只等那条不会来的 ACK 触发 flush；无帧看门狗重发只会再压一次 pending，形成「握手全过、socket 在、但 98311 永不出」的稳态死锁。改为显式等 ACK（最多 2s）+ 超时逃生 + `force` 绕开 5s 去重窗，并给所有 pending 入口统一超时逃生、新会话复位 pending 三态；新增单测钉住行为。
- **音频优先下跳过控制会话白等**：`AUDIO_FIRST` 且手机不占音频时，主音频已在车机则不再空等 6s 控制会话。
- **iAP2 能力识别**：`0x1D01` 参24=false 时同链路重问一次（仅真机上下文），提升封面协议能力识别率。
- **首帧预算放宽**：20s → 45s，避免慢车机被误报无画面。
- **Wi-Fi 入网时序**：等待期提前接管已就绪热点，规避 `onAvailable` 迟到 20s。
- **本地工程卫生**：`ANDROID-DEV-ENV.md` 与本地签名配置加入 `.gitignore`（仅本地留存，不入库）。
- **本次发布验证**：JDK 17 / Gradle 8.10.2 下 `assembleRelease`、`testReleaseUnitTest`（1297 项，0 失败）、`lintVitalRelease` 与合规守卫均通过；APK 版本码 `10321`，签名证书与 1.3.18 相同，可覆盖升级。连接、音频与重连仍需实车回归。
- **未推送→已推送**：本版为本地累积提交首次发版。

---

### 1.3.18 —— 2026-12-16（CarPlay 协议目录拆分与共享路由整理）

- **CarPlay 实现独立归入 `carplay/`**：会话总管、iAP2、AirPlay、蓝牙建链、Wi-Fi 发现与媒体发送按协议归组；`carlife/` 保留 CarLife+ 投影源，Android Auto 适配器留在 `aap/`，AAP 协议核继续使用独立 `:aap` 模块。
- **统一连接和数据面接线**：首页连接 / 取消 / 断开经 `ConnectionRouter`；CarLife+ 源经 `SourceRouter`、`LinkRouter` 和 `VideoSink` / `AudioSink` 接入当前投影协议。两路协议共用源与路由，不共享会话实现。
- **兼容性修复**：补充 Android 12 上 MIUI 14 蓝牙服务仍检查的 `BLUETOOTH` / `BLUETOOTH_ADMIN` normal 权限，避免 SDP 调用因缺权限崩溃（吸收 [PR #74](https://github.com/jjuugk/CarPToCarL/pull/74) 的修复；该 PR 在发版前关闭，改动已包含于本地发布线）。
- **音频与设置修正**：恢复 CarLife 跟随采样率时的正确选档；隐藏设置项默认关闭，避免未主动启用的实验选项影响新用户。
- **相关 PR**：[PR #67](https://github.com/jjuugk/CarPToCarL/pull/67) 的资源状态机清理借用栈修复及回归测试随目录迁移保留；[PR #74](https://github.com/jjuugk/CarPToCarL/pull/74) 的 Android 12 权限修复合入本地发布线。结构重组本身由本地提交完成。
- **本次发布验证**：项目 JDK 17 / Gradle 8.10.2 下 `:app:assembleRelease` 与 `:app:testReleaseUnitTest` 通过（1296 项，0 失败），`lintVitalRelease` 与合规守卫通过。APK 版本码 `10318`，大小 3,512,839 字节；签名证书与 1.3.17 相同，可覆盖升级。
- **验证边界**：结构重组时另已通过 1295 个 app 单测、24 个 AAP 测试及 Debug 编译；连接、音频和重连仍需实车回归，不代表新增车型验证。

---

### 1.3.17 —— 2026-12-11（修 1.3.16 首句 TTS 被吞：刚连上不导航 = 通道从未 START）

- 现场前提：正常连接后不会立刻导航，因此**开场没有 TTS 是常态**，`startOnRecord=false` 下 GUIDANCE 不会 START——这正是 1.3.16 想要的（无播报时零报文、旋钮留在媒体组）。
- 漏洞：1.3.16 只在 `idleStopped`（静默 STOP 过）时才 `startPlayback()`。可通道**从未 START** 时 `started == false`，`AudioChannel.sendPcm`（`if (!started) return false`）会把整段 PCM 丢掉 → **第一句播报完全静音**，且看门狗要等 4s 静默才把 `idleStopped` 置真，如果首句很长则整句都丢。
- 改法：`feedPcm` 改为「通道没开就开」（`!target.channel.started → startPlayback()`，幂等），区分日志「首句播报 → START」/「有新播报 → START」；通道还没 READY 导致丢弃时只报一次 `通道未就绪（车机还没 READY），这段播报先丢`。
- 追加：整块全 0 的 16bit PCM 视为**数字静音**，只丢不上抛（`reason=silent`）。CarLife 若在播报间隙用零填充保活，GUIDANCE 就不会一直停在 STARTED、旋钮也就不会被钉回导航组。仅 `idleStopMs > 0` 的播报实例生效，媒体实例零影响。
- 版本 1.3.16 → 1.3.17（10317）。仅本地提交，未推送。

---

### 1.3.16 —— 2026-12-11（AA 播报流按需 START/STOP：音量旋钮交回媒体；首页声音标签修真）

- 现场（`CarPToCarL-log-20261211-150800.txt`，1.3.15）：首页「车机侧声音」显示关闭，方向盘/旋钮调音量落在**导航音量**组。
- **首页标签**：`MainActivity.updateAudioTag` 原来只读 `SessionController.audioSender?.isRunning`——那是 AirPlay/CarPlay 的发送器，AA 会话里根本不会创建，所以 AA 下永远显示「关闭」+ 音量关闭图标。改为 AA 读 `AapLinkManager.audioAudible`（媒体/播报任一路在推且未被焦点暂停），CarPlay 路径不变。
- **音量落导航组**：日志里每场会话开头各一条 `tx audio:AUDIO_STREAM_GUIDANCE START`，全程**没有一条 GUIDANCE STOP**；播报 PCM 只在播报时才有（`sent=1 written=0`，之后静默 2 分钟仍 `started=true`），还有一条 132 秒未写出的 DATA（`ackAgeMs=132061`）。车机音量旋钮绑哪一组只看「哪路 AA 流在用」，GUIDANCE 常开就等于把旋钮钉在导航组（与 Google AA 社区「旋钮卡在导航音量不回媒体」同款症状）。
- 改法：`AapAudioSink` 增加 `idleStopMs` / `startOnRecord`；播报实例「有 PCM 才 START，静默 4s 就 STOP，下次播报再 START」，媒体实例保持常开、零新增报文。新增默认开的 `AaGuidanceIdleStopOption`（`AapAudioSink` 构造时读，下次连接生效），关掉即回到改动前逐字节行为。
- 新增日志：`AA PCM GUIDANCE 静默超 4000ms → STOP（播报结束；车机音量旋钮应回到媒体组）`、`AA PCM GUIDANCE 有新播报 → START`。
- 版本 1.3.15 → 1.3.16（10316）。仅本地提交，未推送。

---

### 1.3.15 —— 2026-12-11（正式版打包：AA 方控语音/音频焦点与 48k 直通）

- 基于 1.3.14 之后的两个本地提交（`5e9990a`、`eac71ef`）打包，版本号升到 `1.3.15`（versionCode 10315）。
- **方控语音与音频恢复**：`AapKeyMapper` 将车机上报的 `KEYCODE_SEARCH(84)` 兜底映射为语音键，修复奥迪 MIB3H 上方控语音/暂停键无响应；AA 侧引入独立 `VoiceKeyRouter`（800ms `0x10066` 兜底 + 60s VR_STOP 租约 + 松手后重建音频），不改动 CarPlay 的语音状态机。
- **音频焦点自救**：车机把焦点置为 `GAIN_TRANSIENT_GUIDANCE_ONLY(7)` 时主动重新申请 `AUDIO_FOCUS_GAIN`，新增默认开的「音频焦点锁死自救」开关（AA 设置页，即时生效）；`restartAudioNow` 分流到 AA 会话，修复「没有在线 CarPlay 会话」导致手动重启音频被拒。
- **AA 48k 直通**：新增 AA 专属、默认开的 48k 申请开关（`aa_force_48k`），共用下发点仅在 `LinkRouter.current==AA && 开关` 时置 `mediaSampleRate=1`；CarPlay 报文逐字节不变。首页在 AA 下显示实际声明的 `AA通道48k/44.1k`。
- 验证：JDK 17 下 `:app:assembleRelease`、合规守卫、APK 版本/签名核验通过；本包未配置正式 keystore，沿用与历史 release 包一致的 debug 签名（与历史 release 包同一证书，可覆盖安装）。
- 待实车：方控 `84/231` 短按与长按的 VR_START / `0x10066` / 焦点恢复日志；48k 日志 `MEDIA_SAMPLE_RATE=1` 与首页通道率；上述行为以车机实测为准，不以日志 ACK 代替验收。

### 1.3.14 —— 2026-12-11（修 CarLife 重连后不再出画面）

- 现场：1.3.13 首次连接正常（transcode、accepted 一直涨），13:34 引擎重连后 `AA source restart` 有、解码器也重建，
  但此后既无 `AA video flow` 也无 `AA output parameters`，CarLife 侧仍在出帧（45–60fps）——画面停在上一次会话。
- 根因：转码路径的编码器实例不重启，MediaCodec 只在 `start()` 后发一次 CSD，且 `prepend-sps-pps-to-idr-frames=0`
  使 IDR 不带 SPS/PPS；而 `onSourceRestart` 把 `sentConfig` 清空、`outputGate` 换成空门控、bridge 置
  `configSeeded=false`。于是 `deliver()` 每帧判 `waiting-parameters` 直接返回，bridge 永远等不到 config → 死锁零帧。
- 修复：`onSourceRestart` 在摆位重编码路径下复用已发送过的 CSD，重新 seed `outputGate` 与 bridge，
  并向编码器要一帧 IDR（`pipeline.requestKeyFrame()`）；直通路径保持原行为（CarLife 的 IDR 自带 SPS 可自愈）。
- 新增日志：`AA source restart: 复用编码器 CSD … 补种，等下一帧 IDR`。

### 1.3.13 —— 2026-12-11（恢复「有效区摆位」管线，修 AA 黑屏）

- 现场问题：1.3.12 删掉摆位管线后，车机声明边距（奥迪 1920×1080 减 508×426）时，CarLife 按 1412×654 编码，
  而 AA 声明的画布仍是 1920×1080 → 直通尺寸门控把每一帧判 `source-size-mismatch`，整场黑屏；彩条自产 1920×1080 正常。
- 恢复「解码 → GL 摆进整帧中心矩形 → 重编码 1920×1080」这条路径：`AaCodecPipeline` 增加 `content` 矩形参数，
  先清黑整帧再按有效区视口绘制；`AapVideoSink` 在 `placement != null` 时走重编码，否则保持零转码直通。
- 触发条件收敛：只有「有效区确实小于整帧」（车机声明边距且「按有效区申请」开启）才摆位；边距为 0 的车型与关掉开关的情况
  仍走直通，逐字节不变。
- 日志新增 `layout=inset content=x,y+WxH` 与 `管线=摆位 … → 重编 1920×1080`，直通则打 `管线=直通`。
- 1.3.11 的「AA 有线会话不再被判空闲而自杀重启」四条修复（`SessionController.isStreaming` AA 分支、
  `CarAclDisconnectReceiver.aaLinkAlive`、`CarIdleGuard` AA 分流、`AapUsbDetachReceiver`）保持不变，一并包含在本版。

### 1.3.6 —— 2026-12-10（本地 Release 安装包）

- 版本号升级至 `1.3.6`（`versionCode=10306`），基于当前工作区生成 Release APK，包含下列尚未在线发布的变更；未创建线上 Release。
- AA 视频相关改动仍待实车回归，验证范围以各条目说明为准。

### 未发布 —— 2026-12-10（AA 视频启动、测试画面与可选硬件转码）

- AA 接源跳过旧 GOP 回放，实际 SPS 尺寸匹配协商档位、收到真实 IDR 后才放行；参数集变化重新等待 IDR。CarPlay 继续使用原默认缓存回放路径。
- AA 按完整 Annex-B NAL 列表识别 IDR，兼容三/四字节起始码及 AUD/SEI 前置；不把独立 SPS 当关键帧。桥接返回实际入队结果。
- 修复 AA 关键帧请求空操作：直通时使用限频的 CarLife 编码器重建兜底，转码/测试画面直接请求编码器 IDR；尺寸恢复每会话最多尝试两次。
- AA 设置新增默认关闭、下次连接生效的「硬件转码」「显示测试画面」「保存视频诊断样本」。转码使用硬件 H.264 解码 → GL 缩放 → Baseline、零 B 帧编码；失败记录原因，不静默切换软件转码。测试画面优先于转码设置。
- 记录真实 SPS Profile/Level、coded/visible 尺寸、NAL 与 B 片诊断；开启采样时将 source/output 每路最多 8 MiB 写入下载目录，并对直通首 IDR 执行限时真实解码探针。样本包含当前画面。
- 视频使用 elapsedRealtime 媒体时基，同一 AA 会话内源重建不重置 PTS。
- 固件提示页机制、验证范围与操作步骤见 [AA 视频排障](docs/archive/aa-check-device-video-20261210.md)。未完成实车回归，不将模拟器通过或 ACK 当作车机出画。

### 未发布 —— 2026-12-10（AA 流控恢复、音视频诊断与帧数显示）

- AA 首页显示 CarLife 源帧数、源帧率和实际 DATA 写出帧率；按实际刷新间隔计算，重连重置采样基线。
- 视频 ACK 窗口满且超时无 ACK 时恢复发送，收到有效 ACK 后回归窗口节奏；增加在途窗口、ACK 年龄、写队列及源供帧突发诊断。
- AA 音频不再因绑定另一音频通道而反复清零时钟；采样时间保留丢弃块与长静默间隔，清 PCM 不倒退 PTS。记录媒体/播报输入量、发送量、丢弃原因、输入间隔与欠载状态。
- 修正 AA 模式下仍按 AirPlay sender 误报音频丢弃及清缓冲的问题；CarPlay 分支保持原逻辑。
- TLS 解密失败附加 AAP 帧长度、已接受记录数、GCM 显式 nonce 差值与 USB 接收状态；仍立即结束失败会话，不跳过认证错误。诊断不记录密钥或媒体内容。
- 证书提取失败时显示保留的现有证书状态；DHU 连续运行和实车回归仍待完成，不将链路 ACK 当作出画验收。
- 验证：JDK 17，`:aap:test` 15 项、`:app:testDebugUnitTest` 1275 项全部通过，Debug APK 已生成；`lintDebug` 保留原有 2 个错误，与改前报告对比新增错误 `new=0`；合规守卫通过。

### 未发布 —— 2026-12-08（AA 播放器封面、设置与证书更新）

- AA 复用 CarPlay 已有的系统媒体会话封面获取结果（播放器 Bitmap、本地 URI 或网络图片由共用媒体层获取）；与 CarLife 当前曲目匹配时优先采用，CarLife 封面字节保留兜底，避免两路播放器串图。
- CarLife 图片字节不重编码；播放器 Bitmap 在后台编码为 JPEG 并按源图实例缓存。完整元数据去重包含图片，支持歌名不变时封面晚到、替换及清除；断开后旧编码结果不能跨会话发送。
- 核查 AA 仪表导航：CarLife / 高德数据源已接 `NavigationStatusService`，包含转向、路名、距离及结束清除，兼容 1.6+ 与旧版报文；独立仪表视频推流及图片型仪表自定义转向图未实现。
- 设置页随所选连接协议切换：CarPlay 保留原设置，AA 展示仪表导航开关、高德数据源与自检、证书更新。AA 指引开关实际控制导航通道，关闭立即清除当前指引，默认保持原有开启行为。
- 首页「兼容只认苹果设备的车机」移至 CarPlay 设置，默认开启并保留已保存的用户选择；删除「触发后不弹出界面」开关及自动退后台行为，靠近车机触发后正常显示连接界面。
- 新增手动下载 AA 证书：校验固定 Google CA、签名、有效期和私钥匹配，展示新旧有效期与指纹后由用户确认替换；新证书有效期须更长，原子保存后供下次连接使用。取消、校验或下载失败保留原证书；本轮不接入定时自动更新。
- 已通过封面缓存与导航映射单测、Debug 编译及 `lintVitalRelease`；新增封面的车机显示尚未实测。本轮不改 CarPlay 报文和封面发送行为。

### 1.3.5 —— 2026-12-03（DiPlay 放音乐拆链：timesync 时钟域实验开关，正式版）

**一、新增「对时应答用绝对时间」开关（默认关）**

- 现场：DiPlay 0.2.22 上连接、出画都正常，一播放音乐就在 RECORD 后 0.2～1 秒收到
  `RTSP/1.0 500 Internal Server Error`，随后控制/事件/视频/音频链路全断；换
  `t100/compatibility`、`t100/default`、`t100/media` 三种音频档位都一样，与编码无关。
- 根因：DiPlay 的 `NtpClock` 把 timesync 应答的 t2/t3 解释为**绝对 NTP64（1900 纪元）**，
  我们原先填的是 `System.nanoTime()` 打包的开机单调时长，导致它算出约 -125 年的 offset。
  视频阶段 `/feedback` 因无音频流直接返回空，包体不含时间戳，所以一直是 200；音频起来后
  第一次把 `syncedNtp()` 编进 plist，编码器拒绝负数/越界整数并抛异常，接收端统一回 500，
  我方收到非 200 主动关控制通道，表现为「一放音乐就断」。
- 修复形态：`TimingServer.buildResponse` 新增 `wallClock` / `wallClockMillis` 入参，
  打开时 t2/t3 改用 `System.currentTimeMillis()` 换算的墙钟 NTP64（与真实 iPhone 一致），
  关闭时**逐字节保持旧行为**。偏好键 `wall_clock_timing_v1`，设置页「对时应答用绝对时间」，
  默认关、下次连接生效；启动时载入并打 `TIMING:` 日志便于现场判读。
- 因为涉及全部接收端共用的对时逻辑，已通车型（奥迪 / 宝马 / 别克 Cinemo）未回归前
  **不默认开启、不按品牌自动切换**，由用户按车型自行打开验证。
- 单测新增 2 项（墙钟 0ms/500ms 的 NTP64 字节、开关两态 t2/t3），全量 1195 项通过。

### 1.3.4 —— 2026-12-02（自动唤醒分级：伴生优先、ACL 兜底，正式版）

**一、ACL 广播降级为兜底通道，消除与系统伴生设备的双拉风险**

- 原实现两条路（系统伴生 presence 主通道 / ACL 广播）虽收口同一入口并有 90 秒节流，
  但 ACL 无条件触发且通常比伴生回调更早到达，实际是 ACL 抢跑、伴生形同虚设；
  入口未同步，判定与占坑非原子，并发时可能各拉一次界面。
- 修复：
  - `CarApproachWake.onCarAppeared` 加 `@Synchronized`，判定 + `markTriggered` 占坑原子化；
  - ACL 入口仅在**伴生已关联**时延迟 1.5 秒让位（`goAsync` + 后台线程 + `pending.finish()`），
    让伴生 presence 先占节流窗口；伴生未关联时**不延迟、立即触发**（没有主通道可让，不白等）；
  - 伴生关联了但回调丢失时，ACL 延迟后照常兜底拉起。THROTTLED 分支补日志便于观察让位。
- 收摊仍由常驻的 `ACL_DISCONNECTED` 接收器负责，不受影响。
- 单测补 2 项（ACL 让位被节流、延迟常量合理范围），全量 1193 项通过。

### 1.3.3 —— 2026-12-02（旋钮方向键映射 + debug 也 R8 裁剪，正式版）

**一、旋钮旋转改为 CarLife 方向键、默认开启**

- 旋钮不再走 6/7（`Selector_Next/Previous`，实测因引擎焦点门未开一直不生效），
  改为按 PDF 表 10.6-1 的焦点移动键：**左旋→`Move_Left(0x15)`、右旋→`Move_Right(0x16)`**，
  按下 `OK(0x14)`、返回 `Back(0x0E)` 不变。
- 删除原「旋钮方向反转」开关，旋钮硬键模式本身改为**默认开启**（原先默认关、走触摸翻译）。
- 实车初测确认映射已生效：`EVENT: 旋钮 steps=±1 → 硬键 0x15/0x16 ×1` 正常入队。
  **引擎是否响应方向键仍取决于焦点门**（日志 `音乐=1 才有焦点处理旋钮`），需在播放态下验证。

**二、debug 包也沿用 release 的 R8 裁剪规则**

- debug 块开启 `isMinifyEnabled` / `isShrinkResources` + `proguard-rules.pro`（只裁剪不混淆），
  包体从 15MB 降到约 3.7MB。保留 debuggable 与独立共存包名，不影响安装与调试。

### 1.3.2 —— 2026-12-02（安装包瘦身 + 帧率/按键协议对齐，正式版）

**一、安装包大幅瘦身（13.9 MB → 约 2 MB）**

- release 首次开启 R8 代码/资源裁剪，只裁剪不混淆（`-dontobfuscate`），保留类名以避开
  反射/JNI 排障风险；打包排除 BC 依赖里用不到的 picnic/X509 `.properties`。
- dex 11.56 MB → 1.65 MB。1191 项单测、lintVital、合规守卫全过。
- **注意**：debug 包仍是未裁剪的共存包，体积更大，属正常。

**二、帧率：默认申请 30（实车证伪 60）**

- 官方 carlifeLIB 源码证实车机端 `cmdVideoEncoderFrameRateChange`（0x0001800C）发 60
  无任何校验（直接 `set_framerate(u32)`），但实车发 98316 fps=60 后手机既不回 65549、
  也不提速，帧率照旧——3~30 上限是手机 APP 侧限制。
- 因此默认申请值由 60 改为 **30**（PDF 7.2 的协议上限）。**帧率实际由手机端决定，
  车机申请值只是参数**：荣耀机型在「荣耀车联 → 设置 → 投屏显示设置 → 帧率」里改。
- 修改手机帧率后，分辨率是否仍吃车机申请值取决于手机端实现；若不吃，需自行在手机端设置。

**三、CarLife 硬键按 PDF 表 10.6-1 全部对齐**

- `CarLifeProtocol.HardKey` 补齐全部 **42 个有效 keycode**（49 个减去 7 个废弃项），
  按官方名称与场景注释（系统跳转 / 焦点移动 / 电话数字键盘等）。
- **按键定义已全在代码内，但目前无 CarPlay 按键映射，待后续迭代**：
  车机物理键到 CarLife keycode 的实际下发仍按现有白名单（仅播放/暂停类 + 旋钮/语音），
  新增的 32 个常量只作协议对照，不接路由（避免重蹈切歌塞硬键通道导致方控失灵的覆辙）。

### 1.3.1 —— 2026-12-02（CarLife 首次连接自适应车机分辨率，正式版）

**一、CarLife 首次连接即自适应车机分辨率——但仅在 CarPlay 先连上的情况下**

- 现象与边界：CarLife+ 的端口一开我们就得握手，此时**还没连上车机**，AirPlay `/info`
  里才有车机的真实画布，往往晚 10~20 秒。所以首轮 `98311` 过去只能报默认 1280×720，
  等知道画布已经晚了——引擎只在**建编码器之前**认 98311 的宽高，事后补发只回显不重建。
- 本版让首次连接就能对齐：**CarPlay 先连上 → `/info` 拿到车机画布 → 落盘 CarCanvasMemory
  → CarLife 握手时用缓存的画布发首条 98311**；本次连接中 `/info` 画布到达时还会强制走一次
  98386+98311 完整重建（`force=true`），让当前这轮也按画布编码。
- **前提不可省略**：必须是**车机侧 CarPlay 先连上**（`/info` 拿到 `displayFromCar=true` 的
  真实画布）。若 CarPlay 没连上、`/info` 无 displays，只能按手机横屏兜底画布，
  那不是车机分辨率，也不会落盘——下轮仍按默认档。**首次连一台新车**若 CarLife 抢在
  CarPlay 之前握手，仍会走默认值；同一台车第二次起就能按缓存自适应。
- 对账判据（日志）：`[实机测试] 重推 98386` → `98386 已确认` → `force 发 98311 WxH`
  → `手机确认编码参数 WxH` → `[实机测试] SPS 实际编码 WxH`。最后一行 SPS 是真相。

**二、CarLife 协议握手四项升级（参考 3.2 协议）**

- **协议版本阶梯** 3.2 → 3.0 → 2.0 → 1.0：首选 3.2 拿到手机端「新车机版本」分支
  （手机端据此**自己**算 `res_accuracy=true` 上报车联宿主，高精度分辨率直通 + 宽屏适配），
  但**不触发 4.0 的强制 SDK 鉴权**（`major==3&&minor==2` 只置 `NewVehicleVersion`，
  不置 `VehicleSDK`），`CONTENT_ENCRYPTION=0` 明文路径照走、零额外耗电。
  某台手机不认 3.2 就逐级降级。**注意：`res_accuracy` 不是车机端字段，我们从不发送它**，
  只能通过版本 3.2 + 98386 直通间接满足手机端的判据。
- **HU_INFO(98307) 补字段** 13/14/19/20/21/23（manufacturer/model/release/sdk/sdkInt/btaddress），
  供手机端做品牌适配与认证记录；只补官方 proto 明确定义的字段，不臆造字段号。
- **优雅 TCP FIN + 两级重协商**：关闭通道先 `shutdownOutput()` 发 FIN 让引擎干净清编码器
  状态，不再 RST；仅当**二次 98311** 被快速弹回旧尺寸时才做一次仅 CarLife 侧的干净重连
  （不断 CarPlay），带 `renegotiateTried` + `closeGuard` 双保险防死循环/防误触发。
- **60fps 防误降**：不再无条件申请 60（手机端 98316 入口实际只收 3~30，60 直接被丢）。
  先等 5s 实测窗口：手机已给 30/60 档就什么都不发（绝不把厂商车联踹回 30），确认卡死
  20 档才申请 30。
- 说明：截图里另两项（CarlifeScreenUtil 16:9 锁 / Recorder 1280 封顶）是**手机端 APK
  内部类**，车机端只能通过 98311 宽高比间接影响；本项目车机画布 1546×720=2.147 < 2.3，
  不强改申请值（会让码流≠画布、拉伸/黑边），故未做。

- 单测 **1191 项通过**；发布前自审修复 6 个问题（臆测字段 24、needAdapterScreen 退化、
  重连判据过宽、双重 stop 竞态等）。**未实车回归**，判据见上一节日志对账。

### 1.3.0 —— 2026-12-01（通话后音频不恢复的**根因**修复，正式版）

**一、1.2.99 没修到根子上，这次补上判据本身**

- 现场证据（AUDI 5810 / DELPHI，用户 10:37 导出的 1.2.99 日志）：
  ```
  [10:36:14.527] APPSTATE: 通话开始 → 报 PhoneCall=true
  [10:36:14.661] modesChanged ... appStates=2:1,3:0,1:0 接受=true
  [10:36:18.709] AUDIO: 音频模式 IN_CALL → NORMAL     ← 整份日志只有这一行
  ```
  此后**再没有任何 `APPSTATE` / `modesChanged`**。同期送帧电平 91%~100%、feedback
  `sampleTime` 正常推进、连点五次「重启音频」都成功重建了 RTP 流——数据面完全正常，
  车里就是没声音。车机一直以为还在通话中，把媒体输出压着。
- 根因：`startCallWatcher` 拿 `inCall == audioInCallMode` 当短路条件，而 `audioInCallMode`
  是「通话音频档**有没有切成功**」。这台车机声明了 telephony 档但格式位对不上
  （`0x30000050`），`switchAudioScene` 必然失败 → `audioInCallMode` 恒为 `false`；
  挂断时 `inCall` 也是 `false`，两者相等直接 `continue`，「通话结束」整块
  （含 `appStateReporter.onCallActive(false)`）**从未执行过一次**。
  「重启音频」只换 RTP 流、不动 appState，所以怎么点都救不回来。
- 改动：
  - 看门狗单独记 `reportedCall`（**已经报给车机**的通话态），分支判据改用它，
    与「音频档切没切上」彻底解耦。
  - 挂断时**无条件**先发 `PhoneCall=false`，再 `refreshVolume` / `resyncAnchor` / 解门禁。
  - 未切过通话档时不再 `scheduleAudioRebuild()`：车机端从没为通话释放过音频输出设备，
    重建只是白丢 2.5 秒声音。
  - 看门狗线程退出时若仍在「上报通话中」则补一次撤销，避免下一轮会话被当成通话。
  - `VirtualIap2Link.pushCallState` 补 `refreshHostSnapshots()`：原来直接读上一轮快照，
    挂断后推的可能还是「通话中」。
  - 启动时打一行「通话看门狗已启动（起始 mode=…，通话=是/否）」便于现场核对。
- 单测 **1181 项通过**；默认报文**逐字节不变**，只多一条 `phoneCall=false` 的 `modesChanged`。
- **未实车回归**。判据：下次通话结束后，下面三行应同时出现，之后音乐自动恢复——
  ```
  AUDIO: 通话结束——撤销 PhoneCall、重新核对车机音量并补同步包
  APPSTATE: 通话结束 → 报 PhoneCall=false（发 modesChanged）
  modesChanged … appStates=2:0 … 接受=true
  ```

### 1.2.99 —— 2026-12-01（通话后音频恢复 + 导航箭头卡住，正式版）

**一、修「打完电话音频无法恢复，按了重启也不行」**

- 现象：通话结束回到车上，画面正常、RTP 也在送，车机一点声音都没有；点「重启音频」也没用。
- 根因在 `CarLifeAudioSink` 的**车机侧暂停门禁**：它一进 `pauseIndefinite` 就无限期丢弃 PCM，
  能解除它的只有两条路——车机发 `transferType=4`（借用结束），或播放意图收到
  `UNBORROWED_TO_PHONE`。通话场景**两条都走不到**：
  1. 通话中车机把主音频**永久接管**（`transferType=1`），门禁无限期；而播放意图只记「借用」不记
     「永久接管」，归还时判 `if (!pausedByCarAudioBorrow) return NONE`，直接不动作。
  2. 通话结束车机只发 `transferType=2`（永久归属还给手机），旧代码只认 `4`——这次归还没有任何事件。
  3. 「重启音频」只在「手机媒体会话不是播放态」时才解门禁；音乐还在播的那一支，重启完照样丢包。
- 改动：
  - `AirPlayResourceState`：音频 `transferType=2` 且**原本归车机**时上报 `UNBORROWED_TO_PHONE`
    （在改归属**之前**判，否则永远判成「本来就在手机手里」；重复上报不会误判）。
  - `CarPlayAudioIntent`：新增 `pausedByCarTake`，永久接管也记住「是它打断了播放」，归还时同样恢复；
    **通话中归还只记录不动作**，避免在通话里重开媒体流把接收端的通话通路顶掉。
  - `CarLifeAudioSink`：永久接管也给上限——`carAudioAcquired()` 为真（资源层确认主音频回到手机）
    持续 5 秒即自动放行；车机真在放 FM / 通话时该条件恒假，门禁照拦，**不会双声**。
  - `SessionController`：手动重启**无条件**解门禁（`releaseCarPauseGate`，只解门禁不补发播放键）；
    通话结束若已持有主音频且门禁仍压着，立刻解一次；`rebuildAudioChannel` 被挡住时留一行原因
    （以前是无日志 `return false`，现场完全看不出音频为什么没回来）。

**二、修「导航箭头卡住不动」**

- 车机 `SUCCESS` 之后紧跟的 `CANCEL` 是**收尾帧**，不是拒收（BMW MGU-81 实测 203/203 全为此形态）。
  旧逻辑当拒收处理 → 立刻换新 id 重发 → 又是 `SUCCESS`+`CANCEL`，自激循环烧光 1..254 编号；
  编号耗尽后 `0x5001` 一律抹掉 `artworkId`，箭头永久冻结。现在判
  `artworkPendingId==0 && id==artworkDeliveredId` 即直接返回。
- `nav_maneuver_rotate_v1` 的**身份键去掉剩余距离**：诱导是 1Hz 推的，距离每秒都在变，旧逻辑每条都换
  `0x5202` 索引 → 车机每秒重定义一次 maneuver，仪表箭头反而停在旧条目上。现在只有
  「转向类型 / 文案 / 路名」变化才换索引，同一次转向沿用旧索引。
- 导航封面 `CANCEL` 重试上限 3，真换图 / 新会话归零，其它车机真拒收也不会再烧光编号。

**三、验证与说明**

- 单测 **1181 项全通过**（新增「永久接管归还后恢复」「通话中不恢复」「SUCCESS 后 CANCEL 不换编号」
  等用例）。
- 默认报文**逐字节不变**：`transferType=2` 只对「原本归车机」的音频上报；maneuver 索引轮换仍受
  `nav_maneuver_rotate_v1` 控制（默认关）。
- **未实车回归**：这两项都基于日志与单测推导，通话恢复与箭头卡住需要在实车上再确认一次；
  判据见 [`docs/current/audio-channel-watchdog.md`](docs/current/audio-channel-watchdog.md)
  的三条「解除暂停门禁」日志。

### 1.2.98 —— 2026-11-30（方向盘语音键重写 + 手机麦克风，正式版）

**一、方向盘语音键按规格重写**

- 三个入口统一成一套状态机：AirPlay `requestSiri`（2 按下 / 3 松开，预热的 1 忽略）、
  HID 消费页语音键（Usage `0xCF`）、iAP2 `0x6803 STOP_HID`（只静默清按住态，**不伪造松开**，
  免得误发停止语音）。
- 手势：按下**立即**启动（不再要求长按 500ms），同时开 60 秒租约；租约仍在活跃时再按 =
  「再次按即关闭」直接发停止；松手只有按住时长落在 1.5s～15s（对讲 PTT）才发停止，短按不打断。
- 下发链路：先走 **9340 触控通道** `0x68008` 的 `VR_START(0x21)` / `VR_STOP(0x22)`；
  发完 800ms 内没等到引擎 `MD_MODULE_STATUS` 的 `语音=1`，再走 7240 命令通道补一条
  `0x10066 HU_VOICE_CONTROL`。实车实测 touch 通道 **179～200ms** 就翻 `语音=1`，
  1.2.78 把 `0x10066` 当主路径的做法正式撤销。

**二、语音麦克风改走本机麦克风（车机麦证伪）**

- 车机麦这条路实测三条证据全部走不通：① AirPlay `input=true` 是**假接受**——5 次 SETUP 全回 200
  但响应里没有 `streamID`，`dataPort` 被换成车机自己的端口，8 秒内 `packets=0`，第 6 次直接 500；
  ② 引擎自己**从不打开录音机**（语音态期间 `dumpsys audio` 的 Recording Activity 里没有它一条记录）；
  ③ 手工灌进去的 `0x58001` 300 帧真实语音，引擎零回包、连 `0x10071` 准备握手都不发，3～6 秒自己退出语音态。
- 因此删除设置页「车机麦克风上行（AMcar 实验）」开关与「麦克风来源」切换，
  删掉 `AmcarMicUplinkOption`，偏好 `amcar_car_mic_uplink_v1` 不再使用。
- 固定路径：引擎 `0x10024` → 本机录 16kHz 单声道 PCM16（20ms/640B 一帧）→ `0x58001`
  写回 9242；`0x10023` 或引擎「语音=0」立即停麦。写回复用**视频那条 9242 连接**
  （新开第二条只写不读的连接会让引擎整条丢弃）。

**三、前台服务补 `microphone` 类型，且每个会话入口都拉起它**

- 现象：`frames=50/s`、`接受=100%`、`路由=本机麦`，但 `峰值=0 RMS=0`，引擎 5 秒后退出语音态。
  `dumpsys audio` 的 AppOps 直接给出判据：`Uid mode: RECORD_AUDIO: foreground`，
  `allow` 的时间落在有声音那次、`rejectTime` 落在全 0 那次——**进程在后台时系统不报错，只把录音换成静音**。
- Manifest 增 `FOREGROUND_SERVICE_MICROPHONE`，`CarPlayService` 的 `foregroundServiceType`
  增 `microphone`；带该类型的启动被系统拒（Android 14 while-in-use）时退回不带它的组合，服务不会因此起不来。
- **车机主动连入的会话（兼容模式挂机监听转正式会话）历史上不走 `connect()`，也就没有前台服务**——
  所以「有时听得见、有时全 0」取决于当时 App 界面是否恰好可见。现在 `onPeerConnected`、
  界面可见（`onResume`）、语音开麦三处都补拉一次 `ensureForegroundService`。
- 诊断补齐：前台服务启动结果与实际 `types`、启动被拒原因、开麦前的服务状态、
  连续 3 秒全 0 的判据，都进日志——下次不用再靠猜。

**四、导航诊断卡 maneuver 索引轮换（默认关）**

- 新增 `nav_maneuver_rotate_v1`：打开后 `0x5202` 当前条目索引在 2..255 轮换、`0x5201` 的 `0x0d`
  同步引用，用于验证「内容变了但身份没变，车机只刷文字不重画箭头」；关掉逐字节保持旧行为。

**五、工程**

- 全量 JVM 单测 1176 项通过。

### 1.2.97 —— 2026-11-30（自动拉起通道重构，正式版）

**一、自动拉起：两条通道，一个入口**

- 新增 `bt/CarApproachWake`：ACL 广播与系统伴生设备 presence 统一做地址/节流/抑制判定，
  命中后只拉 `MainActivity + EXTRA_CAR_APPROACH`，由前台走完整链路——后台直连虽能握手，
  但出流那一段起不来（1.2.2 实车结论）。
- 伴生设备（Android 12+）为主通道：设置页「增强发现（伴生设备唤醒）」显式申请系统关联后
  `startObservingDevicePresence`，`onDeviceAppeared` 在冷启动/锁屏/进程被杀时都能收到；
  API 31/32 与 33+ 双分支实现。未实车回归，先作为增强通道，ACL 广播继续兜底。
- ACL 接收器拆分：`ACL_CONNECTED` 随「靠近车机自动启动」开关动态启停；`ACL_DISCONNECTED`
  常驻保留 30 秒收摊，避免关掉自动拉起后进程永不退出。
- 常驻通知与「被系统拦下」提示的 PendingIntent 补 `EXTRA_CAR_APPROACH`，点通知能重新武装自动连接。
- 感谢群友提供的系统伴生设备拉起方案（Release 页附致谢图片）。

**二、收摊不再「一次判定定终身」**

- `CarIdleGuard.onTimeout()` 命中 `STREAMING` / `UI_VISIBLE` 时重排复查闹钟（10 秒 / 30 秒），
  直到条件变成 `CLOSE` 才收摊。修复 `disableBluetooth` 交接断 ACL 后，10:12 判「仍在推流」
  就不退出、10:15 会话结束也没人再启动计时，进程一直挂着的问题。

**三、蓝牙可发现弹窗默认不再出现**

- 新增 `bt/DiscoverableOption`（`bt_request_discoverable_v1`，默认关）；已配对车机按配对关系
  回连即可，不需要手机回应 inquiry。
- 只有手动点「启动连接」且开关打开时才请求系统可发现授权；自动拉起路径永不弹框。
  权限授权后续跑沿用原始手动/自动来源，不会把自动路径误判成手动。

**四、静默触发修复**

- `car_approach_silent_ui` 的 1.2 秒退后台抽成 `scheduleSilentExit`，`onCreate`（冷启动）与
  `onNewIntent`（任务栈复用，即第二次以后靠近的正常路径）都执行；用户正盯着界面时不弹走。
  修复了「第一次静默、以后必弹界面」看起来像开关失效的问题。

**五、工程**

- 新增 `docs/current/auto-wake-channels.md`；现行文档索引 15→16 篇。
- 全量 JVM 单测 1165 项通过；合规脚本通过；lint 相对基线零新增。

### 1.2.96 —— 2026-11-29（导航箭头缓存修复，正式版）

- **修「文字左转、箭头右转」**：车机 CANCEL 导航箭头图后，旧实现只清当前封面槽，
  「相同箭头图不重复发送」又按旧指纹取回那个已作废编号，车机认为收过不再来要图，
  屏幕上就一直挂着上一张成功收下的箭头（实车日志 16:03 两张图都 SUCCESS→CANCEL，
  16:06 转回左转后再无任何箭头图传输）。
- `onArtworkCancelled()` 命中导航封面时按编号剔掉指纹表条目，并立即补推一次 `0x5001`，
  下一帧分配新编号、车机重新拉图。
- 指纹表抽成纯数据类 `media/NavArtworkIdCache.kt`（`removeId`），新增 2 条 JVM 单测；
  全量 1162 例通过。

### 1.2.95 —— 2026-11-29（还屏竞争修复 + 目标车机严格绑定，正式版）

**一、AirPlay 还屏后立刻反悔 / 概率性拿不回来**

- `transferType=2`（归还）现在清掉未结束的借用者；此前只改永久归属，`entity` 仍判车机，
  `reconcile()` 直接 return，车机不发第二次 `requestUI` 时画面永久回不来。
- 屏幕申请发布撞上车机改判（`carRevision` 变化或 `status≠0`）时不再丢请求，300ms 有界重试 2 次。
- 恢复挂载被拒（SETUP/RECORD 期间车机又改判，实车日志 20ms 内 RVC_END → POPUP）时重新排队请求，
  不再干等下一条 `requestUI`。车机仍借屏（仅实验开关开启时尊重）或 `takeConstraint` 禁抢则放弃。
- 常规模式 `requestUI` 的 `overrideBorrow` 行为逐字节不变。

**二、蓝牙指定目标改为严格绑定**

- 移除 1.0.0 引入的「连续 2 轮失败 → 放开目标限制」软回退（`targetSoftFallback`、
  `targetFailRounds`、`TARGET_FALLBACK_ROUNDS`）。
- 指定目标后出站只连该地址，未命中则空转等待；入站永远拒绝非目标设备。
- 未指定目标时的候选过滤保持不变。换车需改选目标或切「自动（不指定目标）」；
  代价是目标车不在窗口内会一直等（回到 1.0.0 之前的体感）。

**三、工程**

- `docs/current/PROTOCOL-NOTES.md` §17 记录严格绑定；全量 1160 例单测通过。

### 1.2.94 —— 2026-11-29（封面协议对齐 + 承载通道增强，正式版）

> 本版按外部《无线 CarPlay 专辑封面全链路设计规范》逐节核对，落地 P0 封面修复、
> 两套默认开的实验增强，并修掉实车日志里「CANCEL 后封面永久不显示」的卡死。
> 感谢群友反馈与提供规范/实车日志，让这些问题得以定位。

**一、封面 P0 修复（直接生效，与开关无关）**

- 切歌时先把旧 id 的排队/待确认分块从链路队列撤回，再排 CANCEL——旧分片不再排在 CANCEL 前继续发。
- `0x5002` 退订：清 `nowPlayingSubscribed`、取消在途封面，停掉 1.5s 轮询的无效上报。
- 封面超时改按 id 记账：空闲 5s / 总 30s，START 后重置总超时；去掉 `markUnsupported()`
  的进程级全局拉黑，下一首新 id 照常传。
- 车机 CANCEL 封面 → 回调 SessionController 清 `artworkKey/artworkBytes/artworkId`，
  同一张图换新 id 重传；带 `ART_CANCEL_MAX_RETRIES=2` 防 CANCEL↔重传死循环。
  修复 2026-11-29 宝马 G38 实车日志里 CANCEL id=7/9/1 后封面永久不显示的问题。
- http(s) 封面下载走 `INTERNET+VALIDATED` 网络，2MB 上限、5s 超时、失败 2s 冷却。
- `chunkLimit<=0` 立即中止回 FT_CANCEL；RST/Dead 清封面状态与 `unacknowledged`。

**二、封面协议增强（默认开，设置页入口隐藏，连点标题 10 次解锁）**

- `FT_SUCCESS` 手机侧回发、`FT_PAUSE/START` 续传、15ms 分片泵 + 背压、450ms playback-only
  心跳、按车机 `maxLength` 动态分片（封顶 1800B）、SHA-256 去重。
- 4 级黏性选台、中心正方形裁剪、≤600×600、JPEG 质量阶梯 82→70→58→46、≤256KB。

**三、AirPlay 承载通道增强（默认开，同上隐藏；KeepAlive 可单独关）**

- A1 type-130 SETUP 补 5 字段；A2 隧道 socket 独立 KeepAlive；A3 INPUT/OUTPUT 双密钥；
  A4 数据帧写序号 + `sync/rply`；A5 裸 `0x4040` CSM 旁路并关封面；A6 `/feedback` 5s
  超时 + 非 200 关 socket；A7 `iAPChannel` 能力门控（只在明确否定时拒绝）。

**四、并发与工程**

- D1：宿主 provider 回调挪到 `VirtualIap2Link.lock` 外（锁外快照 + 派发队列），消掉锁序反转。
- D3：新增 5s 双线程并发压测；0x5001 ACK 开关（默认关，隐藏项之外单独可见）。

全量单测 1158 项通过；合规脚本通过。外部规范原文已归档 `docs/archive/carplay-artwork-protocol-spec-20261128.md`。

---

### 1.2.93 —— 2026-11-28（车机旋钮原生硬键支持，正式版）

> 本版打通 CarLife `0x68008` 原生硬键链路。**默认行为不变**（旋钮仍把转动翻译成滑动、
> 按下翻译成点击）；只有在设置页打开「旋钮走 CarLife 原生硬键（debug）」开关后，
> 车机旋钮才改发 CarLife 原生硬键——**顺时针/逆时针移动焦点、按下确认、面板返回键返回**。
> 开关下次连接生效，关闭即逐字节回到改动前的触摸翻译。实车（奥迪 PTP-AN10 + CarLife+ 8.8.5）
> 日志已确认 6/7/20/0x0E 均送达 touch 通道、引擎音乐=1。

**一、旋钮原生硬键（开关默认关）**

- 新增偏好 `knob_hardkey_v1/enabled`（默认关）+ 设置页开关；打开后旋钮 `steps` 改发
  `0x68008` 的 `KNOB_CLOCKWISE(6)` / `KNOB_ANTI_CLOCKWISE(7)`，按下发 `KNOB_OK(20)`。
- **通道定谳**：`0x68008` 全系硬键属 **touch 通道（9340）**，不是 command 通道（7240）。
  首版写 command socket 成功但引擎不处理，是「已送达却不动」的根因；现已改走 touch 通道，
  复用 `carlife-touch` worker 串行写，避免与触摸帧并发写坏帧。
- **方向开关**：`knob_hardkey_v1/invert_wheel`（默认关，原始映射：顺时针=上一项 0x07）。
  这台车 Wheel 的 `steps>0` 在 CarLife+ 里是上一项，方向反了就打开该开关反转。
  只作用于硬键分支，触摸翻译方向不受影响。
- **返回键**：面板 Consumer 页 `0x0224`（AC Back）此前只打日志未派发；现按 `false→true`
  边沿发 `KEYCODE_BACK(0x0E)`。确认键 `0x14` 同样边沿去重，避免按住电平连发。
- 硬键日志带引擎焦点快照（65574 的 MUSIC/VR 模块），便于区分「无焦点被门挡」与
  「有焦点但 `isRemoteAlive()` 门未置位」。
- 修 bug：`KnobHardKeyOption.load()` 此前从未被调用，偏好重启即丢、开关形同虚设；
  已加入 `SenderApp` 初始化。

### 1.2.91 —— 2026-11-28（iAP2/AirPlay 链路修复 + 0x5001 订阅掩码与歌词两阶段，正式版）

> 本版合并三个外部 PR（#51 / #52 / #53，作者 jackjinke），并按 PR #54（作者 YooLiny520，#54
> 本身尚未合并）的第 2–5 项移植了「订阅掩码补字段」与「歌词两阶段」。三条链路修复与两项媒体改动
> **均以单测锁定（1135 项全绿），未逐项实车回归**；遇到问题按需回退 1.2.90。
> 移植时刻意未采纳 #54 的车型门控与出站改造，差异见四、五节末尾。

**一、导航独立流 Opus 回退（PR #53）**

部分车机（BMW iD8 / MGU）的 `101/default` 导航独立流只声明 `0x40000000`（Opus 48kHz 单声道），
此前因缺少编码器被整档跳过。

- 新增 `audio/OpusEncoder.kt`：基于 Android 12+ 平台 MediaCodec（`audio/opus`），跳过
  CODEC_CONFIG，输出 20ms（960 采样）裸 RFC 6716 帧。
- `AudioProfile` / `AudioSender`：新增 `AudioCodec.OPUS`，RTP 负载不做大端换序，时间轴按
  960 采样推进，PT 跟随 `streamType=101`。
- `AirPlayClient`：Opus 档**排在所有 PCM/AAC 之后**——已声明 PCM/AAC 的车机选档逐字节不变；
  对应 SETUP 为 `ct=32`、`spf=960`。

**二、Wi-Fi iAP2 链路修复（PR #51）**

- **零 ACK 档**：对端声明 `maxRetransmissions=0 && maxAcknowledgements=0` 时，NORMAL 态不再
  发送独立 9B 空 ACK、不触发 RTO 重传，改为在后续数据帧头捎带最新 ack；入站非控制会话
  （EA/封面）同样推进 `lastReceivedInOrder`，防止 ack 停滞。
- **链路可观测**：接入 `onPeerSynchronizationAdopted` / `WindowHold` / `Stalled` /
  `UnknownSessionData` / `FrameAbandoned` 回调，以及上限 80 帧的收发摘要（SYN/EAK/RST/裸 ACK
  始终记录）。
- **封面**：新封面取代未完成的旧封面时先发 `CMD_CANCEL` 并清理已完成槽位。
- **门禁**：认证完成（`0xAA03` 携带非空签名）前绝不放行主动推送；未订阅 `0x5000`/`0x4154`
  前不抢推。
- **MFi OID 保护**：证书 Apple 扩展 OID 明确认证的挑战长度始终排在队首，并自愈旧的
  `hardRejected` 记忆；链路意外断开时不把它污染成硬拒绝。
- **订阅应答对齐**：`0xAE00→0xAE01` 电源更新（认证前延后，`0xAE02`/链路重启取消）；
  `0x4157→0x4158` 与 `0x4170→0x4171` 按车机请求的字段子集裁剪；无活跃导航时 `0x5200`
  只登记订阅、不发 0B 空 `0x5201`；蓝牙侧 `0x6800 StartHID` 即时应答。

**三、AirPlay 配对与蓝牙交接（PR #52）**

- **已配对直通**：优先走 `/pair-verify`，跳过重复的 `/pair-setup`；被拒或状态复位时清标记并
  换连接回退。
- **`/auth-setup`**：加密配对后、初始 SETUP 前新增 MFi-SAP `POST /auth-setup`（兼容 404/501，
  绝不替换 HomeKit 密钥）。
- **`DeviceIdentity`**：区分 Wi-Fi 站端 `macAddress` 与蓝牙 `deviceID`。
- **蓝牙→Wi-Fi 交接**：首个真实 RECORD 200 OK 后按 Table 23-26 幂等发送 `disableBluetooth`，
  并由 `BtSessionGate` 原子置位交接态，阻止经典蓝牙 RFCOMM 反向补连；Wi-Fi iAP2 改为被动优先
  等待窗口（800ms）+ 有限补发 DETECT（最多 3 次）；两条链路共享同一确定性 deviceUuid（`0x4E0C`）。
- **RECORD 竞态**：`recordedAtMs` 提前置位，并按命令应答状态判定。
- **音频与播放态收敛**：直通发包静默 ≥250ms 续播时，按流逝时间推进 RTP 时间轴并重置 Marker；
  车机侧暂停压住过时的 `sessionPlaying=true`，迟到 `0x30003 PAUSE` 后保留临时借用自恢复语义。

**四、`0x5001` 按订阅掩码补字段（移植 PR #54）**

- 解析 `0x5000` 订阅掩码（组号 → 字段集），**只补车机点名的可选字段**：曲目持久 ID（`0/0x00`）、
  曲目号/总数/碟号（`0/0x07-09`）、流派/作曲者（`0/0x10-12`）、队列长度（`1/0x03`）、
  应用包名（`1/0x10`）。
- **空订阅体（旧接收端）一个可选字段都不加**：宝马 MGU、DiPlay、WinPlay 的报文字节与改动前
  完全一致；奥迪 MIB3 的 CsmFlag 订阅（`len=4 + id`、无值）实测只多带流派与作曲。
- 车机点名了我们没有值的字段时直接省略，不写 0。

**五、歌词两阶段显示（移植 PR #54）**

- 新曲先给「歌名/歌手」，持续 `LYRIC_TITLE_HOLD_MILLIS`（1.5s），之后才切「歌词行/歌名」；
  只在存在**已校验**歌词行（`lyricTrack` 非空）时生效，普通歌曲与导航覆盖层原样透传。
- `LyricLines.matchesSong` 归属校验：专辑一致 + 前缀匹配 + 时长相等，杜绝「上一首的歌词挂到
  当前歌」。
- `NowPlayingSourcePolicy` 支持联唱：CarLife 只报首位歌手时，`A/B` 也能取到歌词（另加 1s
  时长容差）。
- `MediaSessionsState` 补 `album/trackNumber/trackCount/discNumber/genre/composer`，两条 provider
  均回填；`SessionController` 提供 `itemId`/`queueCount`/包名/应用名。
- 歌名未变、仅歌词推进时，只补推 WiFi 隧道一条。
- `CarLifeHijack` 三个 volatile（当前行 / 真实曲目 / 到达时刻）合并为一个同批快照，杜绝
  「新歌词 + 上一首曲目」的跨批次混用。

**与 PR #54 的差异（移植范围说明）**

#54 共 19 文件 +660/−87，其中三项**未采纳**，均为规避已知存量风险：

- **车型门控 `mbuxReceiver`**（`model.startsWith("MB_D-M-")` + mib3 → 专供 MBUX）：漏掉
  `MB_D-M2-5`（1.2.24 那台 MBUX 48445），且与「按能力不按型号」的红线冲突。本版改成
  **按订阅掩码**补字段、**按内容**（`lyricTrack` 非空且非导航覆盖层）启用歌词分阶段，
  对所有车机一视同仁。
- **出站改走 `tunnel.writeIapBytes`**（优先于 `engine.sendControl`）：会对所有带隧道的车型生效
  （DiPlay / WinPlay / 宝马），绕过引擎发送窗口与重传账本，暂不动。
- **无条件发封面 SETUP** + `KNOWN_AUDIO_FIRST` 加 `mb_d-m`：前者绕过
  `peerDeclaresFileTransfer`，会动奥迪 MIB3（只声明 1/2、刻意等车机要图，正是 2026-11-15
  「19 次 SETUP / 0 次 START」的老坑）；后者属按型号硬编码。
- `Iap2LinkEngine` 的文件会话 ACK 未采用：#51 合入后已有 `acceptInboundSequence` +
  `sendAcknowledgement()`（回调前登记），#54 的 `acknowledgeFileTransferData` 是重复实现。

**六、验证**

- `:app:testReleaseUnitTest` **1135 项全绿**；`assembleRelease` 通过；包内
  `versionName=1.2.91` / `versionCode=10291`。
- 导航覆盖层两条回归：全字段订阅掩码下报文字节与无掩码时**逐字节相同**；即使被挂上
  `lyricTrack`，越过 1.5s 停留窗口也不得把转向文案换成歌词。

---

### 1.2.90 —— 2026-11-26（奔驰 MBUX 连接五处修复，正式版）

> 针对 MBUX（NTG7，`MB_D-M-6`）实车 issue 的五条定位逐项落地，全部做成默认关的实验开关或
> 只在原路径上收紧的判据；**关闭开关时逐字节保持旧行为**。另外统一了设置页开关样式、
> 移除已无实际作用的流分辨率滑条。**五条修复未实车回归**，请按需升级，必要时回退 1.2.89。

**一、MBUX 五处修复**

1. **可发现**：点「启动连接」时请求蓝牙可发现 300 秒（已可发现跳过，同进程 2 分钟内不重复弹）。
   MBUX 的 CarPlay 列表只列本轮扫描结果，不再扫不到手机。
2. **开关「建链期不断开蓝牙音频」**（`bt_audio_hold_v1`，默认关）：打开后 BT-GUARD、出站重试、
   配对后的两次断开全部停手。MBUX 那类「一断 HFP/A2DP 就把 ACL 拽掉、配对反复失效」的车机用；
   宝马/别克需要断音频才开 iAP2 窗口，保持关闭即可。
3. **显式目标也过 SDP 闸门**：`UNKNOWN` 照旧直连（凯迪拉克教训不丢），`MISSING` 仍给一次直连
   （PC 测试台），失败后停止出站、转被动等车机连入，避免 `CONTROLLER_BUSY(0x3a)` 撞车；
   `UNKNOWN` 结论本轮缓存。
4. **音频延迟信任车机声明**：`latencyFor()` 由硬下限 250ms 改为 `coerceIn(32, 2000)`，
   250ms 只在没有声明时兜底。MBUX 声明 35ms 就发 35ms。
5. **开关「音频优先（只发一次 RECORD）」**（`audio_first_forced_v1`，默认关）：打开后强制
   `AUDIO_FIRST` 并收紧 `RecordBudget`，压过型号快路径与本机记忆；MBUX 对「补发 RECORD」
   过敏（同毫秒 `control EOF`），改为一次 RECORD 同时激活视频+音频。开关强制轮首次 RECORD
   失败不写回记忆。

**二、设置页**

- 六项布尔实验（音频队列治理、画面送达、MFi 证书兜底、精简能力清单、建链期不断开音频、
  音频优先）统一为青色带对勾开关，与其余设置项一致；点击仍由整行处理。
- 移除「流分辨率」滑条：直通模式码流由 CarLife 引擎决定、画布取车机 `/info`，缩放偏好
  对视频流无实际作用。保留上次会话分辨率只读展示。
- debug 构建改用独立包名 `io.github.shaonialife.carptocar.debug`，可与正式包同机共存。

**三、验证**

`assembleDebug` / `assembleRelease` + 1077 项单测通过；`docs/current/PROJECT-GUIDE.md`
排障表补充 MBUX 条目。**上述五条均未做实车回归**。

### 1.2.89 —— 2026-11-26（首页信息架构重整 + 歌词/高德链路修复，正式版）

> 本版主要是**界面重构**与两处**实车日志定位出来的数据链路修复**。绝大多数改动只做了
> 本地单测与构建验证，**未做实车回归**；请按需升级，必要时回退 1.2.88。

**一、首页与设置页重构**

- 首页新增「连接阶段」实时卡片：RECORD / 资源应答 / 控制 / Wi-Fi iAP2 / 视频与音频通道 /
  主屏归属逐项点亮，绿灯只表示本机确认到这一步，不代表车机已显示或出声。
  车机声明尺寸、视频输出、计时请求/回包也一并展示；TCP ack/队列/重传本机无采样，显示「—」。
- 新增独立设置页，从首页迁出「显示」「连接实验 · 排查用」「流分辨率」；底部改为等宽
  「首页 / 设置」两格切换栏，图标与文字同一水平行、中间竖线分隔，选中横线覆盖图标与文字。
- 「仪表转向指引」「导航卡片刷新间隔」「相同箭头图不重复发送」「转向箭头加深色底」
  在设置页视觉合并为「仪表导航」子分组，四项偏好与逻辑仍各自独立。
- 连接成功后点英雄卡车机图标可**重启音频**：图标本体、颜色、动画完全不变，
  只在连接瞬间显示 3 秒气泡「轻点图标可重启音频」；设置页保留「立即重启一次」按钮。
- 移除连接阶段卡片里「视频帧写出 / 音频包写出」两行统计（底层计数保留，界面不再展示）。

**二、车机把 App 当成音乐软件 / 仪表不出歌词**

- 实车日志确认：保活用 `MediaSession(this, "CarPToCarL")` 写了
  「车机音频直通 / CarPToCarL」的 metadata，前台服务又声明 `mediaPlayback`，
  车机因此显示一张没有歌词的音乐卡片，方向盘媒体键也连带失效。
- 新增开关「设置 → 保活 → 媒体保活伪装」，**默认开**保持防冻结效果；关掉后不再注册
  假 MediaSession，前台服务也不再声明 `mediaPlayback`，但唤醒锁与前台服务本身照常。
- CarLife 歌词行识别补上「歌名-歌手」形状（此前只认「专辑-歌手」）。原来歌词行被判成
  普通歌名，`buildNowPlaying()` 一直拿同一首歌，被 `title|artist` 去重挡掉，除首歌外
  一条 0x5001 都没真正发出；修复后歌词行能逐行顶替 title 并触发推送。

**三、高德导航数据源：失败后能回补**

- Binder 断开原本已有 3s/6s/12s/60s 重绑；本次补齐两条缺口：
  认证/注册/握手失败统一进入同一退避重试（带幂等标志，防重复定时器）；
  导航中途 15s 静默（GUIDING → STALE）在清 HUD 的同时退订、解绑、重建链接并重新注册。
- 加 generation 代次校验，旧 Binder 回调不会污染新会话；每轮导航最多重建 2 次，
  收到新引导帧后计数归零；正常导航结束的 Clear 不会误触发重连。

**四、验证与边界**

- 全量 `testDebugUnitTest` / `testReleaseUnitTest`、`assembleRelease`、合规守卫均通过；
  新增歌词识别、数据源仲裁、高德退避与 STALE 重建单测。
- 上述界面与链路修复均未实车回归。实车建议：关掉「媒体保活伪装」验证歌词卡片与方控切歌；
  高德开关默认关，打开后才会接管仪表导航数据。
- 三项连接实验（画面送达才算连上 / MFi 长度兜底 / 精简能力清单）与导航卡片刷新间隔
  仍在开发工作区，**未纳入本版**，设置页里的对应行本版不可操作。

逐版背景见 [`CHANGELOG.md`](CHANGELOG.md) 下方历史条目；现行规范以 `docs/current/` 为准。

### 1.2.88 —— 2026-11-25（车机麦克风上行 + 方控语音键回到车机原味 + 音频队列治理，正式版）

> 本版把两件「照 AMcar（xi_zhu/AMcar `Release` `387153d`）移植」的实验件搬进来，
> **默认都是关的**；真正会立刻改变行为的只有方控语音键的解释方式。
> 全部改动只做了本地单测与构建验证，**未做实车回归**。

**一、新增：车机麦克风上行（AMcar 移植，默认关）**

开关「车机麦克风上行（AMcar 实验）」，偏好 `amcar_car_mic_uplink_v1`，默认 `false`。
打开后链路是：引擎发 `0x10024` → 按 `/info` 单开一路 `input=true` 的输入流 →
解出车机麦 PCM 并降到 16k → 用 `0x58001` 写回 CarLife VR(`9242`)。

- `AirPlayClient.openCarMicrophone/closeCarMicrophone`：独立 SETUP，**不挂在我们已选中的
  主音频流上**。只有 `/info` 该档声明了 `type=100 speechRecognition` 的 LPCM24k（bit6）
  才开，单档单次、失败不重试——宝马 `t102/media input=0` 挂端口曾 2s 打死车机，
  这条门控是那次的代价。
- `AmcarCarMicReceiver`：RTP 拆包 → ChaCha20（Input 密钥失败再试 Output 密钥）→
  64 帧 nonce 重放窗 → 大端 PCM16 转小端 → 24k→16k box 抽取；首包超时与下游停摆计数。
- `VoiceSessionGate`：一次请求一份输入流资源，代次令牌防止旧 SETUP 污染新会话；
  5s 首包超时、1.5s 下游停摆即判失败。
- `AmcarMicWriter`：32 帧有界写队列 + 2s stall watchdog，写 `9242` 不占主线程。
- `CarLifeHuClient` 现在会把 `0x10024 / 0x10023` 上抛（以前只当未知消息丢日志）。
- **用法前提**：CarWith 侧「语音助手 → 麦克风来源」必须手动切到**车机**，
  否则引擎根本不会发 `0x10024`。会话中途关开关会立刻停输入流。
- **未实车验证**：AMcar 自己的诊断文档承认这条桥没在真机跑通、并在 11-20/21 回滚过
  麦克风来源的宣告。所以默认关；要试请先记下当前可用的配置。

**二、改动：方控语音键按车机原味解释（`requestSiri` 1/2/3 = 按下/激活/松开）**

- 必须按住 **≥500ms** 才起识别（短按当误触）；激活早到会在补足 500ms 后再发。
- 松手**不补结束键**；收尾靠 **60s 租约**到期补一条 `VR_STOP(0x22)`。
  重复按下时若上一轮还开着，先补一条 `0x22` 再发新的 `0x21`（与 AMcar 同形）。
- 起识别回到 **`0x68008 / keycode 0x21`**，不再走 1.2.78 起的 `0x10066`。
- **已知回归风险**：1.2.78 改走 `0x10066` 的原因就是奥迪 8.8.5 上 `0x21` 发完
  8.5s～25min 都没有引擎「语音=1」。本版按用户要求整体照抄 AMcar，这条回归在奥迪上
  **可能复发**——按了没反应就退回 1.2.87，别在车上反复试。
- 移除「语音键三连击重启音频」开关与逻辑（AMcar 没有这个特性，语义也冲突）。
  替代：长按松开后等 1.2s，若引擎已不在语音态则自动重建一次音频（不再需要三连击）。

**三、新增：音频队列治理（默认关）**

开关「音频队列治理」，偏好 `audio_queue_governor_v1`，默认 `false`，下次连接起效。

- `AudioSender` 新增单写者泵线程 + 分帧队列；媒体流稳态 12 帧、车机报欠载升到 25 帧
  并保持 30s，连续 3s 静音暂停入队；导航流固定小配额、**不做**静音断流
  （播报本身有大段空白，按静音断流会把播报切断）。
- 停流/起流后 2s 内的欠载反馈不计入——那是重采样与编码器起步的空窗，据它加深队列
  只会每次起流都多一段延迟。
- **关闭时逐帧直发，字节与时间轴完全不变**（4 处 `AudioSender` 构造点全部覆盖，
  重建/通话切档后不会丢治理参数）。
- 定位仍是实验档：它只缓解「车机侧偶发欠载导致的卡顿」，**修不了 RTP 链路丢包**
  （那是传输层问题，见长期结论）。

**四、验证与已知落差**

- 全量 JVM 单测 **1041 例通过**（含新增 `AmcarCarMicTest` / `VoiceSessionGateTest` /
  `AmcarVoiceProtocolTest` / `AmcarMicWriterTest` / `AudioQueueGovernorTest`）；
  `scripts/check-no-vendor-artifacts.sh` 通过。
- 未做实车回归。默认关的两项不会改变现网行为；语音键语义变化会立即生效。
- 单测里保留了一个「照抄保留的怪癖」：只有 `2/3` 成对、没有 `1` 的按键序列不会起识别
  （补足长按的回调拿不到按下时刻），与 AMcar 一致。

---

### 1.2.87 —— 2026-11-24（奥迪仪表封面：把封面传输改到对端声明过的会话，正式版）

> 只修一件事：**奥迪 MIB3 仪表一直没有封面图**。测试台 WinPlay/DiPlay 上封面
> 一直是好的，所以这个问题只在真车暴露。验证环境为奥迪真机日志 + 测试台回归，
> **尚未收到奥迪实车「SUCCESS」确认**，见本节末尾。

**根因：不是车机不收，是我们把图发在了它不存在的一个会话上**

- 奥迪车机 SYN 只声明 `sessions=1/k0/v1, 2/k2/v1`（`Audi_MMI_8349` / `AUDI 4260`），
  **根本没有 12 号会话**；旧实现把 `SETUP` 与全部 2038B 分片**写死**
  `SESSION_FILE_TRANSFER = 12`。
- 链路层照常 ACK 这些帧，所以现象是「发得出去、车机不理」，日志上完全看不出错：
  2026-11-15 那次实测里 **19 次 SETUP、0 次 START / SUCCESS / FAILURE**。
- 真 iPhone 在奥迪上把封面 JPEG 发在 **2 号会话**，而且是**车机先发 START、全程没有 SETUP**
  （`iphone-ref-1015` §3.4：`80 01 / 80 c0 / 80 05 / 81 01` + 166 条 2038B 分片）。
- 测试台声明 `10/k0, 11/k2, 12/k1`，按同一套规则挑出来仍是 12 —— 台架自然一直正常。

**改动**

- `Iap2LinkEngine`：新增 `adoptedPeerSessions`（记录对端 SYN 声明的全部会话）、
  `artworkSessionId`（对端若声明 `kind=1` 文件传输会话就用它，否则退回 12）、
  `peerDeclaresFileTransfer`；入向数据不再只认 12 号，`artworkSessionId` 上的
  START / SUCCESS / FAILURE 同样进封面状态机（以前奥迪的应答落进「未知会话」被丢掉）。
- `VirtualIap2Link`：SETUP 与分片都发在 `artworkSessionId` 上；对端没声明文件传输会话时
  **不抢发 SETUP**，只把编号写进 `0x5001` 等车机来要图（与真 iPhone 同形）；
  取消「8 秒没 START 就判这台车不取封面」（真机从宣告到传完隔了十几秒），只记一行
  「继续等」；START 到了但本地无字节时打一行明确日志。
- 单测 +3 例：奥迪形态选 2 号会话且 START 能上抛、测试台仍选 12、协商前退回 12。
- `docs/current/PROTOCOL-NOTES.md` 增 §16，记证据表与日志判定口径。

**实车要看的就三行**

1. `等车机在会话 2 上要图（不发 SETUP）` —— 说明会话选择生效、按 iPhone 同形等待；
2. `START 会话=2 → 已排队 M 块` —— 车机主动要图了；
3. `SUCCESS` —— 传完。若只到 2 而没有 3，问题在分片节奏而非会话选择。

**回归面**：测试台（声明 12/k1）行为逐字节不变；宝马 MGU / 通用 Cinemo 的车机若未声明
`kind=1` 会话，仍走原来的 12。

---

### 1.2.86 —— 2026-11-24（高德导航上媒体卡片：转向文字 + 箭头，正式版）

> 承接 1.2.85 的高德 linksdk 数据源（那条只做到仪表 `0x5201/0x5202`）。本版补齐
> **第二条出口**：媒体卡片 `0x5001 NowPlaying` 的转向文字与箭头。验证环境为
> WinPlay 测试台 + 荣耀 PTP-AN10 + 高德 17.02.0.2010，**未做多车实车回归**。

**一、新增：高德导航接媒体卡片（P3）**

- `AmapNaviSource.dispatch()` 里维护一份 `Guide` 影子状态，与仪表出口同一份数据两条出口：
  清除帧两侧必然同步，不会出现「仪表空了、卡片还挂着上一路口」。
- `SessionController.pushNowPlayingGuide()` 三道闸（顺序不可换）：
  `navigation_now_playing` 总闸 → 高德开关 → CarLife。总闸必须在最前——
  「要不要占住媒体显示位」和「导航数据从哪来」是两件事。
- 文案用 `NavigationText.maneuver()` + `CarLifeNaviGuide.label()`（ICON 码表）。
  **不能用** `NavigationDisplay.turnName`：那张表吃 CarLife protobuf raw 码，
  2..9 与 ICON 撞车（raw 7=左转 vs ICON 7=右后方）。
- 箭头改用 **CarLife 引擎官方那批** `nsdk_drawable_rg_ic_turn_*`（240×240 PNG，12 张 16KB，
  放 `res/raw/navi_turn_*.png`）——正是车机从 `0x10030 turnIconData` 收到的同一批字节。
  高德 APK 里没有主诱导箭头：它是 native/GL 画的，`res` 里只有 12 个 96px 路口小示意图。

**二、修复：媒体卡片整程收不到导航（三处断点，缺一不可）**

1. **隧道链路不挂覆盖层**：`START_NOW_PLAYING_UPDATES` 分支开头 `if (!mib3) return`，
   非 MIB3 会话（WinPlay / 多数测试台与国产车机）`nowPlayingOverrideSubscribed` 永远 false，
   `displayNowPlaying()` 直接走原始媒体 provider —— 导航文案根本没机会上卡片。
   现在隧道链路也开户（只开户、不主动发空态，保持既有形态）。
2. **去重键在发送失败时也被写死**：旧逻辑先记账再推，首次推送若赶上链路未识别，
   之后每秒都判「内容未变」永久跳过（现象：仪表箭头在动、卡片一动不动，日志零条 0x5001）。
   改为 `pushNowPlaying` 返回「是否真的发出」，只在成功时记账。
3. **卡片刷新只跟媒体事件**：纯 CarPlay 场景下高德 1Hz 推诱导时没有 0x5001 触发点，
   现在每帧引导都当场刷一次卡片（按「转向+距离+路名」去重）。

**三、新增开关：转向箭头加深色底（默认关）**

- 官方箭头是纯白透明底 PNG（实测不透明像素平均 RGB=255,255,255），
  **浅色媒体卡片上等于隐形** —— 测试台实测卡片左侧整块空白就是这个原因。
- 打开后 `NavigationIcon.toCardJpeg()` 把箭头压成「深底白箭头 JPEG」
  （`0xFF16181D` 底 + 6% 边距），深浅两种底都看得见；关着仍原样发官方 PNG
  （深色卡片的车上更好看，不该为浅色场景默认改观感）。
- 开关状态参与 `NavigationArtwork` 缓存键，切换即换新编号，否则车机会一直用缓存旧图。

**四、验证与已知落差**

- 真机日志：卡片文案「41m 左转 / 银新东一路」、订阅后周期补推同步生效；
  箭头封面 `SETUP id=1 4201B` → `SUCCESS`（PNG 时代 2515B，肉眼不可见）。
- 单测：`ArrowShapeTest`（16 个 ICON 码逐条 + raw/ICON 防呆）、`NavigationTextTest`
  （999m/1000m/1500m/负数四档）；`AudioSenderTest.nonBlockingDataChannelWriteContract`
  为存量 flaky，单跑通过。
- 未验证：真车逐张比对媒体卡片箭头方向（单测跑不了 Bitmap）。
  仪表对、卡片反 → 改 `ArrowShape`；两边都反 → 改 `AmapNaviMapper`。

### 1.2.85 —— 2026-11-23（主干清理 + 会话稳定性 + 通用协议修正，正式版）

> 跳过 `1.2.84`。本版把 `#41/#42/#44/#45` 的清理与修正合入主干，**不含车型 profile**，
> 已跑通车机首包与默认报文不变。全部改动仅完成本地单测 / 构建验证，**尚未多车实车回归**。

**一、删除已不可达的非主线链路（原 PR #42 主体，本地分两步完成）**

- 自绘隐形屏 / 虚拟屏桌面 / Shizuku 注入残留整体移除：`capture/`、`render/` 两个包删除，
  `launcher/` 只剩 `settings/`（AutoConnect / DevMode / Display），`ICarInput.aidl` 与
  `CarInputClient` 删除，`detectResidualDisplays` / `throttleSeek` 等失效入口清除。
- 车机画面**唯一来源**仍是本地劫持的 CarLife 引擎，`TouchRouter` 只剩 CarLife 9340 一条去向。
- 会话保活靠 `CarPlayService` 的 `PARTIAL_WAKE_LOCK`，常亮 / 暗幕移除不影响连接。
- 补清构建侧：`aidl = true` 关闭，`viewpager2` / `recyclerview` 依赖、18 个零引用 drawable、
  过期 lint 条目与 NOTICE 声明同步删除。

**二、MGU-81 会话反复重建三修（本地 `9d4af13`）**

- RECORD 后 2s 内首次 `Restoring LUM` 接管只豁免 screen 流（音频照常接管），真让屏不受影响。
- BT-GUARD 从「无限踢 HFP/A2DP」改为 3 次封顶 + 3/6/12s 退避。
- 冻结恢复与连接重试合并为 `session/ReconnectGate` 一套互斥退避（3/10/30s、令牌作废、预算封顶）。

**三、通用协议修正（PR #44 / #45）**

- `101/default` 无可用 PCM/AAC 档（如 Opus-only）时，不再因导航意图临时借用主音频：
  避免播报期间把原车收音机 / 媒体掐成静音却没有任何导航声；已支持 101/100 的车机走原路径。
- API 33+ 注册 `_carplay-ctrl._tcp` 显式设置 `NsdServiceInfo.network = boundNetwork`，
  并修复 `stop()` 清空 `registeredNetwork` 导致占位 MAC 重注册丢绑定的问题。

**四、文档重构与协作契约**

- 根 `README.md` 瘦身为简介 / 快速上手 / 兼容性表 / 文档索引；版本流水独立为 `CHANGELOG.md`。
- `docs/current/` 为现行规范 / 架构唯一真源，`docs/archive/` 收 38 篇历史排障取证；
  `PROJECT-GUIDE.md` 新增第 10 条红线「归档结论不得照抄进新修改」。
- 新增 `AGENTS.md`（构建不变量、多车机兼容红线、按场景的文档指针）。

**未做 / 未验证**：`#46` 导航引导语义修正、`#47` 0x4300 兜底档均未合入；
以上修复尚未做多车实车回归，只有本地 993 例单测、lint new=0 与构建 / 合规守卫验证。

### 1.2.83 —— 2026-11-23（BMW 无声修复 + EntryEVO 建链 + 仪表转向指引，正式版）

**一、BMW MGU-81 全程无声**（根因是自家 PCM 门禁，不是协议失败、也不是编码器坏）

现场：vivo V2337A → BMW MGU-81，档位 `t102/media/0x800000`（AAC-LC 48k 250ms），SETUP 返回 200 OK；
85 秒的音频流只发出 1758 包（37.5 秒，44%），车机按实时时钟排播，缺口全变成静音。

- `CarLifeMediaPlayback.canForwardPcm` 去掉 `sessionPlaying` 判据，只认引擎信号（`0x30003 PAUSE` / `FOCUS_RELEASED` / STOP / 车机侧 `onCarPause`）。切歌、以及「监听器未绑定 → 会话轮询兜底」会让播放器状态反复抖成 `playing=false`，旧逻辑把它当暂停，累计丢掉约 60% 的 PCM。界面与车机媒体键仍用真实播放状态。
- `PAUSE_DROP_WINDOW_MS` 15 秒 → **1.5 秒**：残留队列几百毫秒就排空，15 秒窗口一直在吃真实音频。
- 「立即重启一次」改为**先 stop + TEARDOWN 旧流、再 SETUP**。BMW 不允许同 `(type, audioType)` 的第二条流，旧实现「先建后拆」导致连按 4 次全部 400。通话档在线时拒绝重建，避免拆掉通话流。
- **未做**：AAC 补静音。引擎真的停推时仍是断档，不是静音帧（AAC 不能填零字节，只能喂零样本重编码）。
- **未修**：车机侧 `controlPort 6011` 不监听（85 个同步包有 84 个被 ICMP 拒）→ 没有 RTP↔NTP 锚点，车机只能按到达时刻排播。若改完仍有偶发卡顿，下一步查这条。

**二、并入 PR #37（kongkong-l）：BMW EntryEVO（F49 / 阿尔派代工）建链死锁**

- `Iap2LinkEngine`：NORMAL 态收到车机重发的纯 SYN 也回 SYN|ACK。旧实现只在 `NEGOTIATING` / `echoFirst` 处理，NORMAL 态静默丢弃 → 车机重启自己的链路引擎后停止 ACK 一切数据帧（ack 停在证书那帧），`0x5702/0x4300` 全堵在 5 帧窗口。乒乓防护仍由既有 `isPureSyn` 判据保证。
- EntryEVO / ALPINE（`entry evo` + `alpine` 同时命中）走「干净单档」：该平台证书为 RSA-1024，challenge 固定 20B、只发一次、有限重传 1 次、1.5s 窗口；不再三档轮转，也不再跑诊断变体扫描（诊断版连发 6 帧会占满车机 5 帧窗口）。
- `MfiLengthMemory` 新增 `hardRejected`：挑战期间断链是强证据，与 `0xAA04` 拒绝字分开记；有其它候选时真正剔除该档位，全部断链时才退回兜底全试。
- 挑战期间断链改为抛 `IOException`：旧行为是在死链上继续发 `0xaa05`，把真正根因掩盖成「发送 0xaa05 时关闭」。

**三、并入 PR #40（WHCMrShi）：经「正在播放」显示 CarLife 转向文字与箭头**

- 设置页「显示」卡片新增 **「仪表转向指引」** 开关，键 `navigation_now_playing`，**默认关**。
- 开启后按 Q4 实测的 HUD 订阅（`0x18043/0x18045`）读取指引，用原始转向码、字段 4 的显示距离、字段 6 的箭头，经车机已订阅的 `0x5001` 与封面文件传输（session 12）显示转向文字、道路与 PNG 箭头；真实音乐的播放状态与进度保留。导航结束、引擎断开、开关关闭时恢复音乐与封面。
- 与 PR #39 的原生 `0x52xx` 路径**并存**：关闭本开关不影响那条 BYD HUD 链路。
- 已知取舍：关掉开关**不会**主动取消车机侧订阅（没有 unsubscribe 帧），车机可能继续推 `0x10030`，只是不再消费。

**验证**：1013 例单测 0 失败（1.2.82 为 992 例）；`assembleRelease` + `lintVitalRelease` 通过。
**本版三项均未在本仓车型上实车验证**：BMW 无声修复只有日志证据；EntryEVO 由 PR 作者在 F49 实车验证，但那台车与本仓车型不同；转向指引 PR 作者明确写了「未安装、未路测」，文字/箭头/封面恢复仍需 Q4 + OPPO Car+ 两种启动顺序各测一次。

### 1.2.82 —— 2026-11-22（导航引导转发 iAP2，正式版）

并入 PR #39（Ayu0K）：把 CarLife 侧的导航诱导 `0x10030 MD_NAVI_NEXT_TURN` 转成 iAP2 `0x5201/0x5202` 发给车机，含 HUD 清除帧与 10s 心跳。

**适用范围（重要）**：

- 当前实现是 **小米 HUD 链路**：数据源按小米环境里 CarLife 给出的 `0x10030` 报文布局解析。
- **其他手机还需要从系统通知中取出导航引导信息**再喂进来；本版**没有**做这个通知采集，也**没有实际获取过**这类数据，因此不能认为在其他品牌手机上可用。
- 车机端也有限制：`0x1D01` 可收清单明确不含 `0x52xx`（如奥迪 MIB3 3801 / SW3874）时**明确不发送**——订阅应答、主动帧、心跳一律不发，并打日志说明原因。清单未到仍按未知放行；车机声明支持但有没有 HUD 渲染是另一回事。

**改了什么**：

- 统一闸门 `Iap2RouteGuidance.blockedByDeclaration()`，三条发送路径（源头、订阅应答、出口产帧）都受它管；`0x1D01` 解析处和 `SessionController` 各有明确「不发送」日志。
- 3 例闸门回归单测；全量 992 例 0 失败。
- 含 1.2.81 的媒体 48k 选档加固。歌词/歌名逻辑未动。

**未验证**：小米以外的手机通知采集、其他车机 HUD 出箭头，均未实车验证。

### 1.2.81 —— 2026-11-22（选档加固，正式版）

基于 1.2.80，另含此前已本地提交、本版一并推送的协议核逆向文档与 MFi 挑战长度证书识别修复。

**媒体选档加固**（`AudioProfileMemory.prioritizeMedia48k`，3 例单测）：

- 只要车机声明了 `t100/media` 48k PCM 且这台车机**没有**把它记进「拆链」名单，就把它排到 compatibility/default 之前，哪怕旧记忆把 compatibility 记成 `working`。WinPlay 这类接收端把 `audioType != media` 一律判为 realtime、缓冲硬编码 100ms；本次 1.2.80 日志已经是 media + 250ms 且 `late=0`，所以加固**对本轮没有行为变化**，只堵住「旧记忆/排序把媒体流推到兼容档」这条退化路径。
- 已被记忆否掉的 media 档、以及 Honda HFT 那种只有 44.1k media 的档位**不受保护**，避免把已知踩雷档硬推上去；SETUP 失败照旧按原顺序试下一档。
- **未改**：歌词/歌名逻辑、发包 pacing、缓冲深度、RTP 补静音。WinPlay 诊断里剩余的 `missing/discontinuity`（约 12 个缺口/千包）不在本版修复范围，仍需按链路丢包方向排查。

**验证**：979 例单测 0 失败；APK 14,172,721 B，sha256 `5997b072…c8488bae4e`。**未实车验证**。

### 1.2.80 —— 2026-11-21（并入 MGU-50-J fork 的 P1/P2/P4，正式版）

来源：资料库 PR《CarPToCarL-PR-宝马MGU50J修复说明》，基于 v1.2.77、一加 PLK110 +
宝马 MGU-50-J（iDrive 7）实车验证。按用户决定合入 **1/2/4，P3（通话档退避）未合**
（文档代码片段有明显语法错误，且作者自己标为推测性修复）。**本次三项均未在本仓车型上实车验证**。

**一、P1 连上后主动取主音频（用户开关，默认关）**

MGU-50-J 的脾气：视频在送、车机 ACK 正常，但「没有音频会话就不交屏」，停在自家主页；
只有用户手动放首歌才切进 CarPlay。根因是死锁：手机等播放意图才申请主音频，车机等音频会话才交屏。

- 设置面板新增 **「连上后主动取主音频」**，键 `proactive_audio_on_link`，默认 `false`，**按车型由用户自行开启，不做车机指纹判定**（部分车机确实需要这一步才出画面）。
- 打开后 RECORD 完成 1.5 秒（首帧已出、控制会话已就绪），若没有音频流且主音频不在手机手里，置一次播放意图并走既有 `modesChanged → SETUP → RECORD`。
- 每轮会话只排一次，退役复位。日志：`AUDIO: 主动申请主音频（实验开关开）`。
- 关掉即完全恢复旧行为；下次连接生效。

**二、P2 切歌后不再永久静音**

切歌瞬间 CarLife 引擎必然发 `FOCUS_RELEASED`。旧实现把它当成「车机接管了音源」置 `pausedByCar=true`，
PCM 门禁变成无限期，只能通过车机按播放键/`onCarResume` 解除——而用户在手机上切歌时车机根本没参与，
于是切歌之后永久静音，只能断开重连。

现在 `FOCUS_RELEASED` 只标记 `sourcePaused`，门禁按常规 15 秒窗口自恢复。**真正的车机接管仍走
`onCarPause()`（资源层 transfer / 静音键），那条路径一字未改**。新增单测锁住这个边界。

**三、P4 `requestUI` 时主屏已在本机就补一次激活**

车机点 CarPlay 图标会发 `requestUI`，但此时主屏本来就在手机手里、视频也在推——`applyScreen()`
命中「已持有 + 正在推流」直接 return，车机等的「一次新的画面激活」始终没来。

现在强制关键帧 + 复述资源归属（`republishModes()`），**刻意不重发 RECORD**——MGU-50-J 对重复
RECORD 过敏（补发后 1.79~2.03 秒拆链）。日志：`RESOURCE: requestUI 时主屏已在本机——已强制关键帧并复述资源归属`。

**验证要点**：打开 P1 后不手动放歌能否进 CarPlay；连上后切歌是否一直有声；点车机 CarPlay 图标能否恢复。
P1 关掉即为 A/B 基线。

正式包 14,168,165 B，sha256 `702d83ee296e423c5848afd3ec75110247581f07411ce0589db38717233311c7`；968 例单测 0 失败（versionCode 10280）。

### 1.2.79 —— 2026-11-21（蓝牙问题日志监控，正式版）

**本版不含功能改动，只为定位「蓝牙为什么一直反复断开」加观测日志。** 纯记录，不改变任何连接行为。

背景：无线 CarPlay 建链期，我们会反复断开车机的 HFP/A2DP——因为部分车机（奥迪 MIB3、宝马 NBT EVO）只要这两个配置文件在线就不开放 iAP2 窗口。断开是协议要求，但真车机固件能保证不把配置文件拉回来、断一次即可；第三方车机蓝牙栈会自己拉回，于是形成「拉回 → 踢掉 → 再拉回」的循环。进一步怀疑：**在部分手机上，这种高频断开会把整机蓝牙栈踢崩**（`com.android.bluetooth` 重启 / 适配器 TURNING_OFF），连带我们自己的 iAP2 RFCOMM 一起断，会话失效后又触发下一轮重连——表现为「越断越停不下来」。

本版新增三类日志，全部写进 `main_debug.log`，与已有的 `BT-GUARD` / `BT-C` 动作日志**共用同一把毫秒时钟**，可直接按时间戳对齐因果链：

- `BT-STATE: 适配器 ON(12) → TURNING_OFF(13)`：新增 `BluetoothStateReceiver`，在 `SenderApp` 动态注册，记录蓝牙适配器状态翻转。这是「手机蓝牙是否真的重启」的直接证据；
- `BT-PROFILE: profile 服务断开（…）——蓝牙栈重启信号`：`onServiceDisconnected` 原本静默清代理缓存，现在节流 3 秒记一行，作为间接信号；
- `BT-PROFILE: 请求断开 … · 适配器态=…`：断开动作发生时记下适配器当前状态；配置级断开超时升级为设备级 `disconnect()` 时单独记一行（这一步是「断 HFP 却把整机蓝牙带崩」的最大嫌疑点）。

**判读标准**：若断开动作后紧跟 `BT-STATE` 的 TURNING_OFF / TURNING_ON 与服务断开 → 假设成立，下一步降踢的频率或去掉设备级兜底；若只有 `BT-GUARD: 车机把 … 拉回来了` 而始终没有 `BT-STATE` 翻转 → 排除手机整机重启，问题回到车机侧的拉锯循环。需要在**问题手机**上抓日志，最好与一台正常手机对照。

单测 967 例 0 失败（含新增 2 例状态名格式化测试）。**本版未实车验证。**

### 1.2.78 —— 2026-11-21（语音键换通路 + 悬浮窗进体检，正式版）

修 2026-11-21 20:37 实车（奥迪 MIB3 / 荣耀 Magic7 Pro / 1.2.77）报的两件事：
**「方向盘语音键唤不起小度」** 与 **「车机靠近了手机毫无反应（不静默启动）」**。
本版**未实车验证**。

#### 一、语音键：`0x68008 0x21` → `0x10066`

`0x68008 keycode=0x21 (VR_START)` 这条通路在 CarLife+ 8.8.5 上是**死的**：

- 20:36:45.712 发出去，之后 **8.5 秒**引擎毫无反应；20:36:54.290 才报 `语音=1`，
  而它前 231 ms 正好有一次界面点击（`EVENT: 触摸 #0(36,486)↓`），引擎是被点的，不是被硬键叫起来的；
- 11-20 另一台车的日志里，21:38:22 发 `0x21`，之后 **25 分钟**一次 `语音=1` 都没有；
- 同一通路的媒体硬键（`0x10` / `0x0F`）在 11-16 已被证实「写出成功、无 `0x10035` 回执」。

改为官方语音控制消息 `MSG_CMD_HU_VOICE_CONTROL (0x10066)`，载荷
`CarlifeVoiceControlRequest{command, opt}`（dex 实证两字段均 `required int32`）：
首次尝试 `command=1`、`opt=2`，两个值抽成
`CarLifeProtocol.VoiceControl.START_COMMAND / START_OPT`——实车无效只改这两个常量。

`VR_STOP`（长按 PTT 松手收尾）**仍走 `0x68008 0x22`**：`0x10066` 的「停」语义没有任何实证，
而未起识别时的 `VR_STOP` 是无害空操作。日志改成可对账的两行：

```
EVENT: 车机语音键（requestSiri 按下）→ CarLife 0x10066 语音控制（起识别）
CARLIFE: 语音控制 0x10066 command=1 opt=2 已送达（等引擎「语音=1」确认）
```

**判据是引擎自己回的 `引擎模块状态 … 语音=1`**，`已送达` 只代表 socket 写成功。

#### 二、悬浮窗权限纳入连接体检（12 项 → 13 项）

同一份日志 20:34:50.784 写着「未授予『显示在其他应用上层』」，而体检 12 项**全绿**、
界面上一个字都没提。Android 10+ 后台 `startActivity` 的通用豁免就是它，缺了 MagicOS
**静默拦掉**（不抛异常、界面不出现）——这正是「车机蓝牙都连上了，手机还停在桌面」。

- 新增 `Requirement.OVERLAY`（`Settings.canDrawOverlays`），严重度 **WARNING** 而非
  BLOCKING：手动打开 App 照样能连，只是不会自动弹前台；
- `PermissionRepair` 增 `Step.OVERLAY`：`ACTION_MANAGE_OVERLAY_PERMISSION` 带
  `package:` 直达本应用，跳不过去退列表页、再退应用详情页；「一键获取」现在能真补上。

顺带记一条 1.2.77 的实车反馈：20:19:47 车机 reset 那次出现 `PortUnreachableException`，
新代码打出发包失败现场（`wlan0 mtu=1500`）后**重开数据口重发同一包**，全程没有 `Message too long`、
音频也没被拆通路——发包容错按预期工作。

### 1.2.77 —— 2026-11-21（音频断流容错 + 自愈，正式版）

修 2026-11-21 实车（奥迪 MIB3 / 荣耀 Magic7 Pro / 1.2.74）**「音频突然没声音，必须重启才有声音」**。
本版**未实车验证**。

日志证据：17:17:14、17:27:14、17:37:14 三次 `AUDIO: UDP 发送失败 - Message too long`
（内核 `EMSGSIZE`），**间隔恰好 600 秒**，与各自音频流的起跑时间无关；同一秒视频照常送帧、
`WIFI: 状态心跳` 无任何网络事件——链路是好的，只有音频这条 UDP 发不出去。

**为什么断了回不来**：`AudioSender.sendPayload` 把单次 `IOException` 当致命错误，`dispatchPcm`
随即 `stop()` 拆掉整条音频通路（关 socket、释放编码器、`running=false`、体检线程 interrupt），
而**没有任何重建路径**。之后引擎每 10 秒推一次 PCM、每 10 秒被丢弃（`音频流已停…已丢弃`），
车机只反复重协商主屏流 `type=110`，不会顺带把音频拉起来；手动「重启音频」被
`restartPipeline` 开头的 `if (!running) return` 直接忽略。

**为什么只有 PCM 直通中招**：音频包固定 1444 B（12 RTP + 1408 PCM + 16 tag + 8 nonce），
加 IP/UDP 头 1472 B，距 1500 MTU 只剩 **28 字节**余量；AAC 一帧约 300 B，永远碰不到这条线。

四项改动：

- **发包容错**（`AudioSender.sendPayload`）：单次 `IOException` 不再致命。先打失败现场，
  再 `reopenDataSocket()` 重开数据口补发**同一个 wire**（`seq` / `timestamp` 只推进一次，
  时间轴不会重复或跳空）；连续 3 包（≈24 ms）全败才放弃数据口。`EMSGSIZE` 这类
  「这一刻发不出去」的错误重开即恢复。
- **音频自愈看门狗**（`SessionController.startAudioSelfHealWatchdog`，`ensure()` 里启动）：
  判据三件事同时成立才动手——`audioSender != null && !isRunning`（建成过又停了；
  `null` 表示本轮没勾声音，属用户意图，绝不自动重建）、`CarLifeHijack.audioDeadDrops`
  仍在涨（引擎真在推 PCM，用户暂停就不涨）、`phoneOwnsAudio && !audioInCallMode`
  （不抢车机借用的主音频）。动作走手动「重启一次」同一条补建路径，退避 1/2/3/4/5 分钟、
  上限 5 次，音频跑起来即清零；**不恢复媒体播放**（用户可能自己暂停了）。
- **手动重启不再假装**：`restartPipeline` / `restartAudioNow` 改返回 `Boolean`，发送端没在跑时
  明确报 false 并升级为整条流补建，日志从误导人的「重启音频被忽略」改成
  「发送端没在运行 → 按补建处理」。
- **失败现场诊断**：`AUDIO: 发包失败现场 —— 目标 …，包长 1444B（含 IP/UDP 头 1472B），
  本机接口 wlan0 mtu=1500 …，发送缓冲 256KB，错误=…`，一次打全，用来坐实/推翻 PMTU 假设。

配套 `CarLifeHijack` 新增 `audioDeadDrops` / `audioDeadDropAtMillis` / `resetAudioDeadDrops()`
作为自愈信号源（只在 `sender != null` 时计数，与「本轮没要声音」区分开）。

单测 **961 例 0 失败**（新增 1 例：`restartPipeline` 在未运行时返回 false）。

### 1.2.76 —— 2026-11-21（占屏保留流开关 + 资源诊断 + 蓝牙守卫收敛，正式版）

本版含 1.2.75 之后的 5 个功能提交。以下四项**均未实车验证**。

**一、车机占屏时保留视频流（实验开关，默认关）**

2026-11-21 别克 6369 日志：关掉转向后在车机上点 CarPlay，车机还屏 143ms 又夺回，
之后连续 9 轮「抢到 → 100~172ms 被夺 → 重申请」，每轮都白做一次
`TEARDOWN → SETUP → RECORD`，一帧留不住，界面永久等待。而同源的 link_plus
（别克可用）与 carvex 都**不拆流**：归属变了只改状态，画面回来补关键帧。

- 设置 →「显示」最下方新增 **车机占屏时保留视频流**，键 `keep_screen_stream_on_take`，默认 `false`，切换即时生效。
- 打开后车机占屏只置 `softHold`：**不 TEARDOWN、不停编码器、不 detach 采集**；
  归还时沿用现有 `VideoSender`，补关键帧 + 重发 `hidSetInputMode`（车机会复位 HID 输入模式，不重发则触摸静默失效）。
- 同时尊重借用：`requestUI` 到来时若车机仍借着屏（`borrowers` 非空）不再 `overrideBorrow` 硬抢，
  等它自己发 `transferType=4` 结束借用。
- 关闭即完全回到旧行为。日志：`MODE: 车机占屏策略=…`、`MODE: 车机占用主屏——保留视频流（实验开关…）`、
  `RESOURCE: 主屏归还——沿用现有视频流（实验开关），补关键帧 + 重武装 HID（N 个设备）`。

**二、资源仲裁报文一次抓全**

- `changeModes` 原有日志只打 `reasonStr` 键名，别克实测 14/14 全是空串，靠它判断抢屏原因这条路断了。
  现在每轮多打一行**完整原文**：`params` 逐层摊平，含 `resources[]` 的 `transferType`/`borrowID`/约束、
  `appStates[]` 和未知键；`/info.modes` 初始快照、`requestUI` 参数同样留原文。
- `describe()` 借用信息带身份（`借用 phoneCall@解借1000`）。
- 新增让屏/起流计时：`本轮第 N 次让屏 · 这次送流活了 Xms` / `车机占屏 Xms` / 被抢时 `本次送流 N 帧`。

**三、车机不发 0x4301 时复用上次网络信息**

四次 0x4301 的 SSID/密码/信道/地址逐字节相同（BUICK_6369），但 `lastGoodEndpoint` 只在内存里，
进程重启即丢，于是第二次连同一台车要干等 90 秒空端点窗口。

- 新增 `net/NetworkMemory.kt`：按 SSID 把 SSID/密码/信道/安全类型/端口/地址/公钥落盘到
  `shared_prefs/carplay_network.xml`，TTL 30 天、最多 5 条。
- 首帧成功送达才记录（`startFirstFrameGate`），失败不写；空端点分支先复用上次记录直接建链，
  若密码变了则清除该条并回退原流程（不会拿坏凭据反复撞墙）。
- `CURRENT_WIFI_LABEL` 收敛到 `NetworkMemory` 单一定义。10 例单测。
- **只在车机本轮没发 0x4301 时启用**；发了就用车机新数据。

**四、蓝牙守卫不再长跑**

- 旧守卫等 `iap2Ready`（完整 bring-up）才收工。别克 08:17 那轮 RFCOMM 0.4s 就连上，
  但控制会话卡在 `0x4300` ACK，`iap2Ready` 一直不来，守卫**连踢 HFP 6 次、跨 90 秒**；
  踢 HFP 会带 ACL 一起断，只会加剧抖动。
- 现改为 **RFCOMM 一连入即收工**（bmw134 的收敛结论），用 `controlConnectCount` 区分本轮新连入与
  上一轮残留，另留「连入后最多再踢 1 次」兜竞态。日志：
  `BT-GUARD: RFCOMM 已连入 → 立即收工（本次共断开 N 次）`。

**五、验证要点**

1. 打开新开关后打转向再关掉：期望画面几秒内自行恢复，`MODE: 停止屏幕流` 与 `StopHID`/`DETECT 重启` 那一串消失。
2. `BT-GUARD: …再次断开（第 N 次）` 的 N 应始终 ≤1；出现第 2 次必是 bug。
3. 对照 `changeModes 原文=` 里的 `borrowID`，确认转向影像到底用哪个借用身份。
4. 同一台车第二次连接（车机未发 0x4301）应直接出现
   `复用上次成功建链的网络信息：SSID=BUICK_6369…`，不再走 90 秒空端点等待。

正式包 14,151,205 B，sha256 `3a174926e4480537832614b48dc92af6713c5b700da5b13ccb76b76d691e2526`；960 例单测 0 失败（versionCode 10276）。

### 1.2.75 —— 2026-11-21（触摸域自适应开关，正式版）

本版只加一个**默认关闭**的开关，不改变任何既有行为。**未实车验证**。

**一、问题：分辨率设置对了，触摸还是漂**

2026-11-21 实车日志（BUICK_6369 / 通用 Cinemo / 超宽画布 1972×520）铁证：
车机画布协商完全正常（`DISPLAY: 车机 1972×520 → 流 1972×520`），但车机 HID
上报的触摸点 X 到了 **2705**、Y 到了 **555**，都超出视图。旧逻辑
`coerceIn(0, viewW-1)` 把这些点全钳到右/下边缘——日志里
`触控 ↓ (2705,509)→(1971,509)`，于是「靠右的点击全落到屏幕上，横向一路飘」。
`observedMaxX` 原本只用于每 200 条打一行诊断日志，**不参与映射**。

**二、为什么不直接改默认行为**

早先 v0.2.15 撤销过一版「二次缩放」：多数车机的上报域就等于 display 域，再缩一次
反而错位；本项修复只对「上报域 > 视图域」的车机有意义。所以做成**开关**，
由用户在现场判断。

**三、实现**

- 设置 →「显示」面板最下方新增 **触摸域自适应**，键 `adaptive_touch_domain`，默认 `false`，
  切换即时生效（不必重连）。
- 开启后按观测到的最大上报坐标把上报域线性缩到视图：`x*(viewW-1)/domain`，
  边缘点正好落在最后一像素。
- **域按手势锁定**：DOWN 时算一次，一笔拖拽内比例不变，避免中途跳变抖动。
- **顺序调整**：先记原始观测值 → 新手势锁定域 → 再换算，所以第一下点右边缘就是准的。
- 两条保护：观测上限 ≤ 视图 + 8px 视为正常（不映射）；观测上限 > 视图 × 4 视为坏帧（不映射）。
- 换车/换分辨率时 `setViewSize` 尺寸变化即清空观测与锁定域。
- 换算抽成 `input/TouchDomainMapping.kt` 纯函数，新增 7 例单测（关闭 / 余量边界 /
  现场 1972:2705 与 520:555 / 坏值防御）。

**四、用法与局限**

上车先在设置里打开开关，然后**沿屏幕最右边缘点一下**把观测域校准到真实上限
（日志打 `CARLIFE: 触摸域自适应——上报域 2705x555 → 视图 1972x520`），之后落点才准。
局限：观测域取「点过的最远点」，从没点过右边缘时域偏小，可能把 2500 压到 1971 反而偏右；
所以它只是兜底开关，不是普适自动校正。

### 1.2.74 —— 2026-11-20（车机临时借用超时自恢复 + 导航 duck 指令，正式版）

本版两处改动，**均未实车验证**。

**一、修复「先有声 → 车机暂停 → 再播一直无声」**

1.2.72 实车日志（BMW 27479 / OPPO）铁证：车机静音键或原车通话借用主音频
（`BORROWED_CONSTRAINED`）后，**85ms 就把主音频还了回来**（`AUDIO-INTENT acquired=true
主音频=手机`），却漏发 `UNBORROWED_TO_PHONE`。App 侧 `CarLifeMediaPlayback.onCarPause()`
把间接暂停门禁设成 indefinite，唯一的解除路径 `resumeMediaFromCar()` 永远等不到那个归还通知，
于是引擎后续推的 PCM 被永久丢弃——表现为「放一会自动暂停，再播就没声音」，
日志里连续两分钟每 10 秒 1880KB 全部丢弃。

修法：给 indefinite 门禁开一个**超时自恢复出口**——只有 `BORROWED_CONSTRAINED`（临时借用）
才置 `autoRelease`；超过 2 秒且资源层确认 `phoneOwnsAudio == true`（主音频已归还）时自动清门禁、
恢复放行 PCM，日志打 `CARLIFE: 车机临时借用超时且主音频已归还——自动解除暂停门禁`。
`TAKEN_PERMANENTLY`（切到原车 FM，永久接管）保持真让出、绝不自动放行，否则会与车机原生
音源双声。sink 注入时钟与 acquired 谓词便于纯 JVM 单测，新增 5 例覆盖窗口内拦 / 未归还仍拦 /
超时+归还放行 / 永久接管不放行 / 引擎侧 15 秒窗口。

**二、导航播报改发 duckAudio / unduckAudio**

以前导航提示音靠降低本机媒体音量做 duck；这台 MGU-50-J 车机上 `SET_PARAMETER volume`
返回 456、音量查询 501，duck 根本不生效。改为在 101 导航流建好后，走 **RTSP 控制连接**
向车机发 `POST /command duckAudio`（`durationMs=500, volume=-20.0`），播报结束延迟 300ms
发 `unduckAudio`（吞掉连续播报的短空档）；连续播报用 generation+ticket 取消旧恢复任务，
duck 应答丢失仍发 unduck，防永久压低。让车机自己按 Navigation 音轨处理 duck，
而不是我们压本机音量。新增 4 例单测。

上车验收：再播有声、日志出现 `自动解除暂停门禁`；切原车 FM 不双声；导航播报时看
`AIRPLAY: NAV-PROMPT duckAudio [RTSP/1.0 200 OK]` / `unduckAudio`。

### 1.2.73 —— 2026-11-20（假歌名过滤 + 语音键模块状态，正式版）

本版两处改动，**均未实车验证**。

**一、过滤保活会话的假歌名**

前台服务为防国产 ROM 冻结，维持一条 `MediaSession(this, "CarPToCarL")`，元数据写死歌名
「车机音频直通」、歌手「CarPToCarL」。这条会话会被 CarLife 引擎当成当前媒体源读回来，
经 `onMediaInfo` 进入我们的媒体信息管线——1.2.72 实车日志铁证：

```
14:12:07.128  CARLIFE: 媒体信息 song=车机音频直通 artist=CarPToCarL art=3377B
14:12:07.129  EVENT: CarLife 歌名「车机音频直通」→ 补推 iAP2 0x5001 NowPlayingUpdate
```

后果：车机歌名/歌词基线被假歌名顶掉（`latestSongMediaInfo` 一度是它，`NowPlayingSourcePolicy`
再也判不出「MediaSession 与 CarLife 是否同一首歌」），时间戳也被污染成「引擎还在推送」的假象。

`MediaListenerService` / `MediaSessionFallback` 虽已按包名过滤 MediaSession 列表，但拦不住
引擎回调这条路（读回来的是普通 `CarLifeMediaInfo`，没有包名）。新增
`carlife/KeepAliveMediaFilter.kt`，在 `CarLifeHijack.onMediaInfo` 最前端挡一次，一处覆盖全部下游。
判据是**歌名 + 歌手双条件**（大小写不敏感、去首尾空格），不会误伤真实歌曲。新增 6 例单测。

**二、语音键：module 4/6 的 0 不再回置 1**

收到 65574 模块状态后，旧代码把所有模块（含语音 4 / 麦克风 6 的 0）无条件回 98344 置 1；
引擎上报「语音=0」，我们立刻回一条把它置 1，等于压着引擎的语音态不放。参考 AuDiCar
`modulesToEnable()` 的实证改为：module 4/6 状态为 0 时排除、不回置 1，**其余模块报文逐字不变**。
同时修正 `语音模块=0` 的误导日志文案（连接初期也会出现，不能单独当「硬键被拒」证据）。

上车验收：按语音键后看 `CARLIFE: 语音模块=` 是否翻 1；歌名看车机标题栏是否还出现
「车机音频直通」。

### 1.2.72 —— 2026-11-20（媒体采样率跟随车机，正式版）

本版只改一件事：媒体音频的采样率从**写死 48k 优先**改成**跟随车机**。车机给 44.1k 就协商
44.1k、给 48k 就协商 48k，不再让 44.1k 音乐源被强制重采样到 48k。**未实车验证**。

**一、「自动」档改名「跟随车机」**

- 仍是三档（跟随车机 / 48 kHz / 44.1 kHz），向后兼容；
- 排序用的优先率 = 引擎最近一次宣告的媒体采样率（CarLife `MUSIC_PKG_INIT` field1，
  即车机 `MEDIA_SAMPLE_RATE` 协商出来的实际输出率）；从未收到宣告时退回 48k，保持旧行为；
- 车机只声明一档时本来就跟随，真正变化在**两档都声明**的场景（奥迪 `100/media = 0x8800`
  同时含 44.1k 与 48k）——以前固定先试 48k，现在按宣告值决定；
- `reorderCandidates()` 改成伴生纯函数、显式接收 `preferRate`，排序职责收敛到候选生成处，
  `SessionController` 不再二次重排。

**二、宣告采样率落盘**

建流（SETUP）发生在音乐开播之前，本次会话的格式宣告还没到，只能靠历史值。第一版只在内存里
记，App 进程一重启就丢；本版写入 `settings` 库的 `announced_media_rate_hz`：内存优先，冷启动
从库回填，`CarLifeHijack.onAudioFormat` 只记媒体通道（TTS 不记）。引擎自己的 `is48k` 本来就是
持久化偏好，这边对齐后跨重启永久跟随。

**三、验证方式与边界**

先播一次音乐让引擎宣告采样率，断开重连，日志里应出现
`AUDIO: 采样率=跟随车机（引擎最近宣告 44100Hz）——优先 44100Hz 档`，紧接着的
`AUDIO: 音频档位候选=[…]` 第一条应是 44100Hz 的档。全新安装且从未播过音乐时仍按 48k 优先，
这是预期行为。911 例单测 0 失败（其中 5 例为跟随车机新增）。

### 1.2.71 —— 2026-11-19（协议模块化重构 + 音频链路只剩一条路，正式版）

这一版没有新功能，只有**删**：把 1.2.67~1.2.70 为「顿挫」叠上去的音频补丁层，与 v1.2.70 之后的
协议模块化一起收口。目的只有一个——**让变量变少**，以后再查「音乐不对」时不必先怀疑自己加的泵。

**一、协议模块化重构（行为零变更）**

- 新增协议抽象层 `protocol/` 与聚合 `Registry`，`CarPlayModule` / `CarLifeModule` 两个门面收口
  （`3c74428` → `28bf7b9`）；
- `H264Sps` 移入 `video/`，解除 `carlife ↔ video` 的跨模块环（`9492a57`）；
- 媒体键、触摸、语音键、GPS、播放意图全部改走**能力路由**：车机没声明就不接，GPS 明确不接
  （`68b0c00` / `9df34e0` / `0268578`）；
- 数据面抽出 `VideoSink` / `AudioSink` 契约，`carlife` 不再依赖具体发送端（`c583fea`）；
- 文档收敛：正文只留 `docs/current/PROTOCOL-MODULES.md`，README 退回速览；新增 `docs/current/PROJECT-GUIDE.md`
  与 `docs/current/PROJECT-STATUS.md`（项目体检报告，`d09c853`）。

**二、音频链路删繁：混音器与定拍泵整体删除（`0c84e8c`）**

1.2.67 为「一顿一顿」引入的定拍泵、双路相加、duck、水位裁剪、空载补静音、停拍归因、混音体检，
在 1.2.70 的录音复盘之后已经变成**排查变量本身**（手机侧音频连续、停拍归因指向发包阻塞）。
本版整体删除，音频只剩一条出帧路径：**PCM 到齐一帧（352 样本）就封包发走**。
媒体档位改为 **PCM 优先、AAC 仅兜底**（直通不编码）；奥迪仍走 `100/media` PCM 48k 立体声，
宝马没有 PCM 位，只能落到 `102/media` AAC-LC 44.1k。

代价是刻意保留的：源头不推 PCM 就不发包，车机 jitter buffer 会排空，恢复瞬间可能卡一下——
补静音帧正是被删掉的那一部分。

**三、导航播报改投 `101 AltAudio / default`（`0c84e8c`）**

真 CarPlay 的导航提示音本来就走这条 alt audio 通道，车机按提示音处理、要不要压低媒体由它决定，
发送端不再混音。该档建不起来（车机未声明 / SETUP 被拒 / 发送端起不来）时**导航无声、媒体不受影响**，
日志写明原因，**绝不回落到媒体流**——那等于把删掉的混音偷偷加回来。设置里「导航播报通道」一行与
`NavAudioRoute` 枚举（含 1.2.58 已证伪、会以 400 弄死整条会话的 `alert` 档）一并删除。

**四、`101/default` 支持单声道 PCM（`b91439d`）**

复盘 11-19 的 `/info`：奥迪 `101/default` 位图是 `0x40004400`（bit30 Opus 48k mono +
bit14 PCM 48k mono + bit10 PCM 44.1k mono），**一个立体声位都没有**；此前只认 bit15/bit11
两个立体声位，所以这条「唯一没试过的新路」其实卡在格式位、而不是通路上。

- `AudioProfile` 增加 `channels`（默认 2，放在参数表末尾，不打乱既有位置参数调用）；
- 新增 `PCM 48k 单声道`（`1<<14`）/`PCM 44.1k 单声道`（`1<<10`）两个格式位，
  `audioProfileForType` 的优先级表改为「101 全组合 → 100 全组合，每档内立体声先于单声道」；
- `AudioSender` 的包长、采集掩码、AAC 编码器、自检解码全部跟着声道数走（单声道 704B / 立体声 1408B）；
- `alignPcm` 增加立体声→单声道下混（左右平均；直接丢一边会让只在一侧的音源消失）。

宝马 `101/default` 只有 `0x01000000`（AAC-ELD 44.1k 立体声），项目没有 ELD 编码器，所以
**这条通道在宝马上仍然建不起来、导航无声**——这是协议侧事实，不是本版能修的。

**五、音频配置守卫收紧（`29a65ca`）**

现场（11-19 22:00）：车机已经在推流，日志里仍反复出现 HFP/A2DP `CONNECTING → DISCONNECTED`。
原守卫只在循环头看退出条件，而一次 `connectedNames()` + `disconnectAddress()` 往返要 1~2 秒，
这几百毫秒里首帧/端点可能已经就绪，守卫仍把刚连上的配置文件掐一次。改为 `AudioGuardGate`
纯逻辑判定：会话已激活时连线程都不起（只记一行跳过原因）、断开动作前二次确认，收工/中断/超时
都带原因与断开次数。

**六、验证与诚实边界**

906 例单测 0 失败。**导航走 `101/default` 单声道、直通不再补静音、守卫收紧，三项均未实车验证**。
上车后先看这几行：`AUDIO: 音频档位候选=[…]`（第一条即实际 SETUP 成功那条）、
`AUDIO: 已启动直通模式（… 通路=t100/PCM，目标 48000Hz 立体声）`、
`AUDIO: 导航流（101/default）→ …`（失败时后面直接写原因）。

### 1.2.70 —— 2026-11-18（音频顿挫两处修复 + 媒体采样率两端对齐，正式版）

本次发布聚焦「连接播放一段时间后概率一顿一顿」的排查与修复，核心结论是**手机侧音频本身
完全连续**（2 分钟录音逐 20ms 分析零空洞），顿挫由两处独立的发送端问题造成，均已修复。

**一、非阻塞发包：消除 700ms 级发送阻塞**

真机日志的停拍归因给出铁证：`停拍 791ms —— park 0 / 混音 5 / 发包 785ms；GC +0、CPU +17ms`
——墙钟走了 791ms 但线程几乎没耗 CPU，只可能是阻塞在内核 `DatagramSocket.send()`：车机暂停或
网络拥塞时内核发送缓冲填满，`sendto()` 一直阻塞，把整个音频定拍泵线程拖住，后续帧全部挤在一起
补，听感即顿挫。数据口 6000 改回**非阻塞 `DatagramChannel`**（`configureBlocking(false)`），缓冲满
时 `write()` 返回 0 就丢这一包（实时音频晚到无意义），立即继续泵，车机恢复后自然续发；
RTP 序号/时间戳仍推进。同步口 6011 保持阻塞式（每秒 1 包不会满，且依赖 ICMP 判断端口监听）。
体检行新增「缓冲满主动丢 N 包」，与链路上丢包区分。此修复曾在 1.2.63 引入、当晚回滚，本次经
日志证据重新确认为真凶后郑重应用（commit `6724df7`）。

**二、媒体采样率三档选项（自动 / 48kHz / 44.1kHz）**

解包 `carlife.apk` 反编译证实：CarLife 引擎的媒体 PCM 采样率**不是恒定的 48k**，而是运行时由
车机下发的 `MEDIA_SAMPLE_RATE` featureConfig 与持久化 `is48k` 偏好决定（48k 与 44.1k 都会出现；
实车日志 26 条全 44100Hz）。此前写死的「48K 优先」建立在一条已不存在的 48000Hz 日志上，在
44.1k 源上反而引入重采样。本次新增设置项，通过 98386 featureConfig 直接向引擎宣告目标采样率，
并让 `audioCandidates` 优先协商同率档，两端对齐零重采样。默认「自动」完全保持旧行为。
界面 `audioTag` 实时显示引擎源率与车机协商率，不等时标注「重采样」，便于实车核对。

**三、诊断结论（诚实边界）**

录音与体检一致证明手机发出音频连续、发包均匀、车机按实时消费，**卡顿不在手机端**。此前怀疑的
Wi-Fi 扫描丢包被 WinPlay diagnostics 的零丢包数据推翻；WinPlay 接收端每 10 秒一次的 682ms
`ptsGapMs` 重锚是接收端行为，本次未改接收端。未实车验证本版是否彻底消除听感顿挫。
900 例单测 0 失败。版本号唯一来源仍是 `app/build.gradle.kts` 顶部 `appVersionName`。

### 1.2.62 —— 2026-11-17（找回 1.2.50 的三档连接容错，正式版）

本次发布把 `1.2.60` / `1.2.61` 两个只做过本地提交与测试包的版本一起发出，核心是查清并修掉
「1.2.50 能稳定连、之后就越发连不上」的版本退化。

**一、根因：`isCinemoStack` 判据收紧误伤了连接容错**

1.2.53（`4e42a0d`）为了纠正「宝马 MGU-81 只是把 HID 中间件换成 `CinemoHIDComponent`、
协议栈本身不是通用系」这个归类，把判据从「0x1D01 报文体出现 Cinemo」收紧成
「**全部**传输组件名都含 Cinemo 且 ≥2」。归类本身没错，但漏算了一件事：
`cinemoStack` 这个开关的**全部读取点都是连接容错**——

- `preferDualAvailability`（`Iap2SenderSession:569`）：`0x4300` 优先发双标识体还是单标识体；
- `AvailabilityRetryBudget.fastRetryNanos`（`:840/:894`）：ACK 宽限 90 秒还是 45 秒；
- `inlineReauthentication = !cinemoStack`（`:815`）：拆链前当场重认证还是把时间全留给等待。

没有任何 HID 消费者读它（HID 画像走独立的 `HidDescriptorSummary`）。所以判据一收紧，
MGU-81 的三档容错被一次性拿掉。

**二、证据：同机同车的跨版本日志**

`CarPToCarL-log-20261116-172207-all.txt`（vivo V2337A + BMW MGU-81，日志跨多个版本）：

| 时段 | 版本 | 0x4300 形态 | 入网成功 | RECORD 成功 |
| ---- | ---- | ----------- | -------- | ----------- |
| 21 时 | 1.2.50 | 双标识 31 次 | 5 次 | 9 次 |
| 17 时 | 1.2.53 | 单标识 7 次 | 1 次 | 14 次 |

17 时段只入网 1 次却 RECORD 14 次，紧跟着全是 `control EOF` / `SocketException` /
`视频通道终止`——症状是**连上后被反复掐断**，而不是单纯连不上。
`CarPToCarL-log-20261117-075705-all.txt`（1.2.60）里 11 次 `0x4300` **全部**是单标识体，
8 个 GATE 会话中 6 个卡在热点入网（`15s + 20s` 宽限 > 车机 22–26s 耐心）。

顺带排除三个假设：PR25 只改拿码流之后的视频层，与建链无关；1.2.51 的「入网不再拆网络」
在日志里新增的 `已有一条可用网络` 一次都没出现（每轮仍走旧 `release()`）；15s+20s 宽限
`git blame` 显示 11-08 就有，不是 1.2.50 之后的回归。

**三、改动**

`Iap2SenderSession.isCinemoStack` 判据回退到「manufacturer 含 General Motors，或 0x1D01
整段报文体出现 Cinemo（不区分大小写）」。凡带 Cinemo 组件的车都给足三档容错。
`CinemoStackDetectionTest` 两个 BMW 用例的期望同步改为命中。
`transportComponentNames()` 保留作日志诊断工具，不再参与栈判定。

**四、随版带出（此前只做过本地测试包）**

- **1.2.60**：98311 门禁加 ACK 超时逃生——不回 98386 的引擎不再永久黑屏。
- **1.2.61**：恢复 `0x10035` 媒体解析、接通 `0x10036` 进度。

全量 **884 例单测 0 失败**；APK 14,060,677 B（14.1 MB），sha256
`abb9ff710b3761aaaca492ed1bcc1cb80c8700d62fa34bc996e3ab6c7bd1f743`。

**五、验收口径**：下次上车重点看 `iap2 0x4300 报文体形态` 是否回到
`新版双标识体…通用系 Cinemo：双标识优先`，以及入网成功率和会话稳定时长。
本次改动**未实车验证**。

### 1.2.59 —— 2026-11-16（方控切歌恢复 + 拆掉会掉线的 alert 导航流 + 混音不再积压成固定延迟，正式版）

本次发布把 1.2.54 之后的**四个**提交一起发出（其中 `1.2.55` / `1.2.57` / `1.2.58` 只做过
本地提交与测试包，没有单独发版；`1.2.56` 是投屏邀请方案，实机证伪后整块还原，**该号作废不复用**）。

**一、1.2.57 —— 方控切歌恢复（1.2.42 引入的退化）**

`SessionController.dispatchMediaKey()` 在 `956307c`（1.2.42）被插了一层：

```kotlin
if (CarLifeHijack.sendMediaKey(keyCode)) return
```

`sendMediaKey` 对 NEXT/PREVIOUS 调 `client.sendHardKeyCode()`，返回值只表示 **socket 写成功**，
却被当成「已接管」直接 `return`，于是第三层兜底 `AudioManager.dispatchMediaKeyEvent`（系统内部
广播，交给持有媒体焦点的音乐 App，**不需要通知使用权**）永远轮不到。

而这台手机上「直投 `transportControls`」从来就没成功过：荣耀 MagicOS 只认设置页手动关→开
通知使用权，`requestRebind()` 无效，每轮日志都有 `MEDIA: ⚠ 通知使用权已授权但系统始终没绑定
监听器`。三条路全灭，方控按了像没按。旧版（≤1.2.41）能用的唯一原因就是最后那条兜底。

实车证据（2026-11-16 日志）：9 次 `CARLIFE: 车机硬键 0x10/0x0F` 之后，**没有任何 `0x10035`
媒体信息、没有新的音频格式宣告、PCM 电平也不变** → 引擎收到硬键但不执行。

改法：新增 `input/MediaKeyRoute.carLifeHardKeyTakes()` 白名单，**只有播放/暂停类**（PLAY /
PAUSE / PLAY_PAUSE / STOP）允许走 CarLife 硬键（保留 1.2.42 的原意「未授通知使用权时车机按
暂停也要真停住」），切歌一律回到系统焦点路由；并新增
`MEDIA: 直投未生效 → 系统焦点路由 下一曲` 作为「按键最终落到哪」的唯一凭据——
以前只能靠「是否出现 `CARLIFE: 车机硬键`」反推。`CarLifeHijack.sendMediaKey` 的注释也写明
返回值语义：**报文写出成功 ≠ 引擎执行**，调用方不得拿它做前置门禁。

**二、1.2.58 —— 移除 alert 导航独立流（它的代价是掉线）**

1.2.47 的「导航播报可选独立流」一直标着「未实车验证」。2026-11-16 AUDI 4260（DELPHI）四轮
会话两两对照，结论很干脆：

| 导航播报通道 | 第二条流 | 结果 |
|---|---|---|
| alert | SETUP 返回 **400 ×3**（含补 `ct/sr` 重试）| 77ms 后车机 reset 事件通道 → 视频 `ECONNREFUSED` → 控制通道关闭 → RECORD 失败 → 蓝牙 iAP2 断开 |
| speechRecognition | 位图 `(100,0x20000040)` 无 PCM/AAC → 不建流 | 稳定 51s，手动断开 |
| 混音 | 静默返回，不建流 | 稳定 36s 以上 |

主音频 `t102/media AAC 48k` SETUP **200**、`dataPort=6000` 之后 71ms 发出
`t100/alert/0x8000 PCM` 的 SETUP 被回 400，车机把这次非法 SETUP 当作**会话级致命错误**，
并不只是忽略那一条流。所以这个选项的代价不是「不生效」而是**掉线**，不能留在界面上让人误点。

改法：`NavAudioRoute` 删掉 `ALERT`，只剩 `MIX` / `SPEECH`，循环变两档；
**老版本存下的 `"ALERT"` 会经 `parse()` 回落成 `MIX`**——升级即自动修好，代码里再无任何
路径能建出那条流（`removedAlertValueFallsBackToMix` / `alertIsGone` 两例守住）。

附带查清：本车机 `/info` 的 9 条 `audioFormats` 里，位图含 PCM 48k（bit15）的只有
`media(100)` `0x8800`、`alert(100)` `0x40008800`、`compatibility(100)` `0x8854` 三条；
`default` / `telephony` / `speechRecognition` / `media(102, AAC)` 全部不含 PCM。
协议里没有 `navigation` 档，**「导航单独成流」在这台车上已无可用档**。`compatibility(100)`
是唯一没试过的候选，但要试必须先加「本车机不收第二条流」的失败记忆，否则每重连一次断一次。

**三、1.2.59 —— 混音环形缓冲加目标水位**

`AudioMixer` 两路各有 500ms 环形缓冲，但只有「容量到了才丢最旧」这一条策略：
**500ms 只是容量上限，不构成延迟上限**。引擎在会话开局常一次性推一大段（它自己的解码缓冲），
水位直接顶到 500ms，之后「推多少读多少」，水位**长期停在 500ms** 不变——积压就变成了
**恒定 500ms 的音频延迟**（导航说「前方右转」永远比路口晚半秒），而且任何一次泵抖动都会在
满水位上直接丢掉一整段最旧的音乐，诊断里只看到 `droppedBytes` 在涨，看不到「积压多少毫秒」。

改法：`mediaTargetMillis`（默认 150ms）+ `Ring.trimTo()`，每帧混音**读样本之前**把媒体路
裁到目标水位；丢弃按 `bytesPerSample`（4 字节，16bit 立体声）对齐，绝不从半个样本 / 半个
声道开始读，否则左右声道互换、波形错位成噪声。**只裁媒体路，播报路一字节不动**——TTS 是
有语义的整段，裁头就是缺字，宁可晚也不能少一句，播报侧只加观测。

`AUDIO: 混音体检` 因此多一段：`水位 媒体 Nms / 播报 Nms（为压延迟裁掉 NKB 最旧的媒体）`。
判读口径：媒体水位稳定在 ~150ms = 控制生效（延迟从 500 降到 150）；仍停在 480~500ms =
控制没走到这条路上；播报水位顶到 ~500ms = TTS 在排队，那是另一件事。

**四、1.2.55 —— 音质三项**

AAC 256kbps、混音软限幅（−0.9dBFS）、三次插值重采样。这一版只做过本地提交，随本次一起发出。

**五、验证与待办**

876 例单元测试 0 失败（新增 `MediaKeyRouteTest` 4 例、`AudioMixerTest` 3 例、
`NavAudioRouteTest` 2 例）。**以上三处改动均未实车验证**，上车后看这几行：

- 方控切歌：应出现 `MEDIA: 直投未生效 → 系统焦点路由 下一曲`，且 `CARLIFE: 车机硬键 0x10/0x0F`
  **不再出现**；若那行出现后仍不切歌，问题才转到「谁持有媒体焦点」。
- 导航播报：设置里只剩「混音 / 语音识别」两档，旧值自动变混音。
- 音频延迟：`混音体检` 的 `水位 媒体` 应从 ~500ms 降到 ~150ms。

### 1.2.54 —— 2026-11-16（连上了没声音：路由层一道恒 false 的门禁把媒体 PCM 全丢了）

**起因**：1.2.52 / 1.2.53 两版都反馈「还是没声音」。175121 这份日志（宝马 G38，
`CarLife` 劫持画面 + PCM 直通，17:36:48 建音频流后连续 15 分钟）里，手机侧一切正常，
车机喇叭全程静音。

**一、手机侧四个环节全部正常**

```
CARLIFE: 音频直通 216 包 / 864KB / 1411kbps · 电平 98%（非零 99%）   ← 每 5 秒，15 分钟不断
AUDIO: 链路体检 t102/AAC_LC —— 近 30.0s 送 1291 包、44057 样本/秒（声明 44100，差 -0.10%）
AUDIO: 链路体检 —— 锚点 30 个全部送达                                ← controlPort 6011 在监听
AIRPLAY: feedback.stream[0] type=102 sr=44297 sampleTime=1021952     ← 44.1k 实时推进
```

**二、真正说明问题的是「混音体检」那一行**

```
AUDIO: 混音体检 —— 本窗口 1292 帧 / 44091 样本每秒；媒体 0% / 播报 0%
```

泵每 30 秒产出 1292 帧（≈43 帧/秒，一帧不少），但**没有任何一帧拿到媒体 PCM**。
`AudioMixer.mixNextFrame` 缺样本时按 0 计（等价补静音），于是整条流是「满速静音」：
帧数、字节数、RTP 时间戳、锚点全都正常，车机也照常解码播放——放的是静音。

**三、根因：`sink !== audioSink` 对媒体路恒为 false**

1.2.52 为了拆掉「无超时的硬门禁」，把 `CarLifeHijack.routeAudio()` 里的

```kotlin
forwardingAllowed = sink !== audioSink || mediaPlayback.canForwardPcm
```

改成了

```kotlin
forwardingAllowed = sink !== audioSink
```

本意是「媒体通道不再被状态机硬拦」，但媒体通道的 sink **就是** `audioSink`，这个表达式
对媒体路恒为 `false`；播报通道（9241）的 sink 不是 `audioSink`，反而恒为 `true`。
于是 `CarLifeAudioSink.write()` 的第一道门

```kotlin
if (!forwardingAllowed) { countDroppedWhenPaused(); return }
```

把媒体 PCM 100% 丢弃——状态机再正确也发不出声。而且这一路计的就是那句每 30 秒一条的
`暂停期间丢弃 1292 包 PCM`：数字恰好等于一个整窗口的到达量，看着像「会话状态被误判成
暂停」，实际是路由层全丢。

**四、三个把人带偏的假证据**

- `音频直通 … 电平 98%（非零 99%）`：`sampleLevel()` 与 `packets++` 都在门禁**之前**，
  有电平、有包数，不等于有声音送出去
- `已停止（共发 5242 包 / 3037KB）`：AAC-LC 是 192kbps **CBR**，静音帧同样 557B/帧
  （本场首帧日志正好 `557B`），所以字节数完全说明不了有没有内容
- `/feedback` 的 `sampleTime`：只证明流在跑、车机在消费时间轴，不证明内容不是静音

**五、修改**

- `forwardingAllowed = true`：暂停语义全部交给 sink 内部（车机侧暂停无限期、引擎侧暂停
  15 秒窗口），路由层不再放任何门禁；播报路本来就不参与暂停（`dropWhenPaused = false`）
- 两条丢弃路径分开打原因：`丢弃 N 包 PCM（原因：调用方禁止转发…／车机侧暂停…）`，
  下次一眼能定位是哪道门，不再共用「说明会话状态被误判」这一句
- `stop()` 一并复位 `playbackPaused`：只清 `pausedSince` 而留着 `playbackPaused = true`，
  会让 `shouldDropPaused()` 命中 `since == 0 → 丢弃` 的早返回——永久丢包且**一条日志都不打**

**六、验收口径**

装上后看两行就够：`混音体检` 的 `媒体` 应从 `0%` 变成接近 `100%`；`丢弃 N 包 PCM`
应消失。若 `媒体` 上来了却仍然没声，问题就不在这条链路（车机侧解码/音量），这两行足以区分。

### 1.2.53 —— 2026-11-16（宝马 MGU-81 方向盘媒体键：这台车没有媒体键 HID 设备，先把证据补齐）

**起因**：G38 的位图 bug 修完之后，用户在同一批日志里指出「上两份日志也一样，方向盘切歌没反应」，
其中 075846 那份是宝马 **MGU-81**（iD8 系，无线 CarPlay）。

**一、日志先把「没有报文」这件事说死**

`EVENT:` 共 411 条，其中 HID 报告**全部**来自 `uuid=1`（触摸，单指绝对坐标）；`uuid=0`
（`HardKeyInputDescriptor`）在整个日志里 **0 条**——没有 `EVENT: 其他 HID 报告`、没有
`EVENT: HID 报告 … 映射不到 usage`、没有 `EVENT: 车机媒体键`。也就是说不是「收到了解不出来」，
而是**一条都没收到**。

**二、解码 `/info` 描述符，才知道这台车压根没有媒体键设备**

```
hidDescriptor[0] 62B  05 0d 09 04 …  → Digitizer 触摸（TipSwitch + X/Y）
hidDescriptor[1] 78B  05 01 09 08 …  → iDrive 控制器：
                         Button 1 + Consumer 0x0224(返回) + X/Y + Wheel(0x38)
```

78 字节里**没有一个** `0xB0/0xB1/0xB5/0xB6/0xCF` 这类媒体键 Usage。对照同一天的 G38 日志，
它给了 4 个设备，其中 31B 的 `ButtonInput` 是 `09 b5 09 b6 09 b0 … 81 02` 的 Consumer 位图
——1.2.52 修的就是那一个。

**三、iAP2 那条路也没开**

车机在 `0x1D01` 里声明「会发 `0x6800` StartHID / `0x6802` AccessoryHIDReport / `0x6803` StopHID」，
传输组件里还专门有一个 `CinemoHIDComponent`。隧道链路的 `0x1D00 → 0x1D01 → 0x1D02 → 0xAA00..0xAA05`
与问候全部走通，但车机整场只主动发过 `0xae00 StartPowerUpdates`（我们还当「未处理的 CSM」丢了），
**StartHID 一次没发** → 没有 HID 描述符、没有 `0x6802` 报告。

结论：MGU-81 上「方向盘切歌没反应」不是解析问题，是**车载侧不给报文**。两条已知通路都空的时候，
再改我们的位图/下标语义都是空转。

**四、本版做的事：把证据做成一行行日志**

| 新增日志 | 回答什么问题 |
| ---- | ---- |
| `AIRPLAY: hidDevices[i] uuid=… name=… → 触摸/媒体键(0xb5 下一首…)/旋钮/电话键` | 这台车声明了哪些 HID 设备、各自能承载什么 |
| `AIRPLAY: ⚠ HID 无媒体键设备 —— 方向盘切歌只能靠 iAP2 0x6800/0x6802` | 一眼看出「这台车没有 AirPlay 媒体键通路」 |
| `EVENT: HID 报告首次来自 uuid=X → <画像>` | 哪个设备真的在说话（每种一次，不刷屏） |
| `EVENT: HID 体检 —— 声明 N 个设备（uuid=1:340条 uuid=0:0条）；从没发过报告=0` | 首帧后 12 秒一次性给出「谁说话、谁沉默」 |
| `EVENT: 车机命令 type=…（本轮首次出现，params 键=…）` | 车机到底下发过哪些命令类型（未知 type 不再静默） |
| `EVENT: ⚠ 车机拒绝命令 [RTSP/1.0 4xx]` | `hidSetInputMode` 是发后不管，被拒时以前完全看不出来 |

描述符画像由新增的 `input/HidDescriptorSummary` 提供（页 + Usage + Array/Variable 位），
不按车机型号或 uuid 写死。

**五、顺手修掉一个真 bug：MGU-81 被误判成通用系 Cinemo 栈**

`isCinemoStack` 原判据是「`0x1D01` 整段报文体里含 `Cinemo` 就算通用系」。MGU-81 的传输组件是
`BMW 42056` / `BMW 42056 Wifi` / **`CinemoHIDComponent`**——BMW 只是把媒体/HID 中间件换成了
Cinemo 的组件，栈本身是 BMW 自己的。误判的代价很具体：它会拿到通用系那套 0x4300 双标识报文体、
90 秒可用性宽限，以及「拆链前不重跑识别+MFi」——而实测 MGU-81 的 0x4300 是正常 ACK、走标准
无线 CarPlay 流程。

改成「**全部**传输组件名都含 `Cinemo`（且至少两个组件）」，厂商名含 `General Motors` 仍然直接命中
（别克 E2LB / 凯迪拉克 CT5 照旧）。

**六、单测**

866 例 0 失败（+13：`HidDescriptorSummaryTest` 8 例，用 MGU-81/G38/奥迪三套真实描述符逐字节锁定
「触摸 / 旋钮 / 位图媒体键 / 数组媒体键」；`CinemoStackDetectionTest` 5 例，锁住「混着 Cinemo 组件的
宝马不算通用系」）。

### 1.2.52 —— 2026-11-16（CarLife 引擎发过 PAUSE 之后永久静音：放行闸门被锁死且没有超时，正式版）

**起因**：用户反馈两份日志都没声音——「第一份 10 分钟后没声音」「第二份切换挡位之后直接没声音」。

**一、手机侧没有停发，声音是自己被丢掉的**

第二份（084753）里，CarLife 引擎的电平与混音泵的发送量背道而驰：

```
CARLIFE: 音频直通 216 包 / 864KB / 1411kbps · 电平 98%（非零 98%）
AUDIO: 混音体检 —— 本窗口 1291 帧；媒体 0% / 播报 0%
CARLIFE: 暂停期间丢弃 1293 包 PCM
```

从 `08:43:53` 到 `08:47:31`，每 30 秒恰好丢 1292~1293 包（正好是 30 秒的全部音频），
4 分多钟一声不响。锚点 30 个全部送达、RTP 时间戳按实时推进——链路和发包都没问题。

**二、真凶：引擎的起播序列里带 PAUSE，却不补 RESUME**

```
[08:43:16.403] 媒体 暂停（0x30003）
[08:43:16.404] 媒体 音频格式宣告（INIT）
[08:43:16.404] 媒体 停止（0x30002）
[08:43:16.404] 媒体 音频格式宣告（INIT）
之后           一直推裸 PCM，从不补 0x30004 RESUME
```

`CarLifeMediaPlayback` 遇到 `PAUSE` 在「已持有焦点」时把 `eligible` 置 false，而
`INITIALIZED` 分支又没复位它 → `canForwardPcm = sessionPlaying != false && !sourcePaused`
永久为 false。更糟的是 `routeAudio` 里 `forwardingAllowed = canForwardPcm` 是**没有超时**的
硬门禁，绕过了 sink 内部 `PAUSE_DROP_WINDOW_MS`（15 秒）的「到点自动放行」——状态机一卡住
就是永久静音，连兜底都没有。1.2.46 那次只修了 sink 内部的软窗口，管不到这道硬门禁。

**三、改法**

- 新增 `pausedByCar`，把两种暂停分开：**车机侧**（`onCarPause` / `FOCUS_RELEASED`：接管主音频、
  静音借用、切到 FM）必须等车机还回来；**引擎/应用侧**（`PAUSE` / MediaSession 暂停）允许自愈。
- `INITIALIZED` 在 `focused == true && !pausedByCar` 时复位 `sourcePaused` / `eligible`，
  让引擎的 `INIT + PCM` 自己恢复，不必等那个永远不来的 `RESUME`。
- MediaSession 由暂停转播放（用户点播放）时直接恢复授权，不必再等一次 `FOCUS_GAINED`
  ——引擎起播路径根本不发焦点事件。
- `CarLifeAudioSink.setPlaybackPaused(paused, indefinite)`：车机侧暂停永久拦，引擎侧暂停
  仍按 15 秒窗口放行（宁可重复播放几秒，也不要永久没声音）。
- `routeAudio` 的硬门禁只保留「播报通道永不受媒体暂停影响」，媒体通道交给 sink 的窗口裁决。

「车机切 FM 后不被引擎残留 PCM 抢回音源」的语义靠 `pausedByCar` 保住，原有测试
`car pause does not reclaim native radio` 保持通过。

**四、另一份日志（083652）不是 bug**

那份的「10 分钟后没声音」是播放器真的处于暂停态：三段静音每次都能对上
`RESOURCE: 车机接管/静音借用主音频（TAKEN_PERMANENTLY）`（按设计发硬键 `0x20` 暂停）
或屏幕上点过暂停，且每次点播放立刻恢复；静音期间引擎推的就是 `电平 0%（非零 0%）`
——真静音，不是被我们丢掉的。

**五、顺带修好方向盘切歌**

用户同时反馈「方向盘切歌没反应」。三份日志里，宝马 G38 NBT Evo（`BMW 94841` / `G38-NBTEvo-0716`）
的 `/info` 给了四个 HID 设备，其中 `ButtonInput` 的描述符是**位图**语义：

```
05 0c 09 01 a1 01  05 0c  09 b5  09 b6  09 b0
75 01 95 03 81 02              ← 3 bit 位图：bit0=下一首 0xB5、bit1=上一首 0xB6、bit2=播放 0xB0
```

而事件通道的解析用的是 `usageFor()`，它只对 **Array** 语义成立（字节值是 usages 下标）；
位图语义下直接把整个字节当 Usage ID，于是：

```
[08:26:13.592] EVENT: 车机媒体键 未知(0x01)（uuid=618ec76a… usage=0x01）无对应 Android 键，忽略
[08:27:48.301] EVENT: 车机媒体键 未知(0x04)（uuid=618ec76a… usage=0x04）无对应 Android 键，忽略
```

`0x01`/`0x02`/`0x04` 正是那三个 bit，7 次 / 19 次按键一次都没生效。改用同一文件里本来就有的
`usagesFor()`（按描述符位映射展开）后，`0x01 → 下一首`、`0x02 → 上一首`、`0x04 → 播放`。
iAP2 `0x6801` 那条通路一直用的是 `usagesFor`，所以只有 AirPlay 事件通道这一条受影响。

**另一台（MGU-81 / iD8.5）不是同一个原因**：它的 HID 设备只有 `TouchInputDescriptor` 与
`HardKeyInputDescriptor`，后者只声明了 `Button 1` + `AC Back` + `Wheel`，**没有媒体键 usage**；
整份日志里连一条 `EVENT: 其他 HID 报告` 都没有，说明车机压根没把方向盘按键发上来
（iAP2 侧也只有 `0x1D01/0xAA0x/0xAE00`，从未出现 `0x6800 StartHID` 或 `0x5000` 订阅）。
这一项本版**未修**，需要在该车上按方向盘时再抓一份日志定位。

单测 **853 例 0 失败**（新增 2 例：G38 ButtonInput 位图三个键）。

### 1.2.51 —— 2026-11-15（「连上了还说正在加入热点」+ 入网不再拆掉能用的网络；合并 PR #25 视频保活，正式版）

**起因**：用户反馈「App 显示等待加入车机热点，但其实已经连上了」，出现在 1.2.46 / 1.2.48 / 1.2.50。

**一、先排除「版本回归」**

`net/` 与 `session/` 两个目录自 1.2.45 起**没有任何改动**（`git diff --stat ccc5c21..HEAD -- .../net .../session`
为空），1.2.46 只动过 `AudioMixer` / `AudioSender`。所以这是**一直存在**的时序问题，只是被这几次
采样撞上，不是某版改坏的。

**二、现场（2026-11-15 21:34 / 21:37 日志）**

```
[21:34:35.131] WIFI 复用判定：手机上没有任何 WiFi 网络 → 重新入网
[21:34:35.249] >>> 以应用专属网络加入 "DIRECT-BMW 42056"
[21:34:35.885] WIFI: onLost → wifi=[]                       ← 本来好好的 .106 被自己拆了
[21:34:41.416] WIFI: onAvailable → wifi=[wlan0/172.16.222.105]
[21:34:47.666] WIFI: 应用专属网络加入未成功（Unavailable）
```

网络 21:34:41 就通了，入网流程到 21:34:47 才结束——**这 6 秒里英雄卡写的还是「正在加入车机热点」**。
21:37:42–44 那轮更极端：`onAvailable` 之后车机的 ctrl 邀请（`CTRL: ✓ 车机 ctrl 邀请`）已经打进来，
入网那一轮仍在收尾。而 `WifiJoinGate` 的等待分支最长要等到 `15 + 20 + 5 = 40 秒`，
这句话挂着的时间里网络早就通透了。

**三、改了三处**

1. **不再拆掉已经能用的网络**（`WifiCarPlayConnector.joinCarPlayNetwork`）：函数第一行原本是
   `release()`，先拆后建。现在手上有可用网络就先留着，新网络真的到位再换；请求失败 / 超时 / 取消
   时由 `restoreOrRelease` 把原来那条原样还回去（含断线监听），不再留一个空绑定让整条会话断网。
2. **网络一就绪就改口**（新增 `onReady`）：`onAvailable` 与 `onLinkPropertiesChanged` 各试一次，
   `linkReady()`（拿到地址）才算就绪。会话层接到回调立刻把文案换成
   「已连上车机热点（172.16.222.105），正在等车机应答…」，并留一行
   `WIFI: 网络已就绪 "…"（IP=…）——文案切到「已连上」`。
3. **文案读取时再做一次事实校正**（`phaseHint` 改成带 getter 的属性，判据来自 `net/HotspotHint`）：
   只要文案还写着「正在加入车机热点」而当前网络确实可用，读出来就是「已连上」。这样英雄卡、
   通知栏两条消费路径一起覆盖，不必逐个分支去补。
   判据必须**同时**含「正在」与「加入车机热点」——否则「未能加入车机热点——下一轮连接会自动再试」
   这种失败结论也会被改成「已连上」（这个 bug 是单测当场抓到的）。

**四、合并社区 PR #25**（作者 `jackjinke`，commit `4d9fbde`）

CarLife 劫持推流时，源侧换一轮（引擎掉线重连、编码器重建、车机借走主屏几十秒后归还）画面会停在
最后一帧、整条视频流停摆。改动三条：源重启空窗期不再清 `configSent`（继续用缓存 IDR 保活，
新 IDR 到达时原子刷新 VideoConfig）；带 SPS 的新 IDR 重置 `VideoDeliveryGate` 时间戳基线
（否则重建后 PTS 回退会被判成「排队延迟 >1500ms」丢 P 帧）；98311 统一受「版本匹配 + 98386 已确认」
门禁约束。`VideoConfig` 声明尺寸改取 SPS 裁剪后的 visible 尺寸，SPS 解析统一到 `H264Sps`。
**这部分视频侧改动尚未实车验证**——作者在 1.2.41 的三 PR 集成版上做过宝马 iD8 实车测试，
上游后续改动不等同于验证过。

**五、诊断关键词**

- `WIFI: 网络已就绪 "…"（IP=…）——文案切到「已连上」` → 文案不再滞后
- `WIFI: 已有一条可用网络（…）——入网期间先留着` → 不再先拆后建
- `WIFI: 本轮入网未成——把原来那条可用网络还回去` → 失败也会保住网络
- 视频侧：借屏归还应自己恢复；`VIDEO: 丢弃一帧（config 尚未发送）` 不再连刷

单测 **848 例 0 失败**（新增 5 例 `HotspotHintTest`，PR 自带 4 例视频回归）。

### 1.2.50 —— 2026-11-15（车机歌词滚到一半不动：封面编号 churn + 发后不管的帧顶死发送窗口，正式版）

**起因**：奥迪 MIB3 上听歌，车机标题栏的逐行歌词播了一会儿就停住不再变。

**一、先排除「手机停止推送」**

日志里网易云把**逐行歌词写进 MediaSession 的 `title`**，App 原样塞进 `0x5001` 的 title，
所以车机标题栏滚的就是歌词。整份日志里歌词行一共 20 条、时间从 18:04:45 一直到
**18:06:57**（导出前 7 秒），推送链路一次都没断：

```
18:04:45.191 MEDIA: 街道上人来人往 我手心里的空荡 - 嗜好（LIVE） - 网易音乐人/颜人中 playing=true
18:04:45.192 EVENT: MediaSession 歌名「…」→ 补推 iAP2 0x5001 NowPlayingUpdate
...
18:06:57.618 MEDIA: 有谁能替代 你给的怀抱 - 嗜好（LIVE） - 网易音乐人/颜人中 playing=true
```

（18:05:53→18:06:18 那 25 秒没有新行是伴奏段，播放器本来就不吐歌词，不是 bug。）

**二、真凶之一：每行歌词都换一张「永远到不了」的封面**

```
18:04:48.210 IAPLINK: 封面传输 SETUP id=2 25091B（已排队=true，等车机 START）
18:04:58.234 IAPLINK: 封面传输 SETUP id=3 25091B（… 等车机 START）
...
18:06:57.623 IAPLINK: 封面传输 SETUP id=19 25091B（… 等车机 START）
```

**19 次 SETUP / 0 次 START / 0 次 SUCCESS / 0 次 FAILURE**——车机既不收也不拒。
根因是封面缓存键写成了 `"${title}|${artist}"`，歌词一滚 `title` 就变，等于每句歌词都是
「换了新歌」：重新 JPEG 编码（同一张 25KB 的图，2 分钟编了 19 次）、分配新编号、
重排一次文件传输。而 `0x001A` 的语义是「编号 N 的封面随后送来」——**每帧 0x5001
因此在替车机挂一张永远不会到的图**，媒体卡看着一直在等封面。

改法两段：

1. 封面按**图**去重（`ArtworkDedupe`）：位图还是同一个对象、或者压出来的字节一模一样，
   就沿用旧编号——整首歌一个 id，歌词行不再触发编码与传输。
2. 车机 `SETUP` 后 **8 秒**还不回 `START`，就记成「这台车不取封面」（`Iap2ArtworkSupport`），
   此后 `0x5001` 干脆不带 `0x001A`：宁可不显示封面，也别让它挂着一张永远不来的图。
   记忆是**一轮连接一次**（换链路/换车重新试），失败时日志只有一行。

**三、真凶之二：发后不管的帧把发送窗口顶死**

`0x5001` 走的是「发后不管」（不追踪、不重传、不等 ACK），但它照样推进发送序号、
照样占用对端声明的窗口配额（车机声明 5）。而车机把 iAP2 搬到 WiFi 隧道之后，
**再也不 ACK 蓝牙那条链路**：

```
18:04:45.193 LINK tx: seq=154        ← 此后车机不再回 ACK
18:05:13.284 LINK tx: seq=158        ← 整份日志最后一次真正发出
18:05:20.311 LINK: 对端窗口 5 帧 → 其余 1 帧 holding 等 ACK
（此后 20 分钟：没有一次发送，也没有「放行」）
```

5 条「发后不管」的 0x5001 就把窗口永久顶满。本版两处改动：

- **发后不管的帧不吃窗口配额**：它们本来就不进未确认账本、不重传，占配额毫无意义；
- **停摆看门狗**：窗口满且 3 秒没有被 ACK 推进，打一行
  `LINK: ⚠ 车机 3000ms 没推进 ACK（发送窗口仍满，积压 N 帧）——这条链路可能已停摆`，
  把「车机已经不读这条链路」和「刚排队等一拍」区分开（以前这两种情况在日志里长得一样）。

**四、顺带修的**

换链路（车机重新发 detect）时，封面编号、待确认状态、已交付记录一起作废：沿用上一条
链路的 id 会让车机直接走缓存、永远不来要图。

**五、本次没做的事**

- 没动歌词的数据源：本次 CarLife 引擎一条媒体信息都没推（`CARLIFE: 媒体信息` 0 条），
  歌词完全来自网易云的 MediaSession title，那条路本来是通的。
- 没动 0x5001 的字段布局与 CarLife 视频/音频：本版只回答「封面为什么在换」与
  「窗口为什么停」，单变量。

单测 **838 例 0 失败**（新增 11 例：封面去重 6、封面支持记忆 3、窗口不吃配额/停摆告警各 1）。

诊断关键词：`封面与上一张相同`、`车机不取封面`、`没推进 ACK`、`沿用 id=`。

### 1.2.49 —— 2026-11-15（宝马 iD8.5：不再 3ms 判死、也不再空等——按车机自报的无线能力决定等不等，正式版）

**起因**：宝马 iD8.5（MGU-86 / 26.16.3）连不上。18:03:25 那一轮 iAP2 识别、MFi 认证
（`0xAA01`→`0xAA05`）、`0x4e0d` 问候全部通过，`tx=0x4300` 之后：

```
26.766  tx=0x4300
26.767  车机未声明会发 0x4301——跳过等待
26.768  SESSION 失败: 未拿到车机热点凭据
26.769  LINK closed
```

**从发请求到拆链路：3 毫秒。**

**一、先纠正一个被日志推翻的假设**

1.2.48 的 `#wait4301`（未声明也等 8 秒、没到还进保活）建立在「车机会发，只是我们没等」上。
同一台车 2.5 分钟后的完整日志否掉了它：

| 轮次 | 参24 无线CarPlay | 清单里有 0x5702/0x5703 | 走的路 | 等 0x4301 用时 |
|---|---|---|---|---|
| 18:03:26 | **false** | 没有 | 不发 0x5702，等 0x4301 | 0.0s（3ms 判死） |
| 18:05:58 | 已声明 | 有 | 0x5702 → **87ms 回 0x5703** | 0.0s |
| 18:06:40 起 | 已声明 | 有 | 同上，全链路打通 | 0.0s |

九轮 `0x1D01` **全部** `CarPlayStartSession(0x4301)=不发`，而「等 0x4301」用时逐轮都是
**0.0s**——`#wait4301` 的窗口只在第一轮会触发，而第一轮车机参24 是 `false`、
26 项清单里没有一个 0x57xx：**它那一刻自己声明没有无线 CarPlay 能力**，等 8 秒不会有回音。

真正救回来的是第二次连接——车机重新报了 `参24=已声明` + 清单带 0x5702/0x5703。
中间改变的是**车机状态**，不是我们的等待时间。晚到的那条 0x4301 也不可用：

```
>>> [车机回连] 0x4301 端点不完整（port=0 ips=[172.16.222.97]），取 mDNS 车机 _airplay._tcp…
```

更糟的是「没到就进保活」会占住连接槽 5 分钟，**反而挡住那次真正的重连**。

**二、本版怎么改**

判据换成「车机自己有没有声明无线能力」，只有两条分支：

| 车机形态 | 行为 |
|---|---|
| 参24 **已声明**、清单漏列 0x4301、无 0x5703 | 给满 8s 窗口（清单只能证明「有」，不能证明「没有」）；到点仍没回音 → 快速失败拆链 |
| 参24 **未声明**、且无 0x5703 | **不等待、立即失败**，把连接槽让给下一轮（不再进保活空转 5 分钟） |

- 车机**声明会发** 0x4301 的那条分支一行没动（奥迪 MMI 9310 靠它等 2 分 35 秒的晚到）。
- 已有 0x5703 凭据的旧协议车机（奥迪/大众/别克）仍然秒过，不新增等待。

**三、失败文案改成说实话**

以前无论哪种形态都写「未拿到车机热点凭据」；现在按判据分两种，直接给可操作的动作：

| 形态 | 日志 |
|---|---|
| 参24 未声明 | `车机无线 CarPlay 未就绪：0x1D01 未声明无线 CarPlay 组件（参24）…请等 30 秒左右让车机的无线栈起来，再重新选一次本机` |
| 参24 已声明但没凭据 | `未拿到车机热点凭据：车机声明了无线 CarPlay 组件（参24），但 8s 内既没回 0x4301、也没有 0x5703——请确认车机已把本机设为 CarPlay 设备（iDrive：移动设备 → 本机 → Apple CarPlay）` |

**四、顺手修掉一处会误导排查的日志**

以前会出现：

```
STAGE: ✗ 本轮未连上，卡在「等车机连接信息（0x4301）」…
```

而该轮「等 0x4301」用时 **0.0s**——根本没等。现在结论行必须带本段停留时长，
不足 1 秒会显式标「未停留」：

```
STAGE: ✗ 本轮未连上，卡在「等车机连接信息（0x4301）」（本段 0.0s，未停留——原因看冒号后）：…
```

同理，`0x4301` 未到的那几行也按四种真实情况分开写（有 0x5703 凭据 / 声明会发 /
参24 已声明但清单漏列 / 参24 未声明），不再一律说「窗口内未到」。

**五、本次没做的事**

- 没改视频与 CarLife 引擎：这台车第二轮之后 **AirPlay 全链路是通的**（SETUP、RECORD、
  `forceKeyFrame` 都成功），卡在「CarLife 引擎 141 秒零帧」——那是另一个问题，
  和本版无关，下一步单独处理。
- 没动 `0x4E0D` 问候载荷、EA 协议（`de.bmw.a4a.*`）：本版只回答「判据该不该等」，
  单变量。

单测 **827 例 0 失败**（原 `#wait4301` 那 1 例拆成 2 例：参24 未声明必须秒失败 /
参24 已声明必须等满窗口）。

诊断关键词：`无线 CarPlay 未就绪`、`未等就判失败`、`参24 无线CarPlay组件=`、`未停留`。

### 1.2.47 —— 2026-11-15（导航播报可选独立音频流：混音 / alert / 语音识别 —— **实验特性，需实车验证**，正式版）

起因：想「把导航播报单独拿出来」，让车机给导航一条独立音量。查协议后先否定了一个常见误解：
AirPlay 的 `audioType` 枚举里**没有 `navigation`**（全集是 `media` / `alert` / `telephony` /
`speechRecognition` / `default` / `compatibility`，见 `docs/current/CARPLAY-WIRELESS-HEADUNIT-SPEC.md`），
所以这件事在协议层没有正规入口；Apple 自己的做法也是「手机侧混音 + duck，只发一条主音频流」。
CarLife 引擎给我们的**源端倒是分开的**（9240 媒体 / 9241 TTS），所以能做的只剩一件事：
把 9241 单独送进 `alert` 或 `speechRecognition` 档，看车机固件认不认。

**一、开关在哪**

主界面「显示」卡，`本地 CarLife 劫持` / `使用车机 GPS` 下面新增一行**导航播报通道**，点一下循环：

```
混音  →  alert  →  语音识别  →  混音
```

**下次连接起效**（`audioType` 只在 SETUP 里出现一次，建成后无法改语义，中途换等于拆掉重建，
还会顺带触发 RECORD）。默认**混音**，老用户升级后行为零变化。

**二、四条必须守住的约束**

| 约束 | 不这么写会怎样 |
|---|---|
| 第二条流在**第一次 RECORD 之前** SETUP，由会话级 RECORD 一次覆盖两条 | 给后加入的流补发 RECORD —— 1.2.45 已证明宝马车机会因此关掉自己的 AirPlay 服务（用户看到的就是「重启」） |
| `micPort = 0` | 输入端口只属于 media 档；挂到语音/提示音档上，车机可能关通道甚至重启整机（2026-11-09 G38 现场结论） |
| `fixVolume = false` | 音量是会话级的，主音频已查过；再查一次只是多两趟 RTSP 往返，导航晚出声好几秒 |
| SETUP 超时收到 **3s**（原来 8s） | 这条流是同步建的，最坏 8s 会把主音频出声整个往后推 |

任一环节失败（车机没声明该档 / 位图里没有可用 PCM 或 AAC / SETUP 失败 / 发送端起不来）
都**只打一行日志并自动回退混音**，导航声音永远有路可走。

**三、本版必须实车验证，别当成已完成的修复**

这一段是本次发布的重点：**代码能编译、单测能过，不代表车机会按这两档出声**。已知的限制：

- **宝马 G38/F22 没有 `alert` 档**：它的 `/info` 只声明 `t102 media`（AAC-LC）与 `t100`
  的 `default` / `telephony` / `speechRecognition`。在那台车上切 alert 只会打一行
  「车机未声明该档」然后回退混音——用户侧表现为「切了没反应」，属预期。
- **奥迪 3874 的档位声明目前没有完整转储**：只确认它的媒体通路是 `type=100 media` + PCM，
  其余档是否声明、位图里有没有 PCM，都需要一份 `/info` 日志才能回答。
- 即使车机声明了该档，也可能出现「SETUP 200、给了端口、然后一个样本都不消费」
  （Honda 的 `100/media` 就是这样）。**听感没问题才算成功，日志 200 不算。**

**四、怎么测（一次连接就能出结论）**

1. 切到目标档 → 断开重连 → 放音乐并触发一次导航播报；
2. 导出日志，先看这三行：

| 日志 | 含义 |
|---|---|
| `AIRPLAY: audioFormat[i] type=… audioType=… output=… input=…` | 车机到底声明了哪些档（这是唯一的判据来源） |
| `AUDIO: ✓ 导航播报已独立成流（…）—— t100/alert/…` | 第二条流建成了 |
| `AIRPLAY: 车机 /info 未声明 audioType=… 档（已声明=[…]）` / `导航播报通道=…` | 没建成的原因（未声明 / SETUP 失败 / 发送端起不来），此时已回退混音 |

3. 再判断听感，只有三种结果：
   - **导航单独响、音乐不被压**（本来就是这个副作用）→ 独立流生效；
   - **导航和音乐一起响但音量共用一个** → 车机把它当第二条媒体流，拆流的收益为零，可以回退；
   - **完全没有导航声** → 车机收下了流但不消费（或推到了错误的输出），此时应当**立即切回混音**。

**五、已知副作用（刻意保留）**

独立流模式下，9241 不再进主混音器，因此 **duck 不再触发、音乐不会被自动压低**。
单变量实验就该只有一个变量；要同时保留 duck，得让 `AudioMixer` 支持「只触发不混音」，
那是下一轮的事，本版不做。

**六、本版刻意没做**

- 没动主音频流（混音路径上一行没改），所以不开这个开关时，本版与 1.2.46 行为完全一致；
- 没把 `telephony` 放进开关：车机会把它当作一通电话（切通话增益、压低音乐、打开麦克风通路），
  播报结束也不一定切回来，不适合当导航通道；
- 没做「导航音量」滑条：同一条流只能一起变，调不了。

单测 **825 例 0 失败**（新增 14 例：9 例钉死「车机没声明就是 null / 位图不含就是 null /
PCM 只认 type=100」三条边界，5 例覆盖枚举解析与循环）。

### 1.2.46 —— 2026-11-14（音频「放一段时间就断一下」：停摆的时间不再被扔掉，并给停拍装上归因，正式版）

起因：实车反馈「音乐放着放着会断一下、然后跳一截」，越到后面越频繁，最后只能手动断开。
单测 **811 例 0 失败**（新增 3 例覆盖本版行为）。

**一、先量化：少送的比例 = 停摆占窗口的比例**

日志每 30 秒一组体检，把两组数放在一起看：

| 时刻 | 实测样本率 | 最长停拍 | 停拍占窗口 |
| --- | --- | --- | --- |
| 22:37:43 | -0.09% | 43 ms | 0.14% |
| 22:38:14 | -2.69% | 825 ms | 2.70% |
| 22:38:44 | -4.51% | 1347 ms | 4.49% |
| 22:50:46 | -4.79% | 1442 ms | 4.81% |
| 22:51:16 | -14.13% | 1485 ms | 4.8% + 环形缓冲丢 1121KB |

两列几乎完全重合。**丢的不是链路包，是我们自己没送。**

**二、根因：追赶上限按「几十毫秒」设计，实测是「一千四百毫秒」**

`AudioMixer.dueFrames()` 原来这样写：

```kotlin
if (due > MAX_CATCHUP_FRAMES) {   // 3 帧 = 22ms
    originNanos = nowNanos
    emittedFrames = 0L
    return 1                      // 只发 1 帧，其余时间直接扔掉
}
```

泵被拖住 1.4 秒后算出欠 191 帧（一帧 352 样本 = 7.33ms），代码只补 3 帧（22ms），
然后把时间原点挪到「眼前」——**剩下 1.3 秒的时间轴被直接抹掉**。同一时刻引擎仍在按
实时速率推 PCM，500ms 的环形缓冲装不下，溢出丢最旧（日志里 46KB → 313KB → 584KB →
1121KB）。

原注释写「丢的那点时间没人能听出来」，那是按 1024 样本帧（21ms/帧）、停拍几十毫秒
估的；实测差了 60 倍。后果不止「断一下」：每停一次时间轴就短一截，音频相对视频持续
超前、越积越多，所以症状是「越放越频繁」。

**三、修法一：落后不丢时间轴**

- 欠多少补多少：缺样本由 `mixNextFrame` 按 0 计（等价于补静音），车机看到的是连续流，
  不是空洞，jitter buffer 不会被排空再重缓冲。
- `MAX_CATCHUP_FRAMES` 3 → 8（单拍 ≈59ms）。不追求一拍追平，而是每拍净追 7 帧，
  1.4 秒积压约 27 拍消化完；单拍突发只有 8 个 RTP 包，接收端 jitter buffer 接得住。
- 只有落后超过 `RESYNC_AFTER_MILLIS = 2000ms` 才重排原点——这是**唯一**还允许丢时间轴
  的分支，对应进程冻结/系统休眠这种量级。
- 新增三个计数：`windowMaxDueFrames`（欠了多少帧）、`catchUpFrames`（追回多少帧）、
  `resyncCount`（重排几次）。体检行现在会打：
  「最大落后 191 帧（≈1400ms）、本会话累计追回 1024 帧、重排 0 次」。

**四、修法二：给停拍装归因**

旧日志只会说「最长停拍 1442ms」，不说停在哪一步——「GC？」「后台冻结？」
「UDP 发送阻塞？」三种猜测都成立，一个都证伪不了。本版把一次晚到拆成四段：

```
AUDIO: 停拍 1402ms —— park 1398 / 混音 1 / 发包 2 / 循环外 1 ms；本拍 66 帧；
       GC +0 次、本线程 CPU +2ms → 线程没被按时唤醒（GC/后台限制/CPU 被抢）
```

- `park` 占七成 → 线程根本没被调度（下一步是提优先级 / 减少分配 / 查后台限制）
- `发包` 占一半 → 编码或 UDP 发送慢（这时才轮到「把 AAC 编码挪出泵线程」）
- `本线程 CPU +2ms` 而墙钟走了 1402ms → 「没被调度」的铁证

**五、为什么本版没有一起改环形缓冲和编码线程**

这两项都在待办里，但顺序反了会白做甚至变坏：

- **环形缓冲 500ms → 1500ms**：在本版修法之前做，积压不会被消化（泵仍按实时速率送），
  恢复后读到的是 1.4 秒前的样本 → 音画**永久滞后** 1.4 秒，比「跳一下」更难受。
  修法一落地后它才是配套项：那时放大缓冲是「保住内容」，不再是「固化延迟」。
- **AAC 编码 + UDP 发送挪出泵线程**：前提是「停拍发生在 `dispatchPcm` 里」，而这正好要
  由上面的归因来判定。没确诊就改数据通路，等于把「一个未知病因」换成「一个已知病因
  + 两个新变量」。

诊断关键词：`AUDIO: 停拍 `、`最大落后 `、`重排 `。

### 1.2.45 —— 2026-11-14（宝马 iD6 不再因「补发 RECORD」重启车机；iDrive 旋钮可用，正式版）

起因：宝马 F49（NBT Evo）连上之后画面正常，但**一播声音车机就重启**，另外**iDrive 旋钮控制不了
屏幕**。单测 **809 例 0 失败**。`1.2.44` 按号码规则跳过。

**一、重启的根因：第二次 RECORD**

AirPlay 的 RECORD 报文体是**空 plist**（`AirPlayClient.record()` 里
`BinaryPlist.encode(linkedMapOf())`）——它激活的是**会话**，不是某一条流。所以
「音频流后加入会话、再补发一次 RECORD」在协议上**没有必要性**，它只是给奥迪 MIB3 当催促
（那台不催不排播，2026-10-17 实测）。宝马 iD6 收到第二次就翻脸：

```
22:44:12.292  音频 SETUP → 200 OK（dataPort=6000）
22:44:12.355  ✓ RECORD 完成——会话已激活        ← 本轮第二次
22:44:12.356  远端控制通道结束 - control EOF     ← 1ms 后
22:44:18.485  NSD: 服务消失 CarPlay              ← 6s 后 AirPlay 服务重启（用户看到的「重启」）
```

更早还有一次同形态的：`22:41:47.191` 车机发 `requestUI`，我们归还主屏后重新
SETUP + RECORD → 同一毫秒 `control EOF`。而那台车**第一次** RECORD 之后视频稳稳跑了
106 秒（`22:42:24.087` → `22:44:12.355` 全程无异常）。这与 2026-11-07 宝马 G38
「补发 RECORD 后 17ms EOF」是同一条结论，只是这次拿到了同进程内的对照。

**二、还有一个「学了也白学」的循环**

旧逻辑对「对重复 RECORD 过敏」的接收端只是把顺序切成**音频优先**。但音频优先要求
SETUP 音频那一刻手机**已经持有主音频**——连上时主音频在车机手里，`startAudioChannel`
直接 `return false`，退化成「本轮仅推视频」；等用户真按播放，音频流照样在会话激活后
加入、照样补 RECORD。所以**记忆学了也白学，每次放音乐都在同一个地方崩**。

**三、改动**

- 新增 `airplay/RecordBudget`（纯 Kotlin，可单测）：会话级 RECORD 的预算，默认允许重复
  （奥迪行为完全不变），可运行时收紧成「只放行一次」。
- `AirPlayClient.record()` 开头过预算：被拦时打
  `AIRPLAY: 跳过重复 RECORD（…已发 N 次）——会话已激活，按成功处理` 并**返回 true**，
  于是所有调用方（音频加入 `:1143`/`:2511`、重建、换档 `:3968`/`:4078`、主屏归还
  `CarPlayResourceStreams.resumeScreen`）都按「激活成功」继续推包，不再重发。
- `SessionController` 在解析出顺序后收紧预算：型号快路径命中（`matchesKnown`）或学到过
  `AUDIO_FIRST` 的接收端 → `client.restrictSingleRecord = true`，并打
  `STREAM: 本车机只需一次 RECORD——后续音频加入/主屏归还都不再补发`。
- iDrive 旋钮：车机 `/info` 里它是独立设备 `KnobInput`，描述符是 `Generic Desktop/Wheel`
  （byte0 = 按钮位图：bit0 按下、bit1 返回；byte1 = 相对滚轮）。旧实现既不认这个签名、
  也解析不出按钮位，整条报文落进「其他 HID 报告」只打一行日志——`00 01` / `00 ff`
  就是转动 ±1，全被丢掉了。
  - 新增 `input/KnobReports`：按**描述符**找 `Usage Page 0x01 + Usage 0x38` 的字段
    （触摸是 Digitizer 页、媒体键是 Consumer 页、电话是 Telephony 页，都不声明 Wheel，
    所以不会误伤）；带 `Report ID` 的描述符直接放弃，不猜位偏移。
  - 新增 `input/KnobRouter`：转动 → 一段竖向滑动手势（顺时针 = 内容下滚 = 手指上划），
    按下 → 在锚点点一下；锚点取**最后一次真触摸点**，没摸过用画布中心。动作串行执行，
    队列上限 3（滚动是相对量，丢一格只损失一点距离）。
  - 为什么不是硬键：CarLife 的 `0x68008` 只被 CarLife+ 处理 6 个键（上一曲/下一曲/播放/
    暂停/语音），方向键发过去等于没发。
- 已知取舍：旋钮是「滚动」而不是「焦点移动」——CarLife+ 是纯触摸界面，没有 CarPlay 的
  焦点引擎，屏幕上也没有可见光标（画面是直通，加光标要解码重绘，会掉帧）。

**四、怎么从日志确认**

| 关键词 | 含义 |
| --- | --- |
| `STREAM: 本车机只需一次 RECORD` | 本轮按单次 RECORD 走（iD6 应出现） |
| `AIRPLAY: 跳过重复 RECORD` | 拦截真的生效了：音频加入/主屏归还都没有重发 |
| `EVENT: 旋钮 steps=1 按下=…` | 旋钮报文认出来了 |
| `KNOB: 转动 +1 → 向上滑动` | 已经翻译成触摸手势 |

如果结果是「车机不重启了、但放音乐没声音」，说明 iD6 也需要那一次催促——下一轮就把音频流
彻底前置到 RECORD 之前（连上就先 SETUP 音频，让唯一一次 RECORD 永远是「同时激活视频+音频」）。

### 1.2.43 —— 2026-11-14（车机上的歌词：iAP2 没有歌词字段，改成让 CarLife 歌词行按三条门顶替 title，正式版）

起因：车机媒体卡已经能显示歌名/画家/封面，但没有歌词。排查结论是**协议层不存在歌词通道**，
以及**那一轮歌词根本没送到我们手上**——不是我们把它丢了。单测 **791 例 0 失败**（新增 18 例）。

**一、iAP2 侧：没有歌词这个字段**

`0x5001 NowPlayingUpdate` 的 media item 组共 17 个字段
（`core/catplay_csm/src/msg/iap2.rs:1950-2003`，与本仓库 `iap2/Iap2NowPlaying.kt:59-71` 一致），
playback 组只有 status / elapsed / shuffle / repeat / appName。**两组都没有 lyric**；
`.tmp/mfi/carplay.txt`（Apple 规范摘录）里 `grep -i lyric` 也是 0 命中。

这台奥迪 `0x5000` 订阅点名了 7 个 media item 字段
（`0x0001/0x0004/0x0006/0x000C/0x0010/0x0012/0x001A`），看着比我们发的多两个，
但 `0x0010` 是**流派**、`0x0012` 是**作曲者**，都不是歌词。所以「打开某个开关就让车机显示歌词」
这条路在 CarPlay 侧不存在：歌词唯一能出场的形状是**顶替 `title`**，逐行替换。

**二、CarLife 侧：歌词走 `0x10035`，而且只由内置播放器推**

`CarlifeMediaInfo`（`CarLifeProtocol.kt:752-763`）字段为
`source/song/artist/album/albumArt/duration/playlistNum/songId/mode`——同样没有 lyric。
逐行歌词是**另起一条媒体信息**，签名是 `artist == "<专辑>-<画家>"`：

```
真实歌曲：song=总有春风为你而来 (女版)  artist=悠禾                       album=总有春风为你而来 (女版)
歌词行：  song=要相信所有缘分上天         artist=总有春风为你而来 (女版)-悠禾  album=总有春风为你而来 (女版)
```

而 `0x10035` 由 CarLife **内置播放器**的 `sendMusicInfoToVehicle` 发出——第三方播放器
不会触发它，那类歌名只能从系统媒体会话拿；媒体会话带歌词的前提是播放器自己把歌词写进
`title`（荣耀音乐就是这么干的）。21:35 那份日志里 `CARLIFE: 媒体信息` 计数为 **0**，
整轮 66 秒只有视频帧和 PCM，`相思遥 - 魏玉慧` / `侧脸 - 于果` 全部来自 MediaSession——
**歌词从来没到过我们手上**。

**三、改动**

- 新增 `carlife/LyricLines`：`isLyricLine()`（`artist` 以 `"<专辑>-"` 开头）与
  `trueArtist()`（剥前缀）。真实歌曲不会长成这个形状，对正常歌名零误伤。
- `CarLifeHijack` 新增 `latestSongMediaInfo`（最近一条**非**歌词行）与
  `latestMediaInfoAtMillis`（到达时刻）。歌词行**不覆盖**歌名基线——那是判「同一首歌」的唯一凭据。
- 新增 `iap2/NowPlayingSourcePolicy.shouldShowCarLifeLyric()`，三条门全过才让歌词顶掉歌名：
  确实是歌词行 / 最后一条媒体信息距今 ≤ 5s / 两边仍是同一首歌（title 一致、artist 双方都有值时一致）。
  - 缺第二门 → 暂停后标题永远停在最后一句歌词；
  - 缺第三门 → 手机切到第三方播放器后，车机仍显示上一首的歌词；
  - 无条件抢 → 荣耀音乐那种「播放器把歌词写进 title」的显示被顶掉，标题一秒来回跳。
- `SessionController.buildNowPlaying()` 走仲裁，新增 `carLifeNowPlaying()`：歌词行只借
  `song` 当标题，**画家/专辑/时长一律取真实歌曲那条**（否则车机画家栏会出现
  `总有春风为你而来 (女版)-悠禾` 这种拼接串）；封面键按「专辑\|画家」归一化，
  歌词行共用同一个 id，不会每行重编码重传（参考项目当年每行重传 19.5KB）。
- 日志：`CARLIFE: 媒体信息（歌词行）…` 与 `EVENT: CarLife 歌词行「…」→ 补推 iAP2 0x5001`，
  以后一眼能判断歌词通道通没通。
- 排查与字段表整理成 `docs/archive/iap2-lyric-lines.md`。

**四、前提与已知代价**

- 只有 **CarLife 内置播放器**放歌才有歌词；用 QQ 音乐/网易云那类第三方播放器仍然只有歌名。
- 车机 NowPlaying 只有一行 title，歌词滚动时**看不到歌名**。参考项目 1.0.6 因此反过来把
  歌词行过滤掉了。要「同时看到歌名与歌词」需要车机自带歌词控件，MIB3 不接受。
- 带宽可忽略：一行歌词 ≈ 100B 的 `0x5001`，1~2 行/秒；同一会话里视频就有 2.0 Mbps。

### 1.2.42 —— 2026-11-14（CarLife 播放状态机 + 无线 CarPlay 会话状态机大修，正式版）

合入 PR [#26](https://github.com/jjuugk/CarPToCarL/pull/26)（`956307c`）与
[#27](https://github.com/jjuugk/CarPToCarL/pull/27)（`c12d30e`）。#27 的历史本身包含 #26，
因此直接合并 #27 即同时带入两者，不产生重复提交。单测 **765 例 0 失败**。

**CarLife 媒体播放（#26）**

- 新增 `carlife/CarLifeMediaPlayback`：把 `7240` 模块焦点与 `9240` 的
  `INIT / PCM / STOP / PAUSE / RESUME` 关联成一个**播放周期**。跨通道乱序（焦点释放先到、
  尾随 PAUSE 后到）不再把 `eligible` 锁死，下一次焦点获得能重新起播。
- `CarLifeProtocol` 更正常量语义：**`0x30002 = STOP`、`0x30003 = PAUSE`、`0x30004 = RESUME`**
  （旧实现按「`0x30002` = START」跑，方向是反的），TTS 包类型命名一并校正。
- 新增 `pauseMediaFromCar` / `resumeMediaFromCar`：同时打 `MediaSession` 与 CarLife 硬键、
  幂等；暂停时 `AudioMixer.clear` 清掉该路尚未混出的 PCM。车机播放/暂停键改走这条路径，
  **未授通知使用权时也能真正停住**。
- `9240` 静默看门狗在「本就不该有声」期间持续刷新基线——暂停几十秒后恢复不会被误判成
  断流而重连。
- `9340` 触控通道改懒连接、写失败自动重连并补发当前触点，不再因一次写失败永久失灵。
- 直通音频延后到 **RECORD 成功之后**才启动同步包与混音泵，RECORD 前不向车机发一个包。

**无线 CarPlay 会话（#27）**

- 无线 iAP2 认证后 `0x4E0C / 0x4E0A / 0x4E09` 改为 NUL 结尾 UTF-8 字符串（与蓝牙路径一致），
  `0x4E0A` 的语言按车机 `0x1D01` 声明协商，不再写死 `"zh"`。
- 隧道 MFi：车机声明 `0xAA06` 时先取序列号；ECDSA 证书冷启动首选 32B 挑战；挑战期间断链
  记硬拒绝；各档均无应答时与蓝牙路径一致，直接 `0xAA05`。
- `Iap2LinkEngine`：`DETECT` 按完整帧识别并重启链路周期；WLAN 隧道走**可靠传输窗口**、
  合并 ACK；控制通道按帧逐条 POST，旧周期排队中的发送与应答一律丢弃。
- 主音频改按**源端播放意图**申请：媒体永久取得、导航播报临时借用后归还；车机永久接管或
  静音借用时暂停本机媒体并清掉残留 PCM，仅在静音前正在播放的情况下才在解除后恢复。
- 倒车雷达/影像借屏时**只退役屏幕流、保留控制会话**，归还或 `requestUI` 后重建；车机不接受
  初始归属时回退为「声明手机持有主屏/主音频」。
- 已建立的会话被车机关闭：保留 `wasSessionEstablished` 给收尾回调，转入**被动等待**车机
  邀请/蓝牙回连（15 秒避让窗口内不出站拨号），不再 3 秒主动重试；每轮配对起步清
  `authReceiverKey`。宣告 `CARPLAY_CONTROL` 的车机必须等到本轮新邀请才连接，推流中的邀请
  只记录不重建。
- 蓝牙出入站共享**单一控制通道所有权**，旧通道的迟到回调不再影响当前会话；WiFi 断网回调
  按所有权过滤。
- 顺带修：配对验签防静默降级、`BinaryPlist` 负整数编码、9B 空 ACK 拆帧、未指定地址过滤。

### 1.2.41 —— 2026-11-14（车机媒体卡能显示真正的专辑封面：走 iAP2 会话 12 文件传输，正式版）

**一、为什么封面不能塞进 `0x5001`**

`0x5001` 的媒体条目里，`0x001A`（`media_item_artwork_file_transfer_identifier`）只是一个
**单字节编号**，不是图片。以前它一直是 0，所以车机媒体卡只有文字。

把图直接写进去会撑爆报文体：2026-11-06 那次「仪表概率不显示歌名」，根因就是 `0x001A`
被塞了超长内容，后面的 `duration` / `status` 被挤出边界。

**二、真图走会话 12（`iap2/Iap2ArtworkTransfer`，新增）**

```
0x5001 声明 artworkId = N
SETUP(N, 总字节, 文件类型 0x0002)   →   车机 START     ← 必须等，抢发判 FAILURE
FIRST_DATA / DATA… / LAST_DATA（每块 2000B）
                                    ←   车机 SUCCESS
```

- 分块 2000B 是照车机 `maxReceivedPacketLength = 2048` 减 9 字节链路头与 1 字节校验留的余量。
- `Iap2LinkEngine.Packet` 新增 `sessionId`——重传发生在 `retransmitDue` 里，那时没有调用方
  上下文，会话 ID 必须跟着帧走；新增 `sendOnSession`；会话 12 的数据改走
  `onFileTransferData` 回调，不再被当「未知会话」直接丢掉。

**三、图源与压缩（`SessionController.ensureArtwork`）**

- 取系统媒体会话（`MediaSessionsState`）里正在播放那首歌的 **Bitmap**——QQ音乐/网易云/
  Apple Music 都一样，通知监听早就把它缓存在内存里了。
- 压成 **500×500 JPEG q85**：车机 `coverArt` 落盘尺寸就是 500×500、单文件上限 1.08MB。
- 不二次解码、不发网络请求、**也不 `recycle()`**（那张 Bitmap 与界面音乐卡片共用，回收会崩）。

**四、几处不做傻事的地方**

- **同一张图不重传**：车机按 id 缓存，`nowPlayingKey` 纳入 `artworkId`；歌名没变但从
  「无封面」变「有封面」时不会被去重吞掉。
- **缓存键选择**：系统媒体会话按「歌名\|歌手」；CarLife 分支按「专辑\|歌手」——部分播放器
  把逐行歌词写进 `title`，拿歌名当键会每行重传一遍封面。
- **封面块重传上限 5 且 `dropWhenExhausted`**：为一张图把整条 iAP2 会话 `die` 掉，车机会
  当成手机掉线重新配对。丢块顶多这张图花掉。
- **`0x001A` 越界守卫**：0 / 256 / 负数一律当无封面。
- **蓝牙 iAP2 链路（`Iap2SenderSession`）不声明封面编号**——那条路没有文件传输实现，
  声明了却不传图，车机会一直等。用 `buildNowPlaying(includeArtwork = false)`。

单测 729 例 0 失败（新增 `Iap2ArtworkTransferTest` 9 例、会话 12 收发 2 例、`0x001A` 编码 2 例）。

> ⚠️ 已知前提：封面只在**车机订阅 `0x5000`** 或我们主动补推时才触发。2026-11-13 那份
> 宝马 MGU-81 日志整轮没发 `0x5000`，那种车型上可能还看不到封面；台架（WinPlay / DiPlay）
> 一直在推，可先在那里验证。
> 验证看三行：`ART: 封面就绪 id=N NNNB` → `IAPLINK: 封面传输 SETUP` →
> `IAPLINK: 封面传输 SUCCESS`。

### 1.2.40 —— 2026-11-14（体检页一键补齐缺失权限；音频发送侧把抖动做成可测的，正式版）

**一、通知使用权为什么永远拿不到（`session/PermissionRepair`，新增）**

「通知使用权」不是运行时权限，授权存在 `Settings.Secure.enabled_notification_listeners`，
系统**永远不会**为它弹框。旧代码只有 `NotificationAccess.ensureGranted()` 去补它，走
`SysShell.exec("cmd notification allow_listener …")`——那是 Shizuku 时代的写法，Shizuku
移除后 `SysShell` 已退化为「用应用自身 uid 跑 sh」，这条命令必定失败，而且只写一行日志。
于是体检里那项永远是红的，界面上却什么都没发生。

- 体检弹窗底部新增主按钮 **「一键获取（N 项）」**，不是弹一段说明，而是**一项一项真的走到
  系统界面**：运行时权限打包申请 → 蓝牙 `ACTION_REQUEST_ENABLE` → WLAN 设置页 →
  位置服务设置页 → 通知使用权 → 电池优化忽略框。
- 每一步给一组候选 Intent，国产 ROM 把某个 `Settings` Action 改成空实现时逐个退让，最后
  退到应用详情页。
- 通知使用权用 API 30+ 的 `EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME`，直接把本应用那一条
  顶到眼前，不必在几十个应用里翻。
- 做完返回 App 自动进下一项；推进前重新体检，已满足的跳过（在上一个页面顺手开了别的也不
  会白跳）。全部走完弹一次结果，仍缺的项原样列出。
- 「本机蓝牙地址 / 蓝牙名 / 目标车机已配对」**刻意不进计划**——它们不是权限，跳哪个页面都
  补不上。体检里那项的说明也改成明说「这项没有系统弹窗，只能在设置里手动打开」。

**二、音频发送侧：能控的都收紧（`audio/AudioSender`、`audio/AudioMixer`）**

与 PC 接收端（WinPlay 1.2.5）双端日志逐项对账：接收端 `missing` 24→178、
`discontinuity` 9→43（240 秒）＝**平均每 7.06 秒一个断点、每次约 4.5 包 ≈96ms**；
`late` / `overflow` / `rebuffer` / `timestampReset` / `decryptErrors` 全为 0，
`forwarded == packets`。我方同时段：混音体检 47988 样本/秒、环形缓冲丢 0KB、锚点 30/30、
链路 47954~48059（±0.12%）。**结论是丢在链路上，不在这端**——音频包仅 512B、
46.9 包/秒、1.4Mbps，不分片也不拥塞，抢带宽的是同一条 Wi-Fi 上的视频 TCP
（交互时 29.7fps、key frame 50~70KB）会在 802.11 队列里堆成突发。

- `audio-mixer-pump` 线程优先级提到 `URGENT_AUDIO`（拿不到退 `AUDIO`，再退默认），避免
  GC/编码把 21ms 定拍拖成 40ms。
- 音频数据口统一走 `openDataSocket()`：`SO_SNDBUF` 提到 256KB、`trafficClass=0xB8`
  （DSCP EF，WMM 走语音接入类，排队优先于视频）；两项失败都只记一行，不影响发送。

**三、抖动可量化：`AUDIO: 混音体检` 加「最长停拍」**

`AudioMixer` 新增 `windowMaxGapNanos`（两次产出之间的最大间隔，跨窗口不重置），
体检行多打「最长停拍 XXms」，**≥50ms 直接标注「我方泵线程被拖住，不是链路问题」**。
下一份日志就能一眼把自家抖动与链路丢包分开，不必再靠猜。

单测 716 例 0 失败（新增 `PermissionRepairTest` 6 例、最长停拍 1 例）。

### 1.2.39 —— 2026-11-14（导航+音乐同时播放不再卡顿：两路音频改定拍混音，正式版）

上一版把音频四个环节分开验过（引擎产出、我们发送、车机回执、会话时长）都正常，用户听到的
仍然是「导航一播报，过一会儿声音就卡」。真因找到了：**两路音频被首尾相接塞进同一条流**。

**一、定拍混音（`audio/AudioMixer`，新增）**

媒体（9240）与播报（9241）的 PCM 原来写进同一个 `ByteArrayOutputStream`，按 1024 样本
切帧（≈21ms）——一帧里常常是「半帧音乐 + 半帧播报」，听感是持续的碎、糊。更狠的是封包
时间戳跟着**产出量**走：两路同推 = 一秒产出两秒样本，RTP 时钟 2×，车机按 1× 消费 →
缓冲只增不减，几条播报之后溢出、丢包重同步。这才是「过一会儿才卡」。

- 两路各一个 500ms 环形缓冲（写满丢最旧）+ 各自的重采样器；
- 按 `nanoTime` 反算「现在该产第几帧」**定拍输出**，严格 48000 样本/秒，时间戳回到 1×；
- 相加后饱和限幅；播报在场时音乐压到 −12dB（21ms 线性斜坡，停 250ms 后恢复）；
- 落后超过 3 帧不追赶，直接重新对齐（避免时间戳瞬间前跳）；
- 发送侧收成单线程 `audio-mixer-pump`：混音 → AAC 编码 → ChaCha20 密封 → UDP 全在同一条
  线程；`feedPcm` 只做「重采样 + 写环形缓冲」，CarLife 读线程不再被发送反压；删掉旧的
  补静音保活线程（它会和正常数据抢改时间戳）。

**二、44.1k→48k 重采样不再欠样（`audio/PcmResampler`，新增）**

旧实现每 1024 帧独立截断：`floor(1024×48000/44100)=1114`，每块少 0.55 帧 → 每秒少 ~24
样本（0.05%）。短会话无感，25 分钟欠 0.7 秒，把车机抖动缓冲抽干；块起点还把相位重置成 0，
块边界多一次子样本跳变。现在相位与末帧**跨块延续**，块边界线性插值（不再最近邻复制）。
坑：`phase` 必须写 `pos - (inFrames - 1)`，写成 `- inFrames` 每块丢半步，长期速率更慢。

**三、让日志能自证「声音到底有没有在发」**

- 30 秒体检判据原来写反（`deferrals >= sent - 1`）：只要开头几包成功，之后 99.6% 被拒
  也永远打「车机已在监听」，把唯一的坏消息报成好消息。改为按窗口增量比，合并成一行
  `AUDIO: 链路体检`（累计包数 / 实发包数 / 实测样本率与声明采样率之差 / 锚点被拒比例）。
- 新增 `AUDIO: 混音体检`（每 30 秒）：窗口帧数、实测样本/秒、媒体/播报占比、duck 次数、
  环形缓冲丢了多少 KB。
- 文件日志到 2MB 原来**整份删除**，会话开头的档位/自检/音量全丢。改为只保留尾部 1MB，
  新增 `util/CriticalEvents`：协商结果、自检、启停、拆链等结论行单独留 200 条，导出时
  附在末尾「关键事件」段。

**四、补发 RECORD 后 2 秒被拆，不再赖音频档位（`airplay/PostRecordWatch`，新增）**

宝马 MGU-81 一夜 8 轮：5 轮在补发 RECORD 后 1.79~2.19 秒被整链拆掉，3 轮完全相同的步骤
却活下来（其中一轮跑了 8.6 分钟）。同步骤、同档位、同报文，一半死一半活 → 接收端内部
竞态。旧逻辑只看「起流没跑满 20s 就断」，把 `t102/media/0x800000`（AAC-LC 48k，车机自己
声明的唯一媒体档）记了 4 次「不兼容」，再两轮就会把唯一能用的档位拉黑。

现在补发前 `mark()`，3.5 秒内被拆即命中（实测全落在 1.79~2.19s，留一倍余量），归因到
「补发 RECORD 被拒/被拆」，下一轮改音频优先，**不再算到音频档位上**；`take()` 一次性消费
（车机掉线时视频回调与 BT 回调都会走归因，读两次会记两遍）。用户主动「断开」不归因。

**五、界面**

- 手动填 `IP:端口` 的「测试台接收端」默认隐藏：连点标题 `CarPToCarL` 10 次切换显示
  （相邻点击间隔 >1.5 秒重新计数），状态持久化到 `DevModePrefs`。那一行误填会顶掉正常
  车机连接，普通使用完全用不上。
- 自动连接开关只留「连接准备」卡里那一个（曾同时放到标题栏做快捷入口，用户实测评拥挤，
  已撤掉）。

**六、单测**

**709 例 0 失败**（新增 `AudioMixerTest` 11 例、`PcmResamplerTest` 7 例、
`PostRecordWatchTest` 9 例）。

### 1.2.38 —— 2026-11-12（连接前体检 / 断开主动拆链 / 让车机知道「我们在收音」，正式版）

本版不做新功能，只把**连接这条链路上的不确定性**收掉：连不上时能一眼看出是哪一项没满足，
连上之后车机也知道我们在干什么、什么时候结束。四块内容：

**一、连接前体检（`session/ConnectionPreflight`）**

以前「连不上」只有零散日志，用户看到的是转圈、日志里是十几种不同原因。现在每次启动连接
或自动连接，先一次性核对 11 项并给出同一份结论（UI 与日志同源）：

```
蓝牙权限 / 蓝牙开关 / WiFi 权限 / WiFi 开关 / 本机地址 / 定位服务 /
目标设备已配对 / 设备名 / 通知权限 / 通知使用权 / 电池优化
```

`Report.headline()` 给界面一行摘要，`dialogText()` 给「是哪一项拦住了、去哪儿改」，
`log()` 20 秒节流写日志。**故意不含「投屏授权」**：本项目的画面来自 CarLife 引擎的
H.264 直通、声音来自 CarLife 的 PCM，`MediaProjection` 那条路是死代码，列进去只会误导。

**二、热点复用改为「问系统」（`net/CarNetworkReadiness` + `net/NetworkReusePolicy`）**

旧实现信自己的 `boundCarSsid` 账本，于是「系统已经把热点断了」和「系统还连着、只是没拿到
地址」被当成同一件事——前者该重连，后者重连就会**把自己刚建立的网络拆掉**。现在先取系统
快照（只读、不绑网络），分五态再决定动作：

| 观测 | 动作 |
| --- | --- |
| `READY`（已连、有地址、SSID 对） | `Reuse`，只 bind，不发任何请求 |
| `ADOPT`（已连、无地址） | `AdoptNow`，等系统补地址 |
| `NOT_READY`（已连、地址还在路上） | `WaitForAddress`，**绝不重发 specifier** |
| `WRONG_NETWORK` | `Rejoin` |
| `ABSENT` | 走原有静默入网顺序 |

**三、会话生命周期收敛（`session/SessionAttemptGate` + `session/AsyncSessionStop`）**

- 建链闸门：同一条会话只允许一个发起者；编号、来源（手动/自动/重连）、耗时、被拦次数
  全部入日志，需要时 `takeover()` 强行接手也留痕——以前「两个线程同时建链」在日志里
  只能看到两段交错的空行。
- 收尾唯一执行者：同一时刻只拆一次，其余请求合并计数；30 秒还没拆完就强制接手。
  以前重复拆链会连发两条 TEARDOWN，第二条往往落在已被关闭的 socket 上。

**四、协议侧补齐三件「一直没说」的事**

1. **本机 `appStates`**（AIS Table 23-56）：`Speech` 的语义是「某实体正在做语音操作，
   收音期间所有音频输出必须关闭」。我们此前只把车机 `changeModes` 的值抄回来再回显，
   等于全程只报「车机在干什么」，车机永远不知道我们在听它——识别率因此吃亏。现在按
   CarLife 语音模块边沿 + 语音会话期间的 TTS + `AudioManager.mode` 三路信号上报；
   **导航播报不算说话**（否则放音乐时车机会莫名闭嘴）；本机无语音无通话时，报文与改动前
   逐字节一致。
2. **TEARDOWN 逐级拆链**（AIS 23.3.1 步骤 9~11）：先按条 TEARDOWN 流 → 再拆整个会话 →
   最后关 TCP。目的是把「断开后马上重连，车机给凭据却不开 7000 端口」的那 15 秒
   （`mediaDisconnectTimeout`）从「车机自己猜」变成「我们主动告诉它」。
3. **通话流 `vocoderInfo` + 读车机声明清单**：`vocoderInfo` 报这条流真实的采样率
   （不是 8000——我们不是蜂窝声码器，报窄带会让它按窄带优化满带宽音频），且只放在音频
   SETUP 的重试版报文里，已跑通车机的首次报文逐字节不变。同时开始读 `/info` 的
   `extendedFeatures`（Table 23-33）：清单**明确不含** `vocoderInfo` 才不发，
   清单整个缺失（老固件）时维持照发——「没说」不等于「不支持」。

**五、0x4300 重连阶梯细化**

SSID 读不到时也探测当前 WiFi、一轮内试完三档；拿不到 ACK 时 45 秒快速重连换档；
某档成功后又被判静默时不再把它钉死（不再「一次成功就永久锁定」）；ctrl 广播端口固定不漂移。

单测 678 例 0 失败。

### 1.2.37 —— 2026-11-11（恢复补发 RECORD：把声音找回来；不再自己丢掉车机地址，正式版）

本版两件事：一件是**把 1.2.32 之后一直被关着的「补发 RECORD」打开**，一件是**修掉三处
会让 App 自己把车机地址弄丢的缺陷**。

**一、有画面没声音（宝马 MGU-81 实车）**

`20:05:26` 建链后会话稳定活了 5 分钟，画面正常（车机实收 14~30fps），
`音频直通 251 包 / 864KB / 1412kbps · 电平 91%（非零 43%）`——送进编码器的是真实音乐，
但喇叭一点声音都没有。日志里其实早就写着：

```
20:02:59.568  AUDIO: 音频流已加入——本版**不补发 RECORD**（P1 单变量实验…若车机侧无声，属预期）
20:05:32.706  同上
20:05:32.646  ✓ 音频流协商成功 dataPort=6000 controlPort=6011
20:05:33.709  车机 controlPort 未监听（ICMP 端口不可达）
首轮汇总：     同步包共发出 15 个，其中 14 次被车机 controlPort 的 ICMP 拒绝
```

按 AirPlay 语义，音频流是在「会话已被 RECORD 激活」之后才加入的，必须**补发一次
RECORD** 才能把它纳入会话。不补的后果就是接收端对 SETUP 回 200、给出端口号，
却**从不把这条流纳入播放**——所以它也不会去监听 `controlPort`，同步锚点全部落空。
2026-10-17 奥迪上实测过同一形态（音频包在发、采集非零、车机无声）。

这个开关是 2026-11-09 为排查「宝马 RECORD 后 16~36ms 关控制通道、`pi` 每轮都变」
而临时关掉的（P1 单变量实验）。现在那个崩溃已经被 1.2.36「停发 `0xFFFA`」解决
（本次会话 `pi` 始终是 `bd1b07f0…`、没有重启），P1 完成了它的使命，而它的代价
（**所有车机全程无声**）仍在生效，所以恢复：

- `POST_RECORD_REACTIVATE_ENABLED = true`；
- 若某台接收端确实受不了「流后补 RECORD」（回 500 或立刻关服务），走的是已有的
  `StreamOrderMemory`「音频优先」路径（一次 RECORD 同时纳入视频+音频），**不要**再把它关回去；
- `AudioSender` 新增「同步锚点 30s 体检」，每 30 秒一行：

  ```
  AUDIO: 同步锚点 30s 体检——已发 30 个，其中 30 次被 ICMP 拒绝（车机未为这条流开口：检查 RECORD 是否纳入了音频流）
  AUDIO: 同步锚点 30s 体检——已发 30 个，其中 0 次被 ICMP 拒绝（车机已在监听 controlPort）
  ```

  以后一眼就能分开「RECORD 没生效」和「别的原因（音量/加密）没声音」，
  不用再等停链时的汇总。顺带说明：`feedback.stream[].sampleTime` 一路上涨
  **不能**当作「车机在播」的证据——那是流时钟，建链后在按实时走。

**二、不再自己丢掉车机地址（宝马 iD8 实车）**

`19:11` 那轮连上 8.2 秒后全断，但车机一直活着——它两次发 `GET /ctrl-int/1/connect`
（`172.16.222.97`），我们都回了 200。真正的候选地址却是 `0.0.0.0`：

```
19:12:23.075  AIRPLAY: 连接候选 0.0.0.0（IPv4）
19:12:23.085  连接失败 - failed to connect to localhost/127.0.0.1 (port 7000) ... ECONNREFUSED
```

三处叠加：

1. **mDNS 缓存每轮清空 + `start()` 只会说「已在扫描中」**。`NsdManager` 不会为
   已发现的服务补发 `onServiceFound`，所以缓存一清就再也回不来，第 2 轮起永远「未发现」。
   现在 `lastKnown` 跨轮保留，且「已在扫描中」时改为 `restartDiscovery()`——先 stop，
   再按 300ms / 500ms 重试重新 `discoverServices`（最多 5 次）。
2. **占位网关 `0.0.0.0` 被 `contains('.')` 当成合法 IPv4**。现在 `EndpointHosts.isPlaceholder()`
   统一剔除 `0.0.0.0` / `::` / `::ffff:0.0.0.0` / `127.x` / `::1`；**`fe80::` 明确不算占位**
   （奥迪 MIB3 只发这个）。同时把车机 ctrl 邀请的**来源地址**当候选，过三道关
   （非占位、10 分钟内、同网段）——宝马那轮车机亲手从 `172.16.222.97` 连过我们两次，
   这个地址原本一次都没被用过。
3. **「7000 已连续拒绝」把连自己的失败也算进去**，于是主控反复「叫醒」一台活着的车机。
   现在候选为空时只记日志、不计数、不叫醒。

顺手把诊断日志改准：重试时会写「本轮无新结果，沿用上轮 172.16.222.97:7000」，
不再用一句「未发现」把「其实有旧地址可用」这个事实盖掉。

单测 605 例 0 失败（新增一例钉死 `0.0.0.0` / `127.x` 永不成为候选）。

---

### 1.2.36 —— 2026-11-11（撤回内容加密声明、停发崩溃常量、重认证不再自拆链，正式版）

本版是三条**「我们自己加进去、又被实车日志否掉」**的改动的回收。

**一、`CONTENT_ENCRYPTION=1` 撤回（画面闪退 + 放音乐没声音的同一个根因）**

1.2.32 的 `071d6a3` 在 98386 特征清单里加了 `CONTENT_ENCRYPTION = 1`，理由是参考实现
（OcarPlay，一个 CarPlay 接收端）的清单里有这一项。荣耀 PTP-AN10 的两份日志
（18:51 是 1.2.34、18:53 是 1.2.35 #noburst）暴露出代价：

| 建链 | 首条 98311 | 四条通道同时 reset | 存活 |
|---|---|---|---|
| 18:48:36.480 | 18:48:38.540 | 18:48:56.614 | 20.1s |
| 18:49:15.115 | 18:49:17.174 | 18:49:35.235 | 20.1s |
| 18:49:52.357 | 18:49:54.423 | 18:50:12.497 | 20.1s |
| 18:52:58.730 | 18:53:00.790 | 18:53:18.865 | 20.1s |

拆链时画面正以 59fps 正常推流（`帧 #853 已发送` → 0.5 秒后 reset），所以这不是崩溃，
是**引擎按定时器主动拆掉会话**。拆完 2 秒 `7240 未监听`，再过几秒引擎被重新拉起——
用户看到的就是「CarLife 一直在重启」。

每一轮都有这两行紧挨着，间隔 3 毫秒：

```
18:52:58.834  主动推送 98386 特征配置（…CONTENT_ENCRYPTION=1 内容加密…）
18:52:58.837  未处理的消息 id=65642 (0x1006a) 0B
```

`65642` 是 CarLife 的 `EncryptSetup`（RSA/AES 密钥交换第一步）。对照同机 2026-10-26
的日志（`.tmp/call2.txt`）：98386 **不带**该项，65642 一次都没出现，会话连续放音
6 分钟，`媒体 音频格式宣告 44100Hz 2ch` + `音频直通` 全部正常。

声音也是同一个原因。两份日志里 `音乐=1`，但**一个 PCM 都没有**：

```
18:48:47.113  AUDIO: 无 PCM 超过 300ms——开始补静音帧保活
18:50:15.875  AUDIO: 已停止（共发 4225 包 / 2261KB）      ← 全是补的静音帧
```

全程没有一次 `媒体 音频格式宣告`——加密态下引擎根本不打开媒体音频流。

改：`featureConfig(contentEncryption)` 默认值改回 `false`（清单仍 5 项、值为 0，
`条数 = 长度` 不变），两处 98386 日志文案从「CONTENT_ENCRYPTION=1 内容加密」改成
「CONTENT_ENCRYPTION=0 不加密」，并新增 `65642` 分支：每轮第一条打
`⚠ 引擎要求内容加密握手 0x1006a` 带 head hex。单测钉死「默认必须发 0」。

**二、停发 `0xFFFA / 0xA100 / 0xFFF0`（出画面后卡一下闪退的根因）**

11-11 三份别克日志（13:38 / 13:44 / 13:46）与宝马 iD6 成功轮逐行对齐，崩溃前 200ms
的唯一共同项是 `0xAA05` 之后的 MIB3 突发：

| 车 | 突发 | 断链 | 间隔 |
|---|---|---|---|
| 别克 13:38:14.96 | 7 条整批 | 13:38:22.97 `Connection reset` | 8.0s |
| 宝马 16:01:16.575 | 部分 | 16:01:16.613 | 40ms |

`0xA100` 在宝马那轮没发也崩，排除；交集只剩 `0xFFFA`——它是奥迪固件抓包拿到的
**字节常量**，只有 MIB3 系认。现在只保留 `0x4E0C / 0x4E0A / 0x4E0B / 0x4E09`
四条通用问候，另三条常量保留在代码里并注明恢复条件（奥迪异常时按画像单独恢复）。

**三、重认证改软发送 + 车机端 CarPlay 存活判定**

- 原来首轮 `0x4300` 没换来 `0x4301` 时的重认证，`0x1D00` 走的是带确认的常规发送；
  车机沉默 → 重传 10 次 → `packet 210 not acknowledged` → **自己拆链**（13:44:31
  实测）。等于把「试着救一次」变成「主动断开」。现在整段重认证走 `softSending`，
  重传用尽只丢帧、不拆链。
- 新增 `CarPlayUplinkHealth`：曾拿到过 `0x4301` 的车机，连续 2 轮拿不到（或 AirPlay
  事件口直接 `ECONNREFUSED`）→ 判「车机端 CarPlay 已退出」，跳过重认证、重连间隔
  16s → 60s。之前车机 WiFi 组件崩了以后，蓝牙侧仍 ACK 问候但不再给 `0x4301`，
  我们每 16 秒重认证一次、每次自拆链，死循环。

单测 603 例 0 失败。

---

### 1.2.35 —— 2026-11-11（别克/Cinemo 新协议建链逐项对齐：0x4300 解封、走确认与重传、可重认证，正式版）

本版全部围绕一件事：**让「新协议」车机（GM/Cinemo 栈，别克 E2LB / BUICK_3138、凯迪拉克 CT5）
真的迈出建链的第一步**。之前几轮的失败不是「连不上」，而是**我们从没发出过那一帧**。

**一、现场证据**

把两份别克实车日志与 11-09 宝马（NBT Evo，能连上）成功那轮逐行对齐，差距只有一个：

```
宝马 18.293 tx=0x4300（发后不管）
     18.331 rx ack=201                    车机 38ms 内确认
     19.645 NSD 发现 _airplay._tcp → 172.16.224.1:7000   （0x4300 后 17ms）
     20.389 CTRL: 车机 GET /ctrl-int/1/connect 邀请

别克 47.044 tx=0xaa05 + 问候逐条发出（车机逐条 ACK 到 seq=198，链路完全健康）
     47.050 「0x4300 本轮不发」            ← 一条都没发
     47~118 秒  PROBE ×3 全空、零邀请、零 0x4301
     ~61 秒    车机自己关 RFCOMM，重连，再来一遍
```

关键认知：**宝马的 AirPlay 服务常驻，别克的要收到 `0x4300` 才拉起**。所以
「mDNS 上看不到 `_airplay._tcp` 就不当作车机热点」是在拿结果当判据，形成循环。

**二、五处改动**

| # | 旧行为 | 现在 |
|---|---|---|
| 1 | `AvailabilityBodyMemory` 把三种报文体各判过一次「静默」后永久返回 `NONE`，`0x4300` 再也不发 | 车机自己在可收清单里声明能收 `0x4300` 时，静默记忆**不许堵**；全静默回首选形态（通用系 = 双标识体，与 `link_plus` 的 `modernBootstrap` 一致） |
| 2 | `0x4300` 一律发后不管，丢了就丢 | 「新协议 + 声明可收」改走链路确认 + 最多 **2 次重传**（RTO 4s，共 8s），并新增引擎级 `dropWhenExhausted`：补不上只把这一帧摘掉、打一行日志，**不 die、不拆链** |
| 3 | 首轮 `0x4300` 等 8s 无 `0x4301` 就进保活 | 在同一条蓝牙链路上重开一轮识别+认证（`0x1D00 → 0x1D01 → 0x1D02 → 0xAA00 段 → 0xAA05`）再宣告一次 `0x4300`，只做一次；任何一步没回立刻收手交给保活泵 |
| 4 | 发送窗口按本方声明的 `0x7F` 连发 | 改为 `min(本方, 对端)`；**对端声明零重传时不裁剪**（它不会回 ACK，套小窗 = backlog 永久卡死） |
| 5 | 可收清单之外的号照发（`0x4E0D`/`0x4E0E` 等） | 新协议车机进**严格模式**：清单外一律不发；`0x1D02` / MFi / `0x4300` 这些骨架永不裁（裁了永远连不上）。旧协议奥迪行为逐字节不变 |

另外两处一并进版：

- **AirPlay 资源归属改状态机**（`AirPlayResourceState`）：`/info.modes` 的 `transferType` /
  `takeConstraint` / `initialPermanentEntity` 决定主屏与主音频归谁，不再无条件回「永久归手机」
  （奥迪 `/info` 就带着 `transferType=1`，即车机已接管主屏）。`changeModes` / `requestUI` 统一走状态机，
  成功判据新增 `commandAccepted`：**RTSP 200 且 body `status==0`**（旧实现只看状态行，车机回
  `200 OK` + `{status:-1}` 时被当成功，现场表现是「都说成功了，过一会儿断」）。
- **入站蓝牙 socket 的物理关闭走有界池**：`Semaphore(6)` 记「在用/在关」的套接字，关闭交给 2 线程
  有界队列，额度只在 `close()` 返回后归还；额度用尽退让 500ms 再 accept。旧实现把阻塞的
  `BluetoothSocket.close()` 堆在 accept 循环里，车机反复回连时进程级 RFCOMM 配额被吃满，
  现象是「越连越差，重启 App 就好」。

**三、验证**

单测 **596 例 0 失败**（较 1.2.34 的 569 例新增 27 例：严格模式、发送窗口三条边界含「零重传对端不裁剪」、
`dropWhenExhausted` 双向边界、资源归属 8 例、重认证闭环、socket 关闭池额度）。`BUILD_TAG` 清空。

**四、上车观察点**

1. `iap2 tx=0x4300（等确认，最多重传 2 次；补不上只丢这一帧，不拆链）` —— 这一帧真的发出去了；
2. `iap2 重认证：首轮 0x4300 未换来 0x4301 …` —— 走到了重认证那一轮；
3. `CTRL: … GET /ctrl-int/1/connect` —— 车机的 ctrl 邀请，出现它才会有 `0x4301`。

若三步都走完仍无 `0x4301`，下一个怀疑对象是报文体本身（换 `MODERN_NESTED`），
而不是认证轮次或链路层。

### 1.2.34 —— 2026-11-10（撤掉画面停摆自动干预，看门狗退回「只观测」，正式版）

本版是**减法**：把 1.2.32 加进去的「画面停摆分级干预」整套拿掉。

**一、为什么撤**

1.2.32 的干预逻辑是：画面冻住 8 秒 → `requestVideoReinit()`；每 8 秒再推一次；
30 秒仍未恢复 → `client.stop()` 强制重建 CarLife 会话（阈值随次数翻倍，30→60→120 秒）。

2026-11-10 16:34 的实车日志（小米 Android 17 + Audi MMI 3232，1.2.33 包）把这三个动作全都跑了一遍，
**一次都没救到画面**，反而每一处都在误导判断：

- **空转还刷日志**：引擎退出（`7240 未监听`）之后，`requestVideoReinit()` 往一个没人监听的端口发
  98386+98311，发出去没人接，日志却仍按 8 秒节奏输出「停摆 N 秒——请求引擎重建编码器」。
  在日志里，「引擎不在」和「正在被我们抢救」长得一模一样。
- **阈值翻倍让它永远迟到**：上一轮已把阈值顶到 60 秒，第 5 轮停摆到 36 秒时「强制重建会话」
  还没到点，用户自己手动断了。救火动作比人还慢，就没有存在意义。
- **它自己会 `client.stop()`**：排障时最忌讳「观察者改变被观察对象」——一旦它动手，
  「四条通道同时 reset」到底是引擎自己重建，还是我们拆的，就分不清了。

**二、撤掉的范围**

| 位置 | 内容 |
|---|---|
| `video/StallJudge.kt` | 8s 重建 / 30s 拆会话 / 阈值翻倍的纯策略，整文件删除 |
| `video/StallRecoveryPrefs.kt` | `settings/video_stall_recovery`、`video_stall_by_frame_age` 两个偏好键，整文件删除 |
| `video/StallJudgeTest.kt` | 7 个用例，随策略一起删除 |
| `carlife/CarLifeHijack.kt` | `stallInterventions` / `lastStallReinitAt` / `stallReconnectDelay`、`isPhoneInCall()`、看门狗里整段 `StallJudge` 分支 |
| `res/layout/activity_main.xml` | 设置页「画面停摆自动恢复」整块 |
| `MainActivity.kt` | 该开关的绑定与提示 |

关键一点：**看门狗再也不会调 `client.stop()`**。这条路径现在不存在。

**三、保留的（纯诊断，无副作用）**

- 「画面源停摆 N 秒（最后一帧 Xs 前，本窗口 N 帧，零个新 IDR）……屏幕状态=点亮/锁屏」与
  「画面源恢复（停摆 N 秒）」；
- 判据仍是**最后一帧距今**，不是旧的「2 秒窗口帧数」——通话/语音接管期引擎降到 0.8fps 心跳帧时，
  旧判据按定义必然误报，新判据（心跳帧间隔 ~1.25 秒）不会；
- `VideoSender.noteWriteStall()`：帧写进锁前打点、`finally` 清零，>3 秒未返回记一行（同一笔 5 秒限流），
  只记日志、**不关 socket**。

另外把 `BUILD_TAG` 清空——1.2.33 的正式包版本行尾还挂着 `#p1`（上一轮 P1 实验的残留标记），
本版起正式包不再带尾巴。

**四、验证**

单测 **569 例 0 失败**（较 1.2.33 少 7 例，即删掉的 `StallJudgeTest`）。
`docs/archive/video-stall-recovery-20261108.md` 顶部已标注「只作历史记录」，当前实现以代码为准。

### 1.2.33 —— 2026-11-10（链路层认得出「车机拒绝」：`FF 55` 握手族不再被静默丢弃，正式版）

只改一件事，但改的是排查体验：**把「车机明确说不兼容」从「日志里根本不存在」变成 1 秒内一行原因。**

**一、症状：等 60 秒，然后什么都不知道**

在某些车机上连上去后没有画面、没有报错，日志从头到尾只有「协商无进展」，然后等上层 60 秒预算耗尽、
拆链、重连、再来一遍。原因不在我们的超时，而在**我们把车机的回答整个丢掉了**：
读帧头只认 `FF 5A`，`FF 55` 那一族被帧头扫描逐字节跳过，一个字节都没进过状态机。

**二、`FF 55` 和 `FF 5A` 是两族报文，不是同一族的变体**

`FF 5A` 是链路数据帧；`FF 55` 是握手/探测族，其中：

| 报文 | 形态 | 含义 |
| --- | --- | --- |
| DETECT marker | `FF 55 02 00 EE 10`（6 字节定长） | 唤醒/探测，车机可能每秒重发上百次，正常，忽略 |
| 握手应答 | `FF 55` + u16LE 载荷长度 + 载荷 | 对端对握手的回答——**「我不支持你」就在这里** |

车机侧路径（MIB3 SW3874，`iap2::CIAP2LinkHandshake`，状态机 `UNITIALIZED / HANDSHAKING /
NEGOTIATING_PARAMETER / INITIALIZED / UNSUPPORTED`）是 `sendHandshake → evaluateHandshakeAnswer →
不兼容时 sendLackOfBackwardCompatibility`，那句「不兼容」正是以**非 marker 的 `FF55`** 发出。
另一条确定性证据是 LSP 首字节 `LinkVersion`（7 个链路参数里的第一项）。

**三、这版怎么处置**

1. 认出 marker → 丢弃、**不回调**。它每秒重发，回调只会刷屏；
2. 非 marker 且长度字段可读 → 计一次握手应答，`onPeerHandshake` 把原始字节打进日志；
   **累计 2 次、且一条 LSP 都还没采纳**（说明参数协商根本没开始）→ 判 `peer rejected link` 立即终止；
3. 长度读不出合理值（截断的 `FF5A`、别的端序）→ 只记诊断、**不计入拒绝**，丢 2 字节继续扫描；
4. 对端 LSP 的 `LinkVersion != 1` → **立即**终止，不等第二次（这是确定性证据）。

**四、为什么不「见一个怪包就拆链」**

链路层最怕误杀：正常链路里也有截断、粘连、别的端序的字节序列。所以判据是「**两次 + 参数协商尚未开始**」
两个条件同时成立，而不是见到 `FF 55` 就断。真要退回旧行为，`Iap2LinkEngine.failFastOnHandshakeRejection
= false` 即可——只记日志、不终止。

**五、验证**

- 新增 6 个单测：一次拒绝不算、两次拒绝要断、`LinkVersion=2` 立即断、marker 连发 5 个不杀、
  已采纳 LSP 之后怪包不杀、单字节拆包也能认出；全量 **576 例 0 失败**。
- `Iap2LinkChannel`（真实蓝牙链路）与 `VirtualIap2Link`（测试台）两条链路都接了诊断日志，
  两个入口行为一致。
- 规格与证据记入 `docs/current/CARPLAY-WIRELESS-HEADUNIT-SPEC.md` §2.3.1。

### 1.2.32 —— 2026-11-09（车机麦克风上行 + 语音键判据可读 + 画面停摆分级干预，正式版）

本版四条线：**把车机麦克风接进来**、**让语音键的断点可判读**、**让被提示音打断的音频/停住的画面自己回来**，
外加社区 PR #20 的构建可移植与 issue #14 的流顺序修复。

**一、车机麦克风上行：方向之前是错的，这版改对**

1.2.31 里的探针假设「另开一路 `input=true` 的流」，这个方向错了。xcertplay 的接收端实现与注释
确认了真 iPhone 的做法：把**自己的 UDP 端口**写进 `type=100` 主音频流的 `dataPort`，车机看到端口
就往这里推（"input port, rather than the downlink category, signals that the phone requests a mic"）。

- `runAudioStream` 新增 `micPort`：>0 时才在 stream dict 里写 `dataPort`；默认 0 = 纯下行，
  与 1.2.31 行为**完全一致**，是可选字段，随时可回退；
- 新增 `audio/MicUplink`：绑本地 UDP 端口 → 派生
  `HKDF-SHA512(shared, "DataStream-Salt<connId>", "DataStream-Input-Encryption-Key")` → 收包 →
  解 `[RTP 头][ChaCha20-Poly1305 + 16B tag][8B 尾部 nonce]`（AAD = 头 `[4..12)`）→
  大端 s16 换序（LPCM 是大端）→ 缓冲（上限 20 秒）；
- 首包按 **5 种格式假设**依次试解（尾部 nonce 小端 / 大端、无尾部用计数器、AAD 有无），
  Poly1305 tag 命中即锁定并打日志——各家实现这三处不一致，验一次要等上车；
  RTP 头长度按 CC / 扩展位动态算，不硬切 12；
- PCM 落 `下载/CarPToCarL/CarPToCarL-mic-<时间>.wav`（MediaStore，无需权限）。车机到底推不推、
  解出来是不是人声，下车听一遍就知道——不用再猜；
- 流重建 / 换档时新 SETUP 继续带同一端口并 `updateKey()`（盐是 streamConnectionID，换流必换密钥）；
- 旧的独立 `input=true` 探针停用：它会多建一条同类型流去抢车机资源。

> **边界说清**：本版只完成「收 + 解 + 落盘」。把 PCM 注入 CarLife+ 引擎（9242 通道）留给下一版，
> 真车也还没验过车机是否真的往这个端口推流。

**二、语音键：从「靠猜」到「有现成证据」**

上一轮我判错了：说「这台车机完全没发语音键」，而用户贴的日志里 08:52:56 的 `requestSiri` 明明按了
7108ms、松手也发了 `0x22`——我依据的两份导出是「仅本次启动」范围（09:26–09:32 / 09:36–09:37），
08:52 那次会话根本不在窗口内。**教训：先看导出范围，再下结论。**

真正的断点在 CarLife+ 引擎侧：`0x68008` 送达后引擎没起语音。字节码实证其判定链是
`CarlifeCarHardKeyCode.parseFrom → ReverseHardKeyChannelManager.transferKeyCodeIfNeed →
CarlifeTouchManager.onHardKeyCodeEvent`，`checkCarLifeChannelStatus()` 不过就直接丢键；另有按车机
渠道号禁用语音硬键的白名单（20082120 / 20742105）。

- `CarLifeProtocol` 新增 `Module`（1 电话 / 2 导航 / 3 音乐 / **4 语音** / 6 麦克风 / 8 巡航 / 9 跟车），
  取自 `ModuleStatusManage.<init>` 的 `ModuleStatusModel(id, 0)`；
- `65574` 以前只回 `98344`、零日志；现在**变化时**打一行模块状态，并对语音模块单独点名
  （`=1` 引擎已进语音态 / `=0` 命令被判无效）——这是「`0x21` 有没有被接住」的唯一现成证据；
- `docs/archive/carlife-voice-siri-20261104.md` 第 7 节整段重写，附两个零成本对照实验
  （点 CarLife+ 自己的语音按钮，看模块状态变不变）。

**三、微信提示音把音乐卡一下：311ms 的空档没补包**

车机日志里只有一次完整中断（09:29:45）：

```
45.458  媒体 引擎音频停止（0x30003）——来电或音频路由被切走
        …311ms、一个音频包都没有…
45.768  媒体 音频格式宣告 44100Hz 2ch 16bit
45.769  媒体 引擎音频开始（0x30002）
```

两条原因叠在一起：CarLife+ 为切换音频路由**自己停掉媒体 PCM**（改不了），而我们在这 311ms 里
**一个包都不发**——`AudioSender` 的静音保活阈值是 300ms（`IDLE_FILL_AFTER_MILLIS`），几乎刚好
没赶上。车机 jitter buffer 被排空，恢复瞬间要重新缓冲，听感就是「卡一下」而不是「静音 0.3 秒」。
现在引擎停时把阈值压到 0（`beginIdleFill`）、补帧上限提到 16 帧 / tick，恢复时不再需要重新对齐
（`onEngineAudioGate` 只有停 ≥2s 才 `resyncAnchor`）。详见 `docs/archive/wechat-notify-audio-stall-20261109.md`。

**四、画面停住之后，不再只是「等它自己好」**

参考同源项目 AMCar 1.0.48 的 `startStallWatchdog()`，差异只在「冻住之后怎么办」：

- **判据**：从「2 秒窗口帧数 < 4」改成「最后一帧距今」。来电 / 语音接管期引擎降到 0.8fps 心跳帧，
  24 秒窗口里只有约 1.6 帧，旧判据必然误判；心跳帧间距约 1.25 秒也不该算停摆。真冻住仍是 8 秒触发，
  「本轮一帧未收到」（-1）继续不判，避免引擎刚起来就被拆。旧判据留在
  `StallRecoveryPrefs.judgeByFrameAge=false` 后可回退；
- **行为**：从只观测改成分级干预——8s 请求重建编码器、每 8s 轻推、30s 翻倍封顶 120s 强制重建会话。
  依据是 AMCar 1.0.15 的真机结论：不干预时停摆最长 128 秒，且每次自然恢复都伴随新会话。
  通话中（`MODE_IN_CALL` / `IN_COMMUNICATION` / `RINGTONE`）不干预；同一次停摆只拆一次；
- **写卡死可观测**：`noteWriteStall()` 在进锁前记时间、`finally` 清零，超过 3s 未返回记一行。
  永久阻塞的写不会进任何「已完成」统计，日志上与「引擎没出帧」完全同形，而两者处置相反；
- 停摆日志带手机屏幕状态（`isInteractive` / `isKeyguardLocked`，无需权限），用来区分「手机侧画面被
  占用」与「链路/引擎问题」；
- 设置页新增「画面停摆自动恢复」开关（默认开），关掉即回到只记日志。

**五、其它**

- **流顺序按接收端学（修 issue #14）**：JYBOX-80 / 沃尔沃 Sensus 上「屏幕 RECORD 成功、音频 SETUP
  也成功，但为把音频纳入会话而补发的第二次 RECORD 被 500」，接收端随即关掉自己的 AirPlay 服务。
  两条顺序各有各的死法（RECORD 优先会被 MIB3 的 2s 看门狗拆链，音频优先则是这个新型号唯一能走的），
  所以不取全局默认：型号快路径（magic-car-link / jybox）+ 默认档那一轮学出来的结论
  （补发 RECORD 非 200 就记住该接收端用音频优先，连第一次 RECORD 都非 200 则反向纠正），
  三行日志可判读（`STREAM: 顺序 = …`）；
- **尺寸声明对齐 AMCar**：默认只写解码尺寸、视口 32..48 整段留 0（原来「解码 + 视口分离声明」只是
  对方一个非常规档）。`VideoCanvasMode` 由 boolean 改三态（`raw` 新默认 / `stream` 原默认留 A/B / `car`），
  偏好值向后兼容。视口只是头部元数据，三种形态送出去的 H.264 帧完全一样；
- **认证：网络可复用、认证不继承**：新增 `FreshAuthPolicy`，同一接收端连续 2 轮未建立会话 → 下一轮
  清掉 `PairingMemory` 的结论、强制走完整 pair-setup（成功一轮归零，换接收端归零，用户取消不计）；
  每次发 `VideoConfig` 打一行 `coded / visible / declared` 三值诊断，判据改成 declared vs visible；
- **构建可移植**（社区 PR #20）：`distributionUrl` 回到官方源、去掉写死的本机路径，fork 者与 CI
  无需作者环境也能构建；
- 单测 **566 例 0 失败**（新增 MicUplink 解包 8 例、StallJudge 7 例、StreamOrderMemory 与尺寸声明
  三态若干），`assembleRelease` 通过。

### 1.2.31 —— 2026-11-08（WiFi 入网改「静默自动连」+ 超时宽限 + 权限一次申请，正式版）

一条主线贯穿本版：**车上没人点屏，入网却每一步都在等人点**。这版把整条链路改成能自己走完，
并顺带修掉两个**会绑错网 / 会丢断线回调**的实质 bug。

**一、1.0.7 是怎么「不用点」就连上的**

1.0.7 的入网只有一条路：直接发 `WifiNetworkSpecifier`，没有任何确认弹窗，也不需要建议授权。
用户实测**确实不用点任何东西就能连上**——说明系统对该热点已有授权/关联记录时，
`requestNetwork` 会被**静默满足**、不弹框。真正要人点的，是后来我们自己在失败分支上
加的那些对话框（「重试 / 打开 WLAN 设置」「清除保存 / 保留」）。

**二、入网顺序回到 1.0.7，建议通道只做兜底**

| 顺位 | 做法 | 要不要人 |
| --- | --- | --- |
| 1 复用 | 系统已连在该热点（已保存网络 / 上轮残留）→ 只 `bindProcessToNetwork` | 零交互 |
| 2 specifier | 直接发 `WifiNetworkSpecifier`——**与 1.0.7 完全同一条路**，有既有授权时静默满足 | 零交互 |
| 3 建议兜底 | 只有 specifier 真进不来（`Unavailable`）才登记 `WifiNetworkSuggestion`，等系统自己关联 | 零交互 |

> 上一版曾把「建议」排在 specifier 之前，依据是 2026-10-29 宝马 iD9 日志里
> 「specifier 每次都弹框」的结论。但那条结论与本机实测不符：建议层排在前面会**每轮先白等
> 12 秒**，反而把 1.0.7 那条快路挤掉。现在按实测纠正——specifier 先上，建议只在失败后兜底。

**三、超时宽限：原先等于每轮都比系统早 0.7 秒放弃**

同一台手机（HONOR WKL-AN20）对同一台车（BMW94841 / NBT EVO）的参考日志里，入网实测耗时
**15.729 秒**（`13:05:23.407 尝试静默加入` → `13:05:39.136 ✓ 已绑定网络`），而旧窗口是
`SPECIFIER_JOIN_TIMEOUT_MS = 15_000L`，且**对所有车机通用**。超时分支第一件事是
`release()`（注销 `NetworkCallback` + `bindProcessToNetwork(null)`）——系统刚建好的网络连带
回调一起被扔掉，下一轮从零再来，界面永远是「正在加入车机热点…」。

改动：`joinCarPlayNetwork` 新增 `graceMillis`（默认 0，其它调用方行为不变），正式窗口到点后
**先不解绑**、继续等 20 秒宽限；`onUnavailable`（系统明确判定不可用）不享受宽限，立即返回，
失败提示不会因此变慢。抽出 `awaitJoin()` 统一「成功/超时/取消」三态，避免两份几乎一样的
循环在其中一份漏掉取消判断。

**四、顺手修掉的两个真 bug**

| Bug | 后果 | 修法 |
| --- | --- | --- |
| 「绑定当前 WiFi」按 `TRANSPORT_WIFI` 泛匹配 | 手机同时挂着家里 WiFi 时绑到**错的那条**：AirPlay 必然连不上，且其它应用瞬间断网 | 删除该函数，统一 `adoptAssociated` **按 SSID 精确**找网络再绑；探针 `probeAirplayOnCurrentWifi` 一并换掉 |
| 静默绑定不走 `requestNetwork` | 丢掉 `onLost` → **被动断开的自动重绑整条链路失效**（热点关闭时一行日志都没有） | 新增 `watchLoss()`，用 `registerNetworkCallback` 只监听断线 |

另外 `adoptAssociated` 要求 `linkReady()`（网络已拿到地址）：刚关联、DHCP 未回时绑上去建
socket 必然失败。

**五、删掉的手动路径**

`promptSpecifierFailed`（重试 / 打开 WLAN 设置）→ `retryJoinSpecifierSilently` 自动重试 2 次；
`promptForgetSavedNetworkIfAny`（清除保存 / 保留）→ 只记日志、**一律保留**（保留反而能让系统
进范围自动连，正好走第 1 层）；`legacyJoinCarWifi` 的确认框；`manualJoinCarWifi` 与
`copyHotspotPsk`（复制密码 + 跳 WLAN 设置 = 纯手动）；`waitForManualWifiThenContinue` 里的跳
设置页；保活期「检测到已连接 X，按车机热点继续？」弹窗。现在**只剩「WiFi 未开启」还会弹框**，
且该分支因没有 shell 权限实际走不到。

`SilentJoinPolicy`（新增，纯逻辑 + 5 例单测）：建议未授权时静默每轮必白等 12 秒，而车机只等
约 27 秒就拆链——所以静默**连续失败 2 次**才降级到确认框路径，成功一次即归零。

**六、系统权限框 4 次 → 1 次**

装包后仍看到「要与 CarPToCarL 配合的设备」。查证：这句话**不在本仓库**任何代码或资源里
（`grep 配合` 只命中注释），它是 Android「附近的设备」权限组的**系统**授权框——标题里带应用名，
由 `BLUETOOTH_CONNECT` / `NEARBY_WIFI_DEVICES` 触发。1.0.7 的权限清单与现在完全一致，
所以不是这版引入的；**真正的问题是弹得太多**：同一权限组被拆成多次请求，系统只能一个个弹。

| 位置 | 申请什么 | 现场感受 |
| --- | --- | --- |
| `onCreate` | `BLUETOOTH_CONNECT` | 每打开一次 App 弹一次 |
| `ensureBluetoothReady` | `BLUETOOTH_CONNECT` | 与上一条同组，又一个框 |
| `ensureWifiLocationReady` | `NEARBY_WIFI_DEVICES` | 同组，第三个框 |
| `startConnectionNow` | `POST_NOTIFICATIONS` | 直到授予为止，每次点连接都问 |

改法：

- 新增 `connectionPermissionLauncher`（`RequestMultiplePermissions`）与 `requiredConnectionPermissions()`：
  13+ 一次请求 `BLUETOOTH_CONNECT` + `NEARBY_WIFI_DEVICES`，12/12L 请求 `BLUETOOTH_CONNECT` +
  `ACCESS_FINE_LOCATION`。**同组权限放进同一次请求，系统只显示一个框**。
- `ensureBluetoothReady` 变成「一次申请 → 位置服务（仅 12/12L）→ 蓝牙开关 → 放行」；
  删掉 `ensureWifiLocationReady` 及其 `locationPermissionLauncher` / `nearbyWifiPermissionLauncher` /
  `pendingStartAfterLocationPermission` / `pendingStartAfterBtPermission`（收进 `pendingStartAfterPermission`）。
- 删掉 `onCreate` 的「启动即申请蓝牙权限」：改成真正要用（点启动连接 / 自动连接）时才问。
- 被拒后**不再重复弹系统框**（系统从第三次起自己就不显示了，调用只会立刻返回未授权，
  白白让人觉得程序在反复索要）：`connectionPermissionDenied` 记住本进程已拒，
  改为一次自家提示（说明缺哪一项 + 「去设置」直达应用详情页），`permissionHintShown` 保证只弹一次。
- `POST_NOTIFICATIONS` 改成每进程只问一次，拒绝后不再纠缠（它不影响连接）。
- 「蓝牙兼容模式」开关改用分组申请，且不置 pending（不会误触发连接）。

绕不过的那一次：这是 Android 系统级授权，只能用户点一次「允许」。真要彻底去掉，
得改用 `WifiNetworkSuggestion` 全量兜底（照样有首次授权）或让用户手工入网，代价都比一次点击大。

**验证**：`:app:assembleRelease` + `:app:testReleaseUnitTest` 通过，单测 **530 例 0 失败**。
真车待验（测试包阶段用 `BUILD_TAG` 做了区分，正式版已清空）。

> **本版为同日重发**：版本号仍是 `1.2.31`（`versionCode` 10231 不变，可直接覆盖安装同日早先的
> 1.2.31），Release 资产已整体替换为新包（13,668,873 B，sha256 `42f2640d…`）。
> 之所以不升号：这一版还没真正上车验收，先把手上这个包修干净再往上加号。

### 1.2.30 —— 2026-11-08（按车机 `0x1D01` 声明分派 + 宝马适配 + 移除 EA 支线，正式版）

1.2.29 之后连续三轮改动，主线从「只把车机声明打进日志」推进到「按声明分派」，同时并入
一份宝马适配 fork 的实测结论、删掉一条用不上的支线。**奥迪 / 通用系既有主链路未动**，
唯一会直接影响已跑通车型的是「首帧后不再补发 RECORD」（见下）。

**一、车机声明终于参与发送决策**

车机在 `0x1D01` 里声明「会发什么（参 6）/ 可收什么（参 7）/ 支持什么组件（参 12/13/24/30）」，
运行时还会用 `Start…Updates` 动态点名要手机推状态；此前项目只有 `/info` 与 mDNS 两层驱动行为。

| 改动 | 说明 |
| --- | --- |
| `AccessoryDeclaration` | 跨蓝牙 / WiFi 隧道的声明快照单例——蓝牙的 `0x1D01` 比隧道布防早约 5.5 秒，裁突发必须用它；`startConnection()` 每轮 reset，不拿上一台车的清单裁这一台 |
| 越权取证下沉 | `noteSend()` 装在四个发送出口（蓝牙 `send`/`sendFireAndForget`、隧道 `sendCsmLocked`/`sendRawCsmLocked`），隧道侧此前连 WARN 都不打 |
| **唯一硬裁** | 只裁 `0xA100` / `0xFFF0`：宝马 NBT Evo / iD6、通用系 Cinemo 都没声明可收，整批发过去 42~116ms 内事件通道 EOF、AirPlay 服务重启（mDNS `pi` 变化）。**只裁这两条，不关整条隧道**——宝马会连发 SYN marker 等会话表，关掉换来的是一直黑屏 |
| 判据不变 | 清单只能证明「有」不能证明「没有」（奥迪 3315 只列 5 项却完整支持 `0x5702`）→ 其余越权消息照发，只记 `UNSOLICITED_MESSAGE` WARN；清单未到时全部按未知放行 |
| 组件声明 | 解析语言 / 无线 CarPlay 组件 / 导航显示组件进画像「依据」，暂不参与 `era`/`wifiGen` 硬判定（部分车机走私有编号）；`0x4E0A` 语言按声明规范化为 ISO 639-1 两字母码，无声明时保留原兜底 |
| 订阅应答 | 新增 `Iap2SubscriptionReplies`，蓝牙侧补 `0x4157→0x4158`、`0x4154→0x4155`、`0x4170→0x4171`、`0x5200→0x5201`，与隧道侧共用同一份空态字节；导航只回 `0x5201` **空体**保住控制通道，没有 maneuver 数据源就不编造报文 |

按用户要求**排除参数 10 的 EA 协议组**：不解析、不恢复 EA 会话。文档同步 `docs/current/PROTOCOL-NOTES.md` §15、
规格文档 §2.7 / §2.8 / 附录 E。

**二、并入宝马 fork 三项修复**（`docs/archive/bmw-fork-port-20261108.md`，来源实测 BMW 94841 / G38 NBT EVO
连续推流 670 秒；用户选择三项全局生效、不做车型开关）

1. **CarPlay 标记 SDP 常驻**：`BtCompatPrefs` 默认值 `false → true`，App 启动即注册
   `2d8d2466-…` + `02030302-…` 两条占位记录并常开 iAP2 监听。车机把设备判成
   「不支持 Apple CarPlay」发生在 discovery/配对阶段，等点「启动连接」再注册已经晚了。
   设置里开关仍在，关掉即回旧行为。
2. **音频配置守卫**：`BtProfiles.guardAudioProfiles()` 每 1.5 秒复查目标车机的 HFP/A2DP/LE Audio，
   在线就断开（车机自己会拉回来，一次性 disconnect 不够）；退出条件含 iAP2 bring-up 完成、
   开始推流、盯满 5 分钟。新增 `AudioProfileGuardPolicy` 纯逻辑与 4 例单测。
3. **首帧后不再补发 assertModes + RECORD**：这段本是给奥迪 4580「连接成功但黑屏」加的，
   但宝马 NBT EVO 会在首帧后重发 RECORD 时直接关掉视频通道。原实现留在注释里。

> ⚠️ 已知取舍：奥迪 4580/4910 那层「重建屏激活」兜底随之失效（用户已知情并接受），
> 若复现「状态栏说在推流、车机黑屏」，按 `installNowPlayingBridge()` 里的注释接回即可。

**三、整体移除 MIB3 EA 车机控制支线**

按用户要求连协议层 EA 会话一起删：删掉整个 `mib3/` 包（控制面板 / viwi 编解码 / EA 隧道）、
`Iap2SenderSession` 的 EA 解析与 `0xEA00~0xEA04` 收发、相关常量与回调。
**刻意保留**链路层对车机声明的 `{1:control, 2:EA}` 会话表 ACK 与 2 号会话数据帧的 ACK——
前者是 iAP2 链路协商硬要求，后者不确认会让对端不停重传拖慢控制会话。
三份 EA 文档加废弃横幅留作历史取证。

**验证**：`:app:assembleRelease` 通过，单测 **525 例 0 失败**（1.2.29 的 518 例 − 删除 EA/viwi 17 例
+ 音频守卫 4 例 + 声明分派 20 例）。宝马 iD6、奥迪 MIB3 需真机复测：
现在 `0xAA05` 后的突发会自动少发 `0xA100`/`0xFFF0`，其余 5 条照发。

### 1.2.29 —— 2026-11-07（身份对齐：`0x4E09` 固定报 iPhone、链路初始序号随机，正式版）

1.2.28 发版后接着跑 myCadillac 与别克 E2LB，两处都指向同一个问题：**车机眼里的「我们是谁」**
对不上。本版只改这两点 + 补一份手册对照，主链路其余部分一处未动。

**一、`0x4E09` 自报身份固定 `iPhone`，与蓝牙名彻底解耦**

| 项 | 内容 |
|---|---|
| 起因 | 车机蓝牙列表把本机显示成「未知设备」，1.2.28 当天把 `0x4E09` 的 device name 改成本机蓝牙名（`BKQ-AN10`）——展示是修好了，但换掉了「我们是谁」这个最不该动的东西 |
| 证据 | 真机 Frida 抓包（MIB3 隧道 `VirtualIap2Link` 同款常量）与市售盒子在这一层发的都是 `iPhone`；`0x4E09` 是身份声明，不是展示名 |
| 修法 | 新增常量 `Iap2SenderSession.IAP2_DEVICE_NAME = "iPhone"`，构造参数 `deviceName` **直接删掉**（少一个能传错的口子）；`DeviceIdentity.ensureUsableBluetoothName()` 只负责蓝牙名，并过滤占位名（未知设备/未命名/unknown/`null`/`N/A`/`android`） |
| 防回归 | 单测 `deviceInformationUpdateAlwaysReportsIPhone`：`MockAccessory` 记录 `0x4E09` 报文体，断言全文都是 `iPhone` |

蓝牙名与身份分开之后，「未知设备」仍由 `ensureUsableBluetoothName()` 兜底改名解决，两条路不再互相牵制。

**二、iAP2 链路初始序号改为随机**

myCadillac 13 轮重连里，486 个 SYN 字节**完全一致**（`seq=99`），车机连链路层 SYN-ACK 都不给。
此前初始序号是常量 `Iap2LinkEngine.INITIAL_SEQUENCE = 99`，所有链路、所有重连都一样。

| 项 | 内容 |
|---|---|
| 依据 | 手册 §4.3：初始序号 0–255 随机取；真机与 catplay `take_own_seq` 亦然 |
| 修法 | `sentSequence = SecureRandom().nextInt(0x100)`，每条链路新建时取一次；对端本来就是用 `ack` 回显「期望的下一个」，与初值无关，改这个不动任何账法 |
| 单测 | `Iap2LinkEngineTest` 改为「以本方 SYN 的 seq 为基准 +1（模 256）」断言，不再硬编码 `99/100` |

**三、附《CarPlay 车机开发手册》对照核查（`docs/archive/carplay-manual-crosscheck-20261107.md`）**

把外部手册针对发送端主链路（蓝牙 iAP2 → Wi-Fi 凭证 → AirPlay 会话）的建议逐条核了一遍：
**10 处候选改动，采纳 1 处，明确不采纳 9 处**，不采纳的每一条都写了本项目实车证据
（负载 CRC-16、SYN 发起方、认证先于识别、`0x5702` 方向、EIR 字节序、会话 ID、SYN 3 次判死等）。
同时指出手册自身两处硬错误：EIR 两列写反、`0x5702` 角色写反。

### 1.2.28 —— 2026-11-07（通用系现场四项修复：SSID 兜底 / MFi 序列号握手 / mDNS 探测 / 只认苹果车机开关，正式版）

1.2.27 发布后连续跑了六轮别克 E2LB（`BUICK_8948`，Cinemo 栈）实车日志，本版全部改动都由
日志里可复现的现象驱动，**奥迪 / 宝马 / DiPlay 测试台已跑通的路径一处未动**。

**一、等 `0x4301` 期间读不到 SSID：唯一的兜底路被代码堵死**

等待期日志每 30 秒都在写 `Wi-Fi=已开但未连接任何网络`，可同一份日志里
`WIFI: wifi=[wlan0/10.154.116.159] default=wlan0/…`——手机其实挂在车机热点上。

| 项 | 内容 |
|---|---|
| 根因 | `shellWifiStatus()` 只走 `cmd wifi status`；Shizuku 移除后普通应用身份跑不了这条命令，`ok=false` 直接返回 SSID=null |
| 后果 | 「检测到已连接 XXX，按车机热点继续」弹窗**要求 SSID 非空**才触发 → 手动入网 + mDNS 邀请这条完全不依赖 `0x4301` 的路，整份日志里一次都没跑到 |
| 修法 | 新增 `frameworkWifiStatus()` 兜底：`ConnectivityManager` → `NetworkCapabilities.transportInfo` → `WifiInfo.ssid`，只需定位/附近设备权限；读不到**仍返回 null**，不猜（绑错网比不绑更糟） |
| 日志 | 区分「未连网络」与「读不到 SSID」，等待期提示去车机「连接 → 车辆热点」抄 SSID/密码 |

**二、通用系新协议代对齐参考实现（`link_plus` 的 `modernBootstrap`）**

这两台车的现场形态一致：识别、MFi、问候全部通过，车机最后一次 ACK 停在问候的最后一帧
（`ack=110`），其后的 `0x4300` 连链路层 ACK 都拿不到，`0x4301/0x6800/0x5000` 全程零条。
逐行对照同源工程后发现三处差异，全部补齐：

| 改动 | 旧行为 | 新行为 |
|---|---|---|
| MFi 先要序列号 | 直接 `0xAA00` 要证书 | 车机 `0x1D01` 的「会发」清单里列了 `0xAA06` 时，先发**带空 param0** 的 `0xAA00`，收到 `0xAA06` 认证序列号后再要完整证书（车机「发序列号」分支此前 6 轮 0 次被触发） |
| `0x4300` 时机 | `awaitOptionalHid` 在 `0x6800` 上空等 2 秒，`0x4300` 被压到 `0x1D02` 之后约 2.7 秒 | 新协议代问候完**立刻**发；晚到的 `0x6800` 由接收循环就地应答（`respondToStartHid`），HID 通道不会丢 |
| 问候顺序与语言 | 名称 → 语言(`zh-CN`) → … | 新代：UUID → 时间 → 语言(`zh`) → 名称；旧代（奥迪等）保持原顺序与 `zh-CN` |

> 报文体形态这条线到此为止：无线单标识（`MODERN_NESTED`）、有线标识（`LEGACY_FLAT`）、
> 两段 group（`DUAL_GROUPS`）**三种都试过**，全部被车机 ACK、全部无回应。
> 详见 `docs/archive/gm-4300-dual-identifier-20261107.md` §6——不要再试第四种。

**三、保活期在 WiFi 侧找一次车机 AirPlay**

手机挂在车机热点上 6 分钟，我们一个 WiFi 侧的包都没发过，「车机到底起没起 AirPlay」
在日志里查不到，这是排查时最大的盲区。新增：等 `0x4301` 期间每 **30 秒**在当前网络里
探一次 `_airplay._tcp`——找到就直接走 AirPlay（不依赖 `0x4301`），找不到也留下
`PROBE #n: 没有 _airplay._tcp` 这条硬证据。

**四、新开关：兼容「只认苹果设备」的车机（默认关）**

宝马 iD6 在蓝牙列表里直接给本机打「设备不支持 Apple CarPlay」，这句判定发生在 iAP2 之前
——改 `0x4300` / 识别顺序在这条路径上全无作用，它看的是发现层（EIR 里的 iPhone CarPlay
UUID、SDP 里的 Wireless iAP v2）。Android 应用层写不了 EIR，能做的只有 SDP 占位与
「别让车机看不到服务」：

- 开关打开时额外注册两条占位记录（CarPlay `2d8d2466-…`、Wireless iAP v2 `02030302-…`），
  不做任何协议，连进来只记日志并立即关闭——那行 `BT-PROBE` 就是「车机确实在看这个 UUID」的铁证；
- 监听常开：`Iap2BluetoothServer.start()` 幂等对齐占位记录，`SessionController` 在 App 启动时即挂
  监听，30s 看门狗自愈——按「先配对、后开 App」的顺序操作时车机那一瞥不再什么都看不到；
- 区分「挂着等」与「有会话」（`idleListening`）：`isSessionRunning()` 不再把挂机监听算作会话，
  否则自动重连会被自己挡掉、通知栏误报「已连上」；手动断开置 `compatSuppressed`，看门狗不得自动挂回；
- 顺手修 `Iap2BluetoothServer.acceptLoop`：`IOException` 退出时没把 `running` 置回 false，
  导致 `isRunning` 说谎、`start()` 永久短路（监听假死）——常开监听依赖此修复。

**五、构建标记与测试**

同一 `appVersionName` 下当天出过 5 个测试包，11:41 那轮就因日志头只写 `1.2.27` 而误判
「新包已生效」，白跑一轮实车。新增 `AppVersion.BUILD_TAG`，日志头显示 `1.2.28 #标记`
（正式版为空），以后同版本号的测试包可直接分辨。单测 **517 例 0 失败**（新增 7 例：
`BtIdentityProbeTest` 6、`Iap2SenderSessionTest` 的 MFi 序列号握手 1）。

**仍未解决**：别克 E2LB 在三种 `0x4300` 报文体、`0xAA06` 序列号握手、提前 `0x4300` 全部到位后
依然只有 `0x1d01/0xaa01/0xaa03` 三条主动消息；若下一轮 `PROBE` 显示车机热点上**没有**
`_airplay._tcp`，即可判定是车机侧 CarPlay 应用未被唤醒，与我们的 iAP2 帧无关。

### 1.2.27 —— 2026-11-07（新旧协议自动切换 + 协议一致性审计，正式版）

依据新增的 `docs/current/CARPLAY-WIRELESS-HEADUNIT-SPEC.md`（车机端/接收端视角的无线 CarPlay
规范），把「新旧协议差异」全部收口成**一处判定**，并把每一处「规范要求」与「车机实际
回的」不一致落成可导出的问题清单。协议报文内容与顺序不变。
（1.2.26 为 `switch-pool-auto` 测试线专用号，未进主线，故主线顺延至 1.2.27。）

**一、判据收口：画像成为唯一开关**

改动前新旧判定散在三处：`ReceiverProfile` 算出 era 只写日志、`SessionController` 自己
读 TXT bit38、`AirPlayFeatures.supportsPairing` 又被单独调用一次。三者一旦不一致，就会
出现「画像判定老车机、连接逻辑却去跑 pair-setup 空转 120s」这类事故。现在
`ReceiverProfile` 新增 `PairingPolicy`（era → 策略的**唯一映射**）与 `dispatchSummary`，
`SessionController` 改为查画像结论，不再自己解析能力位。

**二、换固件自动换代（`protocol/ProtocolGeneration`）**

按车机身份（name+model+manufacturer）持久化 `era|wifiGen|srcvers|features` 快照。
关键约束：**只有「已知 → 已知且不同」才算换代**。`0x1D01`（蓝牙）与 mDNS 到达顺序不
固定，先到的那一方必然有一侧是 UNKNOWN，把 UNKNOWN→已知 也算换代会导致每台车第一次
连上都误报。真换代时：按新一代协议重新分派 + 作废该车机旧 MFi 档位记忆（`MfiLengthMemory.forget`），
避免「升级固件后这台车突然连不上、只能清数据重来」。

**三、协议审计（`protocol/ProtocolAudit`）**

9 个审计码，每个都绑定规范章节号，实时输出、可 grep、可导出：

| 码 | 含义 | 依据 |
|---|---|---|
| `WIFI_GEN_MISMATCH` | 画像判的 WiFi 凭据代际与车机实际回的消息号不符 | SPEC §2.10 |
| `LEGACY_WIFI_SILENT` | 判为旧代际但 `0x5703` 在窗口内完全没来 | SPEC §2.10 |
| `PAIRING_POLICY_MISMATCH` | 实际走的配对/明文路径与画像结论不一致 | SPEC §3.3 |
| `MFI_LENGTH_REJECTED` | MFi 挑战长度被车机确定性拒绝 | SPEC §2.9 |
| `FEATURES_TXT_VS_INFO` | mDNS TXT 的 features 与 `/info` 的 features 不一致 | SPEC §3.2 |
| `DEVICE_ID_MISMATCH` | TXT deviceID 与 `/info` deviceID 不一致 | SPEC §3.2 |
| `UNSOLICITED_MESSAGE` | 发了对端 `0x1D01` 未声明可收的消息 | SPEC §2.8 / §7 |
| `NO_ENDPOINT_ADDRESS` | 端点没有任何可用地址（仅 IPv6 / 地址为空） | SPEC §3.3 |
| `ERA_SWITCHED` | 该车机协议代际发生翻转（换固件） | SPEC §6 |

日志固定格式，同 `(码, 细节)` 一轮只记一次（`0x5702` 重发、端点热更新不会刷屏）：

```
PROTO! WARN [WIFI_GEN_MISMATCH] 新旧 WiFi 凭据代际判错 —— 画像判 wifiGen=NEW（等 0x4301），
车机却回了 0x5703（依据 SPEC §2.10 / §7；证据 ssid=AUDI_MMI_5G 信道=149）

PROTO 审计（会话退役）：共 2 项（1 警告 / 1 提示）→ WIFI_GEN_MISMATCH ERA_SWITCHED
```

干净的一轮会打「PROTO 一致性审计通过」，用户问「这次有没有协议问题」不必再翻几百行日志。

**四、文档与测试**

`docs/current/CARPLAY-WIRELESS-HEADUNIT-SPEC.md` 新增**附录 D**：差异点 → 代码切换点 → 审计码
对照表 + 输出格式 + grep 方法。单测 **494 例 0 失败**（新增 17 例：`ProtocolAuditTest` 7、
`ProtocolGenerationTest` 7、`ReceiverProfileTest` 3）。

**五、通用系（Cinemo）：补上 0x4300 的另一半 + 设备名不再发「未知设备」**

2026-11-07 别克 E2LB（`BUICK_8948`）现场，详见 `docs/archive/gm-4300-dual-identifier-20261107.md`：

| 现象 | 根因 | 改动 |
|---|---|---|
| 车机只回链路 ACK（`ff 55 … ee …`），`0x6800/0x5000/0x4c00/0x4301` 一条都不发起，一直卡在「获取 WiFi」 | 我们抄的「新版嵌套体」其实是同源工程 `link_plus` 的**旧版分支**形态——新版车机要的是**两段 group**：`group0={0:1, 1:"00008110"+MAC+"0000"}`（有线标识）+ `group1={0:1, 1:MAC 小写}`（无线标识） | 新增 `AvailabilityBodyMemory.Variant.DUAL_GROUPS` 与 `GM_ORDER`；通用系（manufacturer 含 `General Motors` 或 `0x1D01` 带 `Cinemo` 组件）优先试它，静默后仍按 `MODERN_NESTED → LEGACY_FLAT → NONE` 回退 |
| 车机蓝牙列表把这台手机显示成「未知设备 / 已连接」 | MagicOS 本地蓝牙名未设置时 `BluetoothAdapter.getName()` 返回本地化占位串，旧实现只判 `isNotBlank()`，于是 `0x4E09` 把「未知设备」发给车机 | `DeviceIdentity.displayName()` 过滤占位串；取名顺序改为 适配器名 → `Settings.Secure.bluetooth_name` → 营销名 → `Build.MODEL`；`ensureUsableBluetoothName()` 在占位时 `setName()` 改成可用名（车机列表与 `0x4E09` 一起修） |

奥迪 / 宝马 / DiPlay 测试台的 `0x4300` 顺序**不动**（它们现在都是通的），双标识体只给
通用系开——修一台车不能把已经跑通的链路改坏。单测 **500 例 0 失败**（新增 6 例：
`AvailabilityBodyMemoryTest` 4 例双标识阶梯、`DeviceIdentityTest` 2 例占位名过滤）。

**六、车机支持报文对不上：按 Apple 规格档案补 144 条目录**

依据 Apple `iap2messages-internal.i2mspecarchive`（同源工程 catplay 的注册表）新建
`iap2/Iap2MessageCatalog.kt`。改动前只认 40 条，于是规范里有、本项目没实现的消息
（`0x4E09~0x4E0C` 车机状态、`0xAA00~0xAA05`、`0xAD00` …）全被报成「陌生 ID」，
`0x1D01` 能力清单比对时也会把车机**声明可收**的条目误判为未知。

| 改动 | 说明 |
|---|---|
| `Iap2MessageIds.nameOf()` 兜底走目录 | 同时删掉两条**泛化区间**（`0xAE00..0xAE03`、`0x415B..0x415C`）——它们把 `0xAE02`（StopPowerUpdates）、`0x415C`（EndCall）盖成了错名字 |
| `0xEA04` 标「推断未确认」 | 规范 EA 段只到 `0xEA03`，故不进目录；单测锁定，以后别顺手加进去 |
| `Iap2CapabilityReport.hasName` | 判据从「本项目实现过没」改为「规范里有没有」——这才是「车机支持报文」该问的问题 |
| `groupOf` 补齐分组 | 新增 `0x0Bxx / 0x4Cxx / 0x0Dxx / 0x10DA / 0x4172 / 0x4302 / 0x5700 / 0x4E01~05 / 0xB1xx / 0xFFF0~FFFC`，并新增 `ACCESSIBILITY` 组 |

目录按 IDENTIFICATION / WIRELESS / MEDIA_NAV / VEHICLE 四段拆 private map 再合并
（单个 map 里 ktlint 会删掉段间空行，分组就看不出来了）。

**七、全链路自查：让日志直接回答「卡在哪一步」**

- 「已发未声明可收消息」的埋点从 4 个手工点**下沉到 `send()` / `sendFireAndForget()` 唯一出口**，
  覆盖 20+ 种发送；`0x1D01` 还没到时返回 `null`，不误报；
- **失败轮次也有收尾结论**：新增 `ConnectBudget.end(cause, keywords)`，接入三条最常见的半路退出
  （等 `0x4301` 超时、热点没绑上、配对线程结束但没推流），日志固定打
  `STAGE: ✗ 本轮未连上，卡在「<阶段>」：<原因>｜关键词：<grep 词>`，再补一行小结
  ——以前这些轮次只有「本轮开始」没有小结，看起来像卡死；
- `expect()` 超时文案带消息名（`等待 0x1d01（IdentificationInformation）超时`），不再只有裸 ID；
- 文档修正三处：`0x5703` 参数表（1=SSID / 2=密码 / 3=安全类型 / 4=信道，**没有 IP 字段**）、
  EA 协议槽（参数 10 是 zero_or_more，不是 10~12）、`0x1D01` 组件参数表；
- 文档新增**附录 E**：18 项逐阶段结论、四条有意偏离（伪 USB 传输标识、`zh-CN` 语言码、
  不实现 `/fp-setup` 与 `/auth-setup`）、17 行日志诊断索引（按现象查关键词）；
- 单测 **510 例 0 失败**（新增 `Iap2MessageCatalogTest` 6 例，含反射断言：`Iap2MessageIds`
  的全部 `const Int` 除 `EA_SESSION_DATA` 外必须在 144 条目录里；`ConnectBudgetTest` 4 例
  覆盖三条半路退出与关键词输出）。设备侧未解决项见文档附录 E 末尾（宝马 `0x4E0C` 载荷异常、
  通用系 `0x4300` 双标识体形态待现场验证）。

### 1.2.25 —— 2026-11-06（对照 catplay 复核连接链路：bit37 能力位、邀请自愈、0x4301 布局判定，正式版）

**参考项目**：`catplay-labs/catplay`（Rust 净室 CarPlay 协议实现，双角色）、
`ludwig-v/wireless-carplay-dongle-reverse-engineering`（Carlinkit 固件逆向）。
三项都是纯增量改动，**协议报文内容与顺序不变**。

**一、bit37 `CARPLAY_CONTROL` 接入判定链**

`AirPlayFeatures.CARPLAY_CONTROL(1<<37)` 此前定义了却全仓零使用，等邀请窗口全靠
按固件串猜车机代际。catplay 的 `AirPlayFeature::CARPLAY_CONTROL` 语义是「车机声明
由它主动发起连接」。现在等邀请窗口读到 `_airplay._tcp` 的 TXT `features` 后明确判定
并写进日志：未声明 = legacy 车机（不等邀请直接连）、已声明 / 未知 = 保持既有放行。
不改变任何已成功的连接路径，只让「这台车会不会发邀请」一眼可见。

**二、邀请先到、端点未就绪的 cache_miss 自愈**

catplay `CarPlayCtrlServer::process_invite` 在 Bonjour 缓存里找不到车机条目时**不丢
邀请**，置 `cache_miss` 等条目晚到自动 unglitch。我们的等价问题：`onCtrlInvite` 在
`lastGoodEndpoint == null` 时直接 return，把邀请信号丢了，此后 0x4301/mDNS 晚到也
不会再把它算作触发源。现挂起待决邀请（30s TTL），`awaitCtrlInvite` 消费后立即放行，
`onCarPlayEndpoint` 端点就绪时清标记，避免跨轮误触发。

**三、`0x4301` 无线组只认两套真实布局**

catplay `CarPlayStartSessionWirelessAttributes` 逐字段印证 1.2.24 的主路径是对的：
`0=SSID, 1=密码, 2=信道, 3=IP(可多个), 4=安全类型`。而 `0x5703` 是**另一条消息**
（`AccessoryWiFiConfigurationInformation`：1=SSID, 2=密码, 3=安全类型, 4=信道），
并不存在「0x4301 整套 ID +1」这种变体——1.2.24 里那条 `id3=信道/id5=安全类型`
的兜底是虚构的，遇到 0x5703 式布局反而会把安全类型读成信道。现删掉它和「ID 小的
是信道」的猜测（0x5703 布局里恰恰相反），改为按**字段形态**二选一：A 的 id2 是单字节
信道 / B 的 id2 是密码串、id3 是单字节安全类型。单测补 B 布局、B+信道落在 1..4
重叠区、A 缺信道不得把安全类型当信道共 3 个回归（共 7 例）。

**四、音频档位优先 48K AAC（修 Q4 3873 重采样卡顿）**

`audioCandidates` 的 `aacOptions` 原先把 44.1K AAC 排在 48K 前面。而 CarLife 恒输出
48K PCM（`MAX_RATE=48000`），于是被迫做一次 48K→44.1K 重采样；重采样出的流锁在手机
48K 晶振上、并非车机自己的 44.1K DAC 时钟，双晶振时钟域漂移在播放 3~5 分钟后累计成
卡顿（Audi Q4 3873 / DELPHI 实车稳定复现）。改为 48K AAC 在前后，同时声明两种 AAC
的车机直接走零重采样通路，整套时钟问题消失。

### 1.2.24 —— 2026-11-05（修 0x4301 无线凭据解析：信道/安全类型按 ID 定位，兼容 1 基车机；补 /info 输入能力解析，正式版）

**一、问题：某些 WPA2 车机确定性连不上，日志里 SSID/密码都对**

0x4301 的无线组子参数，规范是 0 基（`0=SSID, 1=密码, 2=信道, 3=IP, 4=安全类型`），
但个别车机把整套 ID +1（`3=信道, 5=安全类型`）。旧实现用「取值区间盲猜」区分：
信道 1..196、安全类型 0..4——二者在 **1..4 区间重叠**。于是 1 基车机 + 信道 1~4 时，
`singles[4]` 里其实是信道值（1~4）被当成安全类型，真实安全类型（在 id5）被漏掉，
结果 `channel=0`、`securityType=信道值`——按开放网络去连 WPA2 热点，必然失败。

**二、修法：按 ID 定位，不猜取值**

- 0 基：`id2=信道、id4=安全类型`（Apple 规范；WinPlay 车机模拟器构造 0x4301 也是这套，
  `build/engine/iap.js` 里 `param(2, channel)` / `param(4, [2])` 实测）；
- 1 基兜底：`id3=信道、id5=安全类型`；
- 都读不到：按 ID 顺序兜底——低 ID 是信道、高 ID 是安全类型（规范里信道 ID 永远小于安全类型 ID）。

解析逻辑移入伴生对象并新增 `ParseWirelessApTest`（0 基 / 1 基 / 信道落 1~4 重叠区 /
缺失 SSID / 4 字节 IP 排除，共 6 例）。现有 `Iap2SenderSessionTest` 的 0 基回环
（channel=36、security=2）保持不变。

**三、顺带：/info 输入能力解析进日志**

`CarDisplayGeometry.Screen` 新增 `features`（位图：0x1 KNOBS / 0x2 LOWFI_TOUCH /
0x4 HIGHFI_TOUCH / 0x8 TOUCHPAD）与 `primaryInputDevice`（1 触屏 / 2 触摸板 / 3 旋钮），
并解码进「/info 共 N 块屏候选」那行日志。此前只有注释里人肉写着「奥迪 features=0x08」，
面板不解析，旋钮车机盲发触摸时无从诊断。**纯增量**：不改屏幕选择与触摸路由，
只把证据摆到日志里。

### 1.2.23 —— 2026-11-05（隧道发送改为一帧一个传输单元，修 QNX 车机随机卡死，正式版）

**一、问题：投屏跑到一半随机卡死，且不是每次都死**

这类故障最难归因——没有固定复现步骤、日志里也看不到异常，因为**报文本身都没错**，
错的是「报文怎么装进传输单元」。2026-11-05 的《CarPlay 手机侧分析报告》§9 把这条
写成了硬性契约：**同一传输只放一个 iAP2 包，接收侧按流式处理即可，发送时不要合并；
违反后果是 QNX 车机随机卡死。**

我们确实在合并。`AirPlayClient.IapTunnelClient.writeIapBytes` 把
`engine.takeOutput()` 的**全部**字节封成一个 `APTransportPackage` 写出去，而链路引擎
的输出缓冲里经常连着「同步标记 + 一个应答 + 一个数据帧」；MIB3（HARMAN，正是 QNX 系）
在 `0xAA05` 之后的认证突发更是一次连发 8 条消息。接收端按「一个传输单元 = 一个包」
解析时，第二个帧的包头就落到了第一个帧的载荷位置上，链路直接错位。

**二、改法：按帧边界切分，但一切以「不丢帧」为前提**

新增 `Iap2LinkPacket.splitFrames`，两种包头分别处理：

| 包头 | 长度字段含义 | 切分依据 |
| --- | --- | --- |
| `FF 5A`（数据帧） | 头后的 u16 是**整帧**长度（9B 头 + 载荷 + 1B 校验） | 直接按该值切 |
| `FF 55`（同步标记） | 头后的 u16 **不是**长度（`FF 55 02 00 EE 10` 里 `02 00` 大端读 512、小端读 2，两个都不对） | 按固定 6 字节形态 `FF 55 02 00 EE 10` 识别 |

保守兜底：首字节不认识 / 声明长度越界 / 末尾有残帧，**一律整段原样返回**，调用方按
旧行为「一坨」写出。丢一帧等于控制链路死锁，宁可保持现状也不要为了切开而丢数据。

首轮出现多帧时打一行日志（`输出缓冲含 N 帧 → 已按帧拆成 N 个传输单元`），下次上车
就能确认这台车机是否真的踩到了合并形态；只打一次，不刷屏。

**三、影响范围**

只影响走 iAP 隧道（type-130）的车机；走事件通道 `iAPSendMessage` 的老车机行为完全不变。
`flushOutputLocked` 的 `mib3Armed` / `eventLinkArmed` 分支仍把多帧塞进一条
`iAPSendMessage` 命令——那条路奥迪 MIB3 真车验证过可用，报告也没说 HTTP 命令要拆，
本次不动；若将来出现「突发只生效第一条」，先查这里。

**四、验证**

- 新增 `Iap2LinkFrameSplitTest` 9 例：单帧 / 两帧 / 仅同步标记 / 三帧 / 未知包头 /
  前导杂字节 / 残帧 / 脏长度 / 空输入。
- 单测 **431 例 0 失败**（1.2.22 的 422 + 新增 9），`assembleRelease` 通过。
- **没有实车回归**：QNX 车机上的实际效果要等下一次上车验证。

**五、本版顺带移除 `7a2243a`（原「fix(net): 复用缓存 Network 前校验系统仍承认，修 ENONET 死循环」）**

该提交会导致**车机取消链接后再次链接时重复卡在「加入」**：重连时复用的缓存
`Network` 仍被系统承认，但车机侧的会话已失效，于是反复发起加入又失败。1.2.23 的
重新发版把它从提交历史里摘除（rebase 删除 + 强推），本版构建不再包含该改动。若之后
又遇到「断开再连卡加入」，优先排查 `net/` 里网络缓存复用的逻辑，不要再沿用 7a2243a
的那条修法。

### 1.2.22 —— 2026-11-04（语音键改走 requestSiri + 长按收尾，正式版）

**一、1.2.21 的语音键在这些车上一次都没触发**

把手机上的日志翻出来对了一遍：`CarPToCarL-log-20261103-085250.txt` 08:52:12~42
连着 9 条 `EVENT: 命令 type=requestSiri params={siriAction=…}`，而 **没有任何一条
`0x6802` 报文明细、没有任何 `0xCF`**；`/info` 里下发的 Consumer HID 描述符
（46B 的 Array 版 / 35B 的位图版）列出的 usage 只有
`0xB0/0xB1/0xB3/0xB4/0xB5/0xB6/0xB9/0xBC/0xCD`，**没有 Voice Command**。

也就是说：这台车的方向盘语音键走的是 **AirPlay 事件通道 `requestSiri`**，不是 iAP2
HID。1.2.21 里那条 `0x6802 0xCF → 0x68008 0x21` 是死代码（别的车型可能真的用 0xCF，
故保留作兜底）。另外事件通道 `hidSendReport` 那条路直接调 `dispatchMediaKey`，
即使真来了 0xCF 也只会注入系统键而不是转给 CarLife —— 这处也一并补上。

**二、`siriAction` 的取值不是猜的**

Apple `AirPlayCommon.h` 的 `AirPlaySiriAction`：
`0=NotApplicable / 1=Prewarm / 2=ButtonDown / 3=ButtonUp`。日志形态正好对上：
只有第一次按键前有 `1`，之后每次按下 `2`、松开 `3`；实测按住时长
0.89s / 2.15s / 3.69s / 3.87s。

**三、收尾（VR_STOP）怎么补**

新增 `carlife/VoiceKeyRouter.kt`，把 `requestSiri` 与两条 HID 通路收进同一个状态机：

| 事件 | 动作 |
| --- | --- |
| `siriAction=1` Prewarm | 只记日志，不触发 CarLife |
| `siriAction=2` / HID 0xCF 按下 | `0x68008 KEYCODE_VR_START=0x21`（边沿触发，按住连推不重发） |
| `siriAction=3` / HID 释放，按住 < 1.5s | **不发 VR_STOP**，交给 CarLife+ 自己按静音/超时结束 |
| `siriAction=3` / HID 释放，按住 ≥ 1.5s | 补 `0x68008 KEYCODE_VR_STOP=0x22`（PTT 收尾） |
| 15s 内没等到释放 | 状态作废，不猜、不补发 |

为什么不是「松手就 STOP」：`ButtonUp` 只是物理按键状态，CarPlay 里用户常按住语音键
等提示音、松手后才开口说话；这时立刻发 `VR_STOP` 会把刚起来的识别掐掉。阈值 1.5s
把「等提示音就松手」（实测 0.89s）和「按住说一句话」（实测 2.15~3.87s）分开。
详见 [docs/archive/carlife-voice-siri-20261104.md](docs/archive/carlife-voice-siri-20261104.md)。

**四、线程与校验**

- 起/停命令仍走 `carlife-cmd` 单线程，不占 iAP2 收帧线程（ACK 不能被本地 socket 写卡住）。
- `VirtualIap2Link` 在 HID 状态式报告的**下跳沿**新增 `onHidKeysReleased`，
  只对「刚才确实有按键」的那一次回调，空闲时车机持续推 0x00 不会刷屏。
- 单测 **422 例 0 失败**（新增 12 例 `VoiceKeyRouterTest`，含把实测日志的
  1/2/3/2/3/2/3/2/3 序列重放一遍，断言 4 次 START + 3 次 STOP）。

### 1.2.21 —— 2026-11-04（CarLife 语音键 + 车机 GPS 转发，正式版）

**一、方向盘语音键接进 CarLife**

车机的语音键在 CarPlay 里走 HID：`0x6802 AccessoryHIDReport` → Consumer 页 `0xCF`
（Voice Command）。以前它被当成「无对应 Android 键」直接忽略——本机没有 Siri，
按下去什么都不会发生。

现在 `ConsumerKeys.keyCodeFor(0xCF)` 返回 `KEYCODE_VOICE_ASSIST` 作为统一标识，
`SessionController` 拦下它，转成 CarLife 车机硬键：

```
0x68008 MSG_TOUCH_CAR_HARD_KEY_CODE  +  CarlifeCarHardKeyCode{ keycode = 0x21 }
```

`0x21 = KEYCODE_VR_START`（官方车机 SDK `CommonParams`），CarLife+ 收到后用**手机自己的
麦克风**起语音识别——所以不需要回传车机麦克风音频，只是一条控制命令。

**二、车机 GPS 转给 CarLife**

1. `VirtualIap2Link` 新增 `0xFFFB LocationInformation` 分支：报文体是
   `[len][id=0][ASCII]`，按 `$` 切分（一条报文可能有多句）、NUL 补齐；
2. `iap2/NmeaLocation.kt` 解析 `$GPGGA`（经纬度/海拔/星数/HDOP/UTC）、`$GPRMC`
   （速度节→km/h、航向、日期）、`$GPGSA`（PDOP/VDOP，按**倒数三个字段**取，容忍省略的卫星槽）；
   `$PASCD` 是 Apple 私有语句（实测 43B：`$PASCD,1583.410,C,D,0,1,0.00,0.000`），公开资料
   没有字段表，**只识别、不猜坐标**；
3. 合并器 `NmeaAssembler` 把分条到达的句子拼成一份快照；GGA 报「无定位」时立刻作废坐标，
   不拿上一秒的旧位置冒充；
4. `CarLifeProtocol.carGps()` 按官方 `CarlifeCarGpsProto.proto` 写满 25 个字段
   （单位：经纬度 1e-6 度、高度 0.1m、速度 0.01km/h、航向 0.1 度、三轴速度 0.01m/s），
   `CarLifeHuClient.sendCarGps()` 900ms 节流下发。

**只在有经纬度且 fix 有效时发**：车机在地库/隧道里会持续推无坐标样本，发给引擎会让
地图飘到 (0,0)。

**三、「使用车机 GPS」开关**

显示卡里新增开关（偏好 `carlife_car_gps`，**默认开**）。关掉后一个字节都不发，
CarLife 完全用手机定位；打开时也只转车机真给了坐标的样本。

**四、顺手修的 bug**

`CarLifeProtocol.pbVarint/pbVarint64/pbBytes` 的 tag 用的是单字节 `toByte()`，
字段号 ≥ 16 时（tag ≥ 0x80）写出来缺少续位字节，对端会把下一个字节当高位——
整条消息从第 16 个字段起全部错位。之前所有消息字段号都 ≤ 15，所以一直没暴露；
车机 GPS 的 `pdop`(16) 正是第一个踩到的。已改成 tag 也按 varint 编码。

单测 **410 例 0 失败**（新增 18 例：`NmeaLocationTest` 12 例、`CarLifeCarGpsTest` 6 例）。

### 1.2.20 —— 2026-11-04（4580 重连：网关兜底漏 IPv4 + 手动断开后不给车机冷却，正式版）

1.2.19 上车后仍复现「断开就再也连不上」。1.2.19 实车日志（OPPO PLG110 / Android 17 /
奥迪 4910 `CL3D_MIB3H_AU_AS_G4x_2300200PROD`）把链路掐成两段，各自有明确结论：

- **前一段（16:21:12 车机主动连入）**：iAP2、WiFi、AirPlay 全通，10 秒建起会话。1.2.18 的
  EA 修复也生效了——三轮 0xEA00 都没换来 0xEA03，但链路一直活到用户手动断开，
  再没出现 `packet N not acknowledged` 拆链。
- **后一段（16:22:33 我们主动连入）**：车机给了 iAP2 身份、给了 0x5703 热点凭据，
  但 **48 秒里 `_airplay._tcp` 一次都没广播、0x4301 一次都没回**，最后只能拿网关兜底，
  8 次重连全部 `after 2000ms` 超时。

三处改动：

- **`WifiCarPlayConnector.gatewayAddresses()`**：原来 `gatewayAddress()` 只取
  `routes.firstOrNull { isDefaultRoute }`，而这台车机排第一的默认路由是 **IPv6 链路本地**
  `fe80::1086:3aff:fe8d:9239`，于是兜底全程打在这个从来验证不通的地址上；同轮 mDNS 给出的
  `10.174.189.1:7000` 才是通的，被整条丢掉。改为收集**全部**默认网关、IPv4 排最前
  （排序复用 `EndpointHosts`，新增 1 例单测留档）。
- **手动断开后 18 秒冷却**（`BtSessionGate.REACTIVATE_COOLDOWN_MILLIS`）：固件
  `mediaDisconnectTimeout = 15000ms`，设备没被判「已移除」之前 `keepIAP2Session=1`，
  车机只走
  `IAP2 session already running. Waiting for required IAP2 information.`
  这条分支——接受 RFCOMM、走完身份交换、下发热点凭据，**但不启动 CarPlay projection**。
  那一轮正是 `16:22:32.519` 手动断开、`16:22:33.696`（1.2 秒）就重连。现在出站循环在冷却窗口内
  先等够再拨，日志写明还差几秒。
- **`isAssociatedTo()` 补 ConnectivityManager 路径**：Android 12+ 上
  `wifiManager.connectionInfo` 对应用专属网络（`WifiNetworkSpecifier` 建的）常报
  `<unknown ssid>` 或 `netId=-1`，「手机其实还挂在车机热点上」被误判成没连，于是白发一次
  specifier、白等 15 秒确认框（16:22:37 判成没连 → 16:22:52 超时才靠建议网络兜回来）。

单测 **392 例 0 失败**（新增 1 例：网关兜底里 IPv4 必须排在链路本地 IPv6 前面）。**待上车验证**：断开后立刻重连，应看到
`BT-C: 距上次手动断开只有 N 秒——…先等 N 秒再发起`，且随后一轮能连上投影；
若仍失败，看日志里兜底地址是否已经变成 `10.174.189.1`，以及车机侧 7000 端口到底开没开。

### 1.2.19 —— 2026-11-04（4580 重连：EA 会话显式收尾 + 跨过车机的 15 秒移除计时，正式版）

> 现场：`4580`（C8/MIB3H，固件 `CL3D_MIB3H_AU_AS_G4x_2502501PROD`）**只有第一次能连**，
> 断开后一直卡在加入热点或 AirPlay 配对。固件依据见
> [docs/archive/mib3-firmware-c8-4580.md](docs/archive/mib3-firmware-c8-4580.md) 与
> [docs/archive/mib3-carplay-display-contract.md](docs/archive/mib3-carplay-display-contract.md)。

- **断开前先发 0xEA01（StopEASession）**：车机对 EA 会话有泄漏保护（固件原文
  `EAP session for eapSessionIdentifier: %d already exist` /
  `Failed to start EAP session, another session is already running`）——没被显式停掉的
  会话会挡住下一次连接，而它自己的清理要等 15 秒超时。三个「不发」的条件都保留了：
  车机没声明过 EA 协议 / 链路已关 / 对端超过 5 秒没回过帧（停摆的链路写了也没人处理）。
- **重连间隔下限 3s → 16s，退避阶梯 16/20/30s**：车机 `mediaDisconnectTimeout=15000ms`，
  蓝牙断开后要等满 15 秒才把设备判成「已移除」。3 秒就重连会把那个计时器一次次续上，
  车机于是永远停在 `keepIAP2Session=1` + `IAP2 session already running. Waiting for
  required IAP2 information.` 这条分支，既不重建会话也不重新协商 WiFi/CarPlay 状态——
  正是「只有冷启动第一次能连」。被动兜底轮数 3 → 2（否则切一次被动要等 48 秒）。
- **WiFi 先复用、后发 specifier**：断线重连时手机绝大多数时候还在车机热点上，直接
  `bindProcessToNetwork` 即可；再发一次 `WifiNetworkSpecifier` 就弹一次系统确认框，
  车上没人点屏，等到超时整轮失败。复用前用 `WifiManager.connectionInfo.ssid` 校验，
  读不到 SSID（`<unknown ssid>`）时**不猜**，老老实实走原路径。

### 1.2.18 —— 2026-11-04（奥迪 MIB3：EA 隧道不再写死链路 + 音频静音保活，正式版）

> 样本 `CarPToCarL-log-20261104-083034.txt`（1.2.17，`Audi_MMI_8349` / `AUDI 4260` /
> `DELPHI`）。分析与证据链见 [docs/archive/audi-mib3-ea-tunnel-20261104.md](docs/archive/audi-mib3-ea-tunnel-20261104.md)（已归档，仅历史）。

- **车机控制读不到数据 → 是它把整条 iAP2 链路写死的**：面板在 0xEA03（EA 会话状态）
  还没到时就发了 8 条 0xEA04（viwi GET）。三轮会话全部在**同一个序号**上出事——
  车机 `ack=114` 之后**再也不 ACK**，33~37 秒后我方重传看门狗判
  `packet 115 not acknowledged` 拆链。现在只读拉取必须先 `Phase.READY`（收到 0xEA03），
  没就绪只记日志并挂待办，0xEA03 一到自动补发那轮。
- **EA 协议清单解析**：车机用**同一个参数号 10 重复三次**声明
  `de.audi.mmiconnectdatatransfer` / `com.audi.cpp.eadata0` / `com.audi.cpp.eadata1`，
  旧代码 `associateBy { it.id }` 只留最后一个，于是 0xEA00 只发给了 `eadata1`
  （设计上数据该走 `eadata0`）。改为按出现顺序全收（`iap2/Iap2Ea.parseProtocols`，可单测）。
- **0xEA00 催问**：它是发后不管，8 秒内没等到 0xEA03 再催一轮（一次为限）——
  车机可能要到自车 CarPlay 栈起来（AirPlay 流 SETUP 之后）才认 EA 会话。
- **控制链路掉线自愈**：CarPlay 在跑时不再无条件静音出站。掉线那一台会被登记，
  出站循环只对它补连（最长 180 秒），连上即清；`detachCurrentSession()` 主动拆的
  不补。修掉「画面声音都在、控制数据永久失联、只能手动断开重连」。
- **音频静音保活**：音频流建立后超过 300ms 没有真实 PCM，就按实时速率补 AAC 静音帧，
  真实 PCM 一到立刻停补。首连时音频流空转 65 秒、之后第一段音乐被车机整段丢弃
  （重连后 0.4 秒就有包则立刻正常），差别只有「空转时长」。空闲开销约 43 包/秒、
  每包十几字节。
- 单测 **359 例全绿**（新增 4 例：EA 参数号可重复解析、旧 map 语义留档、空体、
  重复声明去重）。

### 1.2.17 —— 2026-11-03（送帧闸门：帧龄/背压可见 + 帧率取较小值，正式版）

> 参考 [iamr0s/carvex-carplay-research](https://github.com/iamr0s/carvex-carplay-research)
> 的 `VideoDeliveryGate` / `VideoRatePolicy`。**动作没有照抄**：CarVeX 自己持有编码器，
> 帧龄超 150ms 就丢帧并 `setParameters` 要一个 IDR；我们的编码器在 CarLife 引擎里，
> 丢 P 帧会花屏到下一个 IDR、也没法请求 IDR（98316 帧率变更、码率配置实测都无效），
> 所以只保留「观察」与「极端情况下跳 IDR」。

- **送帧闸门**（`video/VideoDeliveryGate`）：CarLife 帧头 `[4..7]` 本来就是毫秒时间戳，
  此前 `videoReader` 只读 `[0..3]` 的长度就把它丢了。现在用它算**排队延迟**：
  `(now - ts) - 历史最小 offset`，绝对基准被基线消掉，所以时间戳是 `uptimeMillis`、
  `currentTimeMillis` 还是别的毫秒都不影响。写入耗时另算背压：≥80ms 记慢写、
  ≥400ms 记卡顿，每 5 秒打一行 `送帧统计 … 排队 p50/p95/max；写入 p95/max`。
- **时间戳不老实就自动停用**：探测期 20 帧里取值少于 3 种、非单调超 5 次、
  或算出 >30 秒的排队，一律判定「这字段不是时间戳」，退回只测写入耗时，**绝不动画面**。
- **唯一的动作**：排队 ≥1500ms 且持续 ≥2s、当前帧非关键帧、距上次 >10s，
  才 `beginAwaitingKeyFrame()` 跳到下一个 IDR（代价 ≤1 个 GOP）。抖动只记账。
- **帧率取较小值**（`video/StreamFps`，对齐 CarVeX 的 `min(接收端, 宿主 hint)`）：
  车机报 120/240/999 一律按 60 声明——编码器与合成器最高只出 60，声明高了车机按
  更高节拍排帧却等不到帧，反而抖；车机报 30 仍然 30（硬约束必须让）。

### 1.2.16 —— 2026-11-03（从 switch-pool 同步通用修复，正式版）

> 只搬「与车型无关、主线和分支都会踩」的修复，`switch-pool` 的连接档位体系
> （AUTO/通用/别克大屏/奥迪 MIB3/大众 ID MEB）、Wi-Fi Direct P2P 建链、别克 B233
> 强制 32B MFi 挑战**没有**进主线——它们仍在分支上维护。

- **等 IDR 再喂帧**（`VideoSender.beginAwaitingKeyFrame`）：新会话 / 视频通道重连 /
  源重启三处统一置位，并记下起始时刻做超时兜底。此前 `startPassthrough` 里是
  `false`，配合 `seedCsd()` 预置的 csd，会把当前这一帧 **P 帧当新流首帧**发出去；
  车机解码器刚重建、没有任何参考帧，收到 P 帧直接拆整轮会话。ID7 实测 15 次断流里
  8 次是「首帧 NAL=1 → 0.1~0.2 秒被 reset」，而 7 次「首帧 NAL=7,8,5」全部活过 7 秒。
- **推流中收到车机邀请 → 记日志 + 主动重建**（`SessionController.onCtrlInviteWhileStreaming`）：
  以前推流态直接 `return` 丢弃，日志里一个字都没有；ID7 实测车机发邀请的语义是
  「我要重建会话」，不理它就在 18~20 秒后 reset 掉正在推流的会话（黑屏 → 重连 →
  再被邀请 → 再被拆，死循环）。现在落一行日志并按 15 秒防抖主动退役重建。
- **音频 SETUP 400 回退重试**（`AirPlayClient`）：被拒后按真 iPhone 的字段补
  `ct`/`sr` 再发一次。只影响「严格实现」（ID7 三档全 400），已跑通的别克/奥迪/宝马
  第一次就 200，走不到重试，零影响。
- **CarLife 未劫持提示帧**（`video/NoticeFrameEncoder` + `VideoSender.pushNotice`）：
  会话已建立但 CarLife 没推流时，把提示文字渲染成单帧 H.264 推到车机屏幕代替黑屏，
  每 5 秒重推、最多 60 秒，CarLife 一出帧就停。详见
  [`docs/archive/carlife-notice-frame.md`](docs/archive/carlife-notice-frame.md)。
- **csd 格式探测**：这台荣耀机的编码器把 csd-0 输出成 AnnexB 而非 avcC，`parseAvcC`
  硬解析时把起始码高字节读成 SPS 长度 → 负数长度 → `copyOfRange` 抛异常。现在先探测
  格式两条路都支持，`readNal` 长度改 `Long` 并做越界校验，畸形数据返回 null 不抛。
- **首帧闸门按「已送达帧」判定**：改用 `CarLifeHijack.framesDelivered` 相对本会话
  起点的**差值**（该计数跨会话累加、从不归零），只有车机真收到帧才算 ready；
  超时文案按 `CarLifeHijack.sourceActive` 区分「未劫持」与「已连接但车机未收到画面」。
- **CarLife 分辨率申请/确认拆分**：`98311` 发的是申请值，`65544` 回来的是引擎确认值，
  VideoConfig 声明改用确认值，修声明错配导致的 10 秒拆链。
- **单测 345 例全绿**；release 13,520,741 B。

### 1.2.15 —— 2026-11-03（新增 MIB3 车机控制面板，未单独发版，已并入 1.2.16）

> 首页多了一张「MIB3 车机控制」卡，点开是一个**只读 + 控制**两段式面板。链路是
> iAP2 的 EA 隧道（`0xEA00` 建会话、`0xEA03` 状态、`0xEA04` 数据），车机那头接到
> 内部 viwi 总线 `127.0.0.1:14751`。细节与「哪些是猜的」见
> [`docs/archive/mib3-viwi-control.md`](docs/archive/mib3-viwi-control.md)（已归档，仅历史）。

- **为什么不是 iAP2 加开关**：iAP2 里没有任何控制车辆的消息，`vehicleStatus`
  （`0xA100`/`0xA101`）在 MIB3 上还是 `enabled:false` 且只有「车 → 手机」一个方向。
  真正的入口是车机把 EAP 会话桥接到 viwi，该端口的 ACL 档位 `ext_devices` 对
  `/hvac`、`/door`、`/window`、`/lighting`、`/seating` 等端点开放全 CRUD。
- **只读区**：`/vehicleinformation`、`/drivingstate`、`/door`、`/window`、`/hvac`、
  `/distance`、`/maintenance`、`/gearbox` 八条 GET。面板同时显示链路状态、车机声明的
  EA 协议、`0xEA03` 原始回执、收发计数，以及最近 8 条原始响应。
- **控制区**：车门锁/解锁、车窗升/降、空调开关、22 ℃ / 24 ℃、车内灯开关、
  座椅加热 0/2 档，共 12 个动作。**默认禁用**——必须拨开「允许写入」，
  且每次执行都弹确认框显示实际要发的 JSON；解锁与降窗标为危险动作。
- **只在收到 `0xEA03` 后才允许写**：没有回执就发数据等于往没建起来的管道里灌字节，
  排障时会被误判成「报文格式不对」。
- **明说没验证**：`0xEA04` 的消息号、裸字节载荷、行式 JSON 封帧、字段名（`locked`
  / `position` / `active` / `targetTemperature` / `heatingLevel`）全部是推断的，
  集中在 `mib3/Mib3Viwi.kt` 与 `mib3/Mib3Endpoints.kt` 两处，实车抓包后改这两处即可。
- **顺带**：`Iap2SenderSession` 的 `send`/`sendFireAndForget` 加 `@Synchronized`——
  现在有第二条线程（面板）会往同一条 CSM 流里写，不加锁会把帧写花。
- 单测 345 例全绿（新增 13 例覆盖封帧、转义、切行、字段提取、端点清单约束）。

### 1.2.14 —— 2026-11-03（正式版 · 按奥迪 MIB3H SW3874 固件对齐协议参数）

> 对照一份针对 MIB3H（SW 3874 / `CL37_MIB3H_AU_AS_G4x_2302700PROD`）的静态逆向报告，
> 把「车机侧已经写明的事实」与本项目逐条核对（18 条，见
> [`docs/archive/mib3-firmware-3874.md`](docs/archive/mib3-firmware-3874.md)）。绝大多数条目本来就一致
> ——这套实现就是照着这台车的实车抓包长出来的。真正的差异三处，前两处已改：

- **视频编码器显式声明 Baseline profile**：车机 `carplay.json → screen.esogfx` 把解码
  格式写死为 `VIDEO_H264_BP`，且 `cropping/scaling` 全关、只有 5 个 OMX 输入缓冲、
  `badFramesThreshold: 4`——编出一帧它不认的 profile 就是黑屏，没有降级路径。我们过去
  不声明、吃设备默认值（多数机型默认就是 Baseline，所以能跑），换到默认 Main/High 的
  机型就会「连上了没画面」。现在先请求 `AVCProfileBaseline` + 按分辨率选 level
  （≤480p→3.0、≤720p→3.1、1080p→4.0、1080p60→4.2），**编码器不接受就退回不声明的
  老路径**，不会把原本能用的机型打死。
- **链路重传次数 4 → 10，并真正采纳对端声明**：固件里车机在 BT 通道声明
  `maxNumberOfRetransmissions: 30`、RTO 3000ms。我们此前只给自己 4 次——蓝牙侧偶发
  丢一帧时 12 秒就自己拆链，而车机愿意等 90 秒。折中取 10 次（30 秒），并让
  `Iap2LinkEngine` 按 LSP 语义**对本地与对端取较小值**（以前对端声明多少完全没用上）。
- **补齐消息目录**：OOB（`0x00B0~0x00B4`，无线 CarPlay 的带外蓝牙配对）、
  `0xEA02` RequestAppLaunch、`0xAA06` MFi 证书序号、location（`0xFFF0/FA/FB/FC`）、
  communications 全套（`0x4155~0x4172`）、power（`0xAE00~0xAE03`）、
  vehicleStatus（`0xA100/0xA101`）。以前这些帧在日志里只显示 `0x00B2`，看不出属于哪一族。

> 没做的三件（以及为什么）写在文档 §3：不改链路协商 60s 上限、不改 GOP、不实现 OOB 应答。

### 1.2.13 —— 2026-11-02（正式版 · 全代码自查修补）

> 这一版不加功能：对 155 个 Kotlin 文件、约 1.7 万行做了一次全量走查（含 lint），
> 逐条核实后修掉 12 处真实缺陷。其中三条会直接表现成「功能看起来没生效」，不是
> 极端时序才能碰到的边角。`switch-pool` 分支对应 1.2.15。

- **视频通道断了，上层永远不知道**：`VideoSender` 的 `onEnded` 只挂在
  `drainEncoder()` 的 `finally` 上，而产品实际只走 `startPassthrough()`——保活写失败
  只 `stop()` 不回调。后果是 `BtSessionGate.sessionActive` 永远停在 true（蓝牙探测被
  门闸挡掉，车机再邀请也不重连，只能手动点「启动连接」）、暗幕 45s 后把手机屏变黑、
  横屏覆盖不复原。现在两条收尾路径统一走 `endOnce()`（`AtomicBoolean` 只触发一次）。
- **蓝牙 iAP2 服务识别恒判「没有」**：`device.uuids` 是 `List<ParcelUuid>`，
  `it == ACCESSORY_IAP2_UUID` 拿 `ParcelUuid` 和 `UUID` 比恒为 false（`ParcelUuid.equals()`
  只认 `ParcelUuid`）。于是 SDP 里明明带 `…caff` 的车机被判 MISSING 整轮跳过
  （自动模式下永远连不上）；缓存快路径也永不命中，每台设备每轮白等两次 SDP（约 5s）。
- **旧视频读线程会把刚重连好的通道判死**：`reopenVideo()` 清零 `videoDead` 后，旧读
  线程若还卡在帧写入里，它的 `finally` 会在清零之后又置回 true → 看门狗下一轮关掉
  健康 socket 并 `restartEncoding()`，画面周期性黑屏 1~3 秒。改为只在「仍是当前
  socket」时判死（音频侧早有 generation 守卫，视频侧一直漏着）。
- **CarLife 手写 protobuf 解析补边界**：`parseModuleStatus` 在 tag 是最后一个字节时
  越界、子消息 `cursor` 未与 `end` 比较、`parseMediaInfo` 的 `copyOfRange` 在 varint
  跨边界时抛 `IllegalArgumentException`。这些异常会冒到 `workerLoop` 的 `finally stop()`
  ——一个畸形包就把 cmd/视频/音频三条通道全拆掉重来。
- **媒体监听器按 token 存回调并真正注销**：原来 `onListenerDisconnected` 只 `clear()`
  集合、不 `unregisterCallback`，重绑后同一批会话重复注册（每次播放变化触发 N 次
  refresh，旧回调还强引用旧 Service 与封面位图）；`onListenerConnected` 还会重复
  post 1Hz 轮询。
- **NSD `discovering` 加 `@Volatile`、`discoverServices` 不再抛异常**：`stop()` 可能
  读到陈旧 false 提前返回导致 discovery 没注销，下一次 `discoverServices` 撞
  `listener already in use` 抛进配对流程。现在失败时强制停一次再试，仍失败走直连
  端点兜底。
- **ctrl 广播异步注册失败时关端口**：`onRegistrationFailed` 只把 `registered` 打回
  false，旧 `ServerSocket` 与 accept 线程无人可关（下次 `start()` 用新 socket 覆盖
  字段，`stop()` 再也够不到旧的）→ 每失败一次漏一个 fd + 一条常驻线程。
- **恢复手机媒体音量加回读校验**：ROM 拒绝写音量时不抛异常，旧实现无条件删备份并
  写「已恢复」，手机可能永久停在静音。现在回读校验，未生效则保留备份并告警。
- **`SysShell` 读取线程与调用方同锁**：原来并发读写同一个 `StringBuilder`，且
  `reader.join(200)` 只是「最多等 200ms」——`dumpsys` 这类大输出被截断成半截字符串
  （解析侧只表现为「没找到」）。改为写入/读取同锁，`join` 放宽到 2s。
- **`MainActivity.logListener` 的 `!isFinishing || !isDestroyed` 写反**（应为 `&&`）：
  finish 后仍在往拆除中的视图追加日志。
- **`CarLifeHijack` 的 `audioSink`/`ttsSink` 补 `@Volatile`**：hijack 线程写、媒体通知
  线程读，车机暂停联动时灵时不灵。
- **`CarLifeHijack.attach` 先补历史 GOP 再开实时通路**：原来先置 `sender` 再补缓存帧，
  补帧期间到达的新帧会先发、更旧的缓存帧后发（解码顺序倒置、画面回跳），两个线程
  还会并发 `noteDelivered`。

顺带修了 `TouchRouter` 横屏地图命中区漏扣 `CARD_MARGIN_PX`（整块左移 16px；该链路
目前是死代码，仅保持一致性）。单测 332 例全绿。

### 1.2.12 —— 2026-11-02（正式版 · 自查修补）

> 这一版不加功能，只补「已经写下的逻辑里的漏洞」。其中有三条会直接表现为
> 「功能看起来没生效」：只发 `0x4301` 的车型自动重绑形同不存在、退避重试可能
> 自己和自己撞车、无事件口固件被误判成车机坏了。

- **只发 `0x4301` 的车型（BMW iD9 / 部分通用车机）自动重绑从没生效**：`lastCarWifi`
  只在 `0x5703` 里赋值，而这类车机根本不发 `0x5703`（AP 信息只走 `0x4301`）→
  断开后永远走「没凭据，只能提示」。现在端点交接处也用 `0x4301` 的
  ssid/passphrase/channel/securityType 记一份。
- **退避重试的令牌改在同一把锁内取**：原来先占排队位、出锁后才读令牌，中间若被
  用户点击或车机邀请 +1，这一次退避会把**新一轮**的令牌当成自己的，醒来判「没过期」
  并再起一轮——两轮同时配对必然互相 `retireSession`。
- **半握手判定要求「接收端确实下发了 `eventPort`」**：`eventPort == 0` 时
  `connectEventChannel` 是「没试过」而不是「连不上」，旧判定会让本来能用的无事件口
  固件被误判成「车机服务异常、请重启车机」而放弃本轮。
- **`WifiJoinGate.finish` 只记录「仍是当前那一发」的结果**：换过 SSID 后旧 ticket
  才结束时，会把**另一条热点**的失败写进去重状态（反向污染）；`await` 被中断时
  补回中断位。
- **`VideoSender` 的 `configSent` / `passthrough` 加 `@Volatile`**：帧线程写、保活
  线程读，无可见性保证时可能一直看到旧值——空闲重发全被丢（画面静止几十秒后车机
  拆链），或重连后漏发 config（一帧都过不去）。
- **AAC 编码器两处**：`put` 被 capacity 截断却按原始 size 记账（个别 ROM 抛
  `IllegalArgumentException`）；`encode`/`stop` 完全没有互斥，收尾并发必抛
  `Invalid to call during stop(); only valid in executing state`。现在统一排队长度、
  加锁互斥、停止后到达的帧静默丢弃并汇总一行。
- **同步包 ICMP 就地补发**：车机 `controlPort` 没监听时每包都被回 ICMP 端口不可达，
  而连接式 UDP 延后一拍上报 → 恒定「失败 1 次、成功 1 次」交替，锚点密度只有设计值
  一半、日志每秒刷两行。现在同一套接字立刻补发一次，锚点仍每秒一包（只提示一次）。
- **WiFi 心跳日志两处**：`eventCount` 每轮启动清零（否则「本轮抖动次数」是历史总和）；
  起点兜底校验 `TRANSPORT_WIFI`（WiFi 掉线切蜂窝后不会再 `rmnet_data0` 写进 `wifi=`
  项，看起来像「WiFi 接口变成了蜂窝」）。
- **`CarPlayCtrlAdvertiser.start` 异常路径关端口**：注册失败时既不关 `ServerSocket`
  也不复位 `registered`，每失败一次漏一个监听端口。
- 单测 **332 例全绿**（新增 2 例：被顶替的 ticket 不污染去重、仍唤醒等待方）。
- 逐条记录见 [docs/archive/connect-recovery.md](docs/archive/connect-recovery.md) 的「七、自查修补」。

### 1.2.11 —— 2026-11-02（正式版 · 连不上时的自救）

> 这一版不改善「正常车机能连多快」，只解决「连不上之后**没有人再试**」。
> 现场日志里最刺眼的一处：18:01 失败之后 11 分钟零动作，而车机在这期间发了 5 次
> 邀请，我们一次都没应。

- **同一 SSID 的入网请求互斥 + 5 秒去重**（新增 `net/WifiJoinGate`）：`0x5703` 与
  `0x4301` 会在同一瞬间各触发一次入网，而 `joinCarPlayNetwork` 第一行就是
  `release()`——后发的把先发的**就地注销**：先发的白等 15s、`onNetworkLost` 回调
  一起消失（上一版刚加的「被动断开自动重绑」于是完全失效）、用户还要面对确认框。
  现在同 SSID 只有一发在跑，其余的等它的结果。日志 2026-11-02 的三处症状同源。
- **建链失败按 3s / 10s / 30s 退避自动重试**：旧实现失败即收工，用户只能自己再点。
  三次用完才停，并明确写「请重启车机侧 CarPlay」——继续怼只会刷屏、还把 CarLife
  引擎反复踢下线。
- **车机 ctrl 邀请即时响应**（`CarPlayCtrlAdvertiser.onInvite`）：空闲态收到邀请
  = 对方正在等我们连，立刻作废退避计时器、马上起一轮。忙（正在连/已推流）时不动，
  交给在跑的那轮。
- **半握手快速定性**：SETUP 回了 200，但 `/info` 没有 displays **且**事件口连不上
  ——不再按手机尺寸兜一个画布硬推（屏上不会出现画面、触摸也没通路，只会把
  「连不上」演成「连上了但黑屏」），直接判定车机侧服务异常并提示重启车机。
  屏幕流 SETUP 失败也不再静默收工，日志会写清是事件口还是 `/info` 不通。
- 单测 **330 例全绿**（新增 10 例：入网互斥/等待方拿到结果/换热点不阻塞/去重窗口/
  force 语义/成功后不去重）。
- 排查与判读见 [docs/archive/connect-recovery.md](docs/archive/connect-recovery.md)。

### 1.2.10 —— 2026-11-02（正式版 · WiFi 断链排查）

> 把「WiFi 到底断没断、什么时候断的」从猜变成能对着时间戳看的日志，同时让被动
> 断开的热点自己回来。

起因：多份现场日志里 CarPlay 会话每 40~80 秒被拆一次，断链前 3 秒却毫无异常；
而「切 WiFi 把链路带走」这个假设无法证伪——旧日志只记录我们主动 `release` 和
`onLost`，**系统侧的被动变化（ROM 踢关联、换信道、热点重启、双 WLAN 争抢）全程静默**。

- **`onLost` 不再只提示**（`SessionController.onCarWifiLost`）：应用专属网络被系统
  断开后，用最近一次 `0x5703` 凭据**原地重绑一次**。旧实现只改提示 + 写日志，
  网络永远不会回来——实测重绑后 8 秒内 CarLife 引擎会报 `7240 未监听`，
  引擎在等网络，而旧代码不会把它拉回来。
- **重绑有 15 秒闸门**：熄火/出范围会连发多次 `onLost`，没闸门就是「重绑→失败→再重绑」
  的风暴，每轮都要 release + requestNetwork，恰好把正在恢复的关联又打断一次。
- **只恢复网络，不自动重建会话**（刻意的取舍）：会话重建要重新配对/建链，会把
  CarLife 引擎再踢一次（它比 AirPlay 脆）。日志明确写「本轮 CarPlay 会话仍需重建」。
- **wlan0 状态心跳**（`net/WifiLinkWatchdog`）：`registerNetworkCallback` 收
  `onAvailable`/`onLost`/`onCapabilitiesChanged`（毫秒级），外加每 5 秒轮询
  「车机网络 / 进程默认网络 / 绑定 SSID」的签名，**只在签名变化时记一行**。
  只监听不请求，避免诊断本身多建一条网络、反过来干扰被测对象。
- 排查口径写进 [docs/archive/wifi-link-watchdog.md](docs/archive/wifi-link-watchdog.md)：
  断链瞬间没有 `WIFI:` 行 → 可以排除 wlan0；有 `onLost` → 才是网络侧。
- 单测 **362 例全绿**（新增 6 例：签名稳定/顺序无关/换热点/丢车机网络/默认网络变化/空态）。

### 1.2.9 —— 2026-11-01（正式版 · 连接健壮性四处加固）

> 修「有画面没声音」背后的真正原因，并把「这次连接多久、慢在哪」写进日志。

- **配对错误码不再被丢掉（最关键）**：`pair-setup` / `pair-verify` 应答里的 TLV
  `Type=Error`（`0x07`）从 1.0 起就被忽略。日志 221747 里车机对两段都回
  `{Error:2, State:4}`——`pair-setup` 报成「M4 缺少 proof」，`pair-verify` 只判
  `State == 4` 干脆**把拒绝读成成功**，派生两把对不上的密钥，加密 SETUP 被静默丢弃
  10 秒，最后降级明文会话（无共享密钥 → 音频与触摸整条跳过）。
  现在每个应答先看 Error 再看 State，抛带错误码的异常，并给出一句可执行的建议。
- **失败分类**：`Error=2`（认证失败）/ `4`（配对数满）/ `5`（次数用尽）属确定性失败，
  本轮停止重试；`3`（退避）/`7`（忙）/`6`（不可用）与未知码仍重试。确定性失败时
  **不再触发「断 BT 重来」**（那只会再失败一次，真车还会拆掉 BT 控制通道），
  但明文会话继续兜底画面，并当场写明「本会话无共享密钥 → 音频与触摸不可用」。
- **短期记忆**：记忆「这台车确定性拒绝配对」15 分钟，下一轮直接跳过注定失败的
  120 秒配对窗口；15 分钟后过期、配对成功即清除、明文 SETUP 被拒仍会补做配对。
- **阶段预算**：每轮连接逐阶段计时并汇总（`STAGE:` 前缀），预算沿用既有常量
  （等端点 5min / 热点 60s / 配对 120s / SETUP 30s / 首帧 20s），超预算会标出来。
  新增**首帧门**：SETUP 成功后 20 秒没收到任何视频帧就明确写一行（只报告不拆链，
  避免与看门狗形成两套超时）。
- **多屏选择**：`/info` 有多块屏时不再盲取第一块——车机声明了 `type` 就按
  `type==0 → 面积 → 帧率 → 声明序` 选主屏，未声明 `type` 时保持旧行为；
  `displayUuid` / `maxFps` 改为取选中那块屏的值。
- **候选地址**：配对开始打印完整候选列表（含地址族），并说明身份判定只看 `pk`
  签名、与地址无关；`pk` 校验失败从「一句 `=false`」改为显式告警（可能连到了同网段
  的另一台 AirPlay 设备），但不中断。
- 详见 [docs/archive/connect-hardening.md](docs/archive/connect-hardening.md)。

### 1.2.8 —— 2026-11-01（正式版 · 音频通道看门狗）

> 修「等一会才连上车机，播放音乐也要等一段时间才出音频」里的后半句。

- **根因是漏配，不是慢**：WiFi 入网把引擎重启后，视频 / 媒体 / TTS 三条 socket 同时
  `Connection reset`。视频有看门狗会重连，音频链路一条都没有——`audioReader()` 读到异常
  只打一行日志就结束，`sockets[9240]` 还留在表里没人重建，声音只能等引擎自己复位推流
  （日志 090105 里等了 88 秒：`08:57:38` 断，`09:00:22` 才见「媒体 音频格式宣告」）。
- **路径 A（主项）**：媒体 `9240` / TTS `9241` 各挂通道状态，看门狗每秒检查，读线程退出即
  判死并重连该端口。用「代次」防止旧读线程把刚接上的新通道秒判死（否则死循环）。
- **路径 B**：socket 活着但 20 秒零 PCM、建立已过 20 秒宽限、视频 3 秒内有帧、且确实该有声
  （引擎发过 `0x30002` 未发 `0x30003`，或音乐会话在播）→ 重连一次，退避 20/40/60 秒、
  最多 3 次。三重设限是必要的：屏幕上没在放声音是常态，只按静默判会反复打断引擎音频管道。
- **格式宣告状态跨重连保留**：它原是读函数的局部变量，重连后新线程会报 48kHz 兜底值，
  把真实的 44.1kHz 覆盖掉（声音变调）。
- 重连只换 socket 与读线程，不动 sink / 发送端，车机侧 RTP 不中断（听感「卡一下」）。
- 详见 [docs/current/audio-channel-watchdog.md](docs/current/audio-channel-watchdog.md)。

### 1.1.1 ~ 1.2.7 —— 2026-10-29 ~ 10-31（补记索引）

这一段此前只写在各版 Releases 正文里，没回填到本节。要点按版本索引如下，
细节点版本号看 [Releases](https://github.com/jjuugk/CarPToCarL/releases)：

| 版本     | 日期         | 主题                                          |
| ------ | ---------- | ------------------------------------------- |
| 1.1.1  | 2026-10-29 | 车机分辨率读全 + 界面显示像素                            |
| 1.1.2  | 2026-10-29 | 界面显示真实码流尺寸（1412 申请、实编 1280 不再谎报同尺寸）         |
| 1.2.1  | 2026-10-30 | 靠近车机自动启动 + 通话音频通道                           |
| 1.2.6  | 2026-10-30 | 靠近车机自动拉起并自动连接；划掉最近任务也收摊、抑制加时限               |
| 1.2.7  | 2026-10-31 | 进程冻结监视与解冻后自动恢复（`PROC` 日志）；目标帧率改为跟随车机 `maxFPS` |

> `1.1.0`、`1.2.2` ~ `1.2.5` 只出过本地 dev 包，未单独发 Release；
> `bieke` 分支另有 `1.2.6-bieke` ~ `1.2.9-bieke` 等带分支标记的正式包
> （versionCode 与主线相同，可互相覆盖安装）。

### 1.0.13 —— 2026-10-27（正式版 · 导航播报有声 + 连接稳定性）

> 1.0.8 ~ 1.0.12 是同一轮设备适配的开发迭代（只出过 dev 包，未单独发版），
> 内容一并合入本版。1.0.7 → 1.0.13 的核心是两件事：**把导航播报接进来**、
> **把「连上又断」的一串问题按真车日志逐条堵掉**。

**修一（本版主项）：车机上放音乐有声音，地图导航播报完全没声音。**

- **根因不是「音量太小」，是那条流从来没被接**：CarLife 有**两条独立音频流**——
  媒体 `9240`（包类型 `0x3000x`）与 **TTS `9241`（包类型 `0x4xxxx`，导航播报/语音提示）**。
  `CarLifeHuClient.audioReader()` 的 `when(type)` 只列了媒体那四个常量，
  TTS 包全部落进 `else` →「暂不处理」→ 丢弃。日志里那条 1280 字节的导航 PCM
  就是这样被扔掉的（`0x40003 音频包（长度 1280，暂不处理）`）。
- **第二层原因**：媒体 sink 有「音乐会话暂停 → 丢弃引擎残留 PCM」的联动，
  而导航播报恰好发生在音乐暂停的时候，就算走媒体通道也会被吃掉。
- **改法**：TTS 通道单独解析（`0x40001` 取格式，**任何带负载的包都当 PCM**，
  长度 0 只记开停），TTS 用自己的 sink 且 `dropWhenPaused=false`，两路共用同一个
  发送端做重采样（导航常 16 kHz 单声道，媒体 48 kHz 立体声）；`AudioSender.feedPcm`
  加 `@Synchronized`，否则两路读线程写同一缓冲会半帧交错出爆音。
- 复测看这三行：`TTS 音频格式宣告` / `✓ 收到导航播报音频（TTS 首包 …）` /
  `音频直通 … 电平 xx%（非零 xx%）`。详见 [docs/archive/audio-call-issues.md](docs/archive/audio-call-issues.md)。

**修二：连上之后反复断、或断了一次就再也连不回来（多台车机实测）。**

- **能力清单从「硬门禁」退回「只记录」**：1.0.8 曾按车机 `0x1D01` 的可收清单裁剪，
  清单里没 `0x4E0D/0x4E0E` 就真不发。真车证据推翻了这条判据——奥迪 MIB3 的清单只有
  5 项、不含 `0x5702`，却完整支持无线 CarPlay（硬拦导致 7000 端口 `ECONNREFUSED` ×45）。
  **清单只能证明「有」，不能证明「没有」**。WiFi 凭据分派改认「双清单都 ≥10 项仍无
  `0x57xx`」（宝马 iD9 形态）才跳过旧协议。
- **MFi 长度记忆支持硬拒绝**：挑战期间被对端断开时，即使该长度已记「成功」也要推翻
  ——迟到应答归属歧义会把 32B 的成功记到 20B 头上，之后每轮必死在 `0xAA05`。
- **僵尸轮次释放**：车机拆链后立刻回连，新端点会被「已有会话在处理中」拒掉，
  只剩 keep-alive 干等。现在保活泵退出即释放互斥（≤200 ms 退场），新轮次清掉
  `connectCancelled`。这修的是「每 ~40 秒一轮」的重连死循环。
- **零回帧不再催问**：车机 `0x4300` 后一个字都不回时，催问（重发问候 + `0x4E0E` +
  `0x4300`）本身就是拆链元凶，现改为静默保活。
- **`0x4300` 报文体三档阶梯**：新版嵌套 → 老版平铺 → 不发，按车机身份持久化记忆。
- **新增 `net/TcpLiveness`**：视频数据口启用 keepalive 10s/3s/3 + `TCP_USER_TIMEOUT=20s`
  （内核默认两小时才探测，车机熄火不发 RST 时画面会永久冻结）。
  AirPlay 控制/事件通道**不设**——控制通道上跑着音频 `SETUP`、`volume` 与 `feedback`，
  1.0.12 曾因此误伤音频，已撤回。
- 详见 [docs/archive/cardeck-0.1.28-port.md](docs/archive/cardeck-0.1.28-port.md)、
  [docs/archive/buick-e2lb-availability-silence.md](docs/archive/buick-e2lb-availability-silence.md)、
  [docs/archive/gm-cinemo-4301-deadlock.md](docs/archive/gm-cinemo-4301-deadlock.md)、
  [docs/archive/citroen-r4-sdp-no-service.md](docs/archive/citroen-r4-sdp-no-service.md)。

**其它**：测试增至 208 例（新增 `AvailabilityBodyMemory`、MFi 硬拒绝/矛盾档等用例）。

### 1.0.7 —— 2026-10-26（正式版 · 双指触控 + 蓝牙地址门禁）

本版两件事：**双指触控**（上文主项）与**本机蓝牙地址门禁**（见下）。

**修一：车机上双指缩放完全没反应（单指点击与拖动都正常）。**

- **根因在路由层，不在车机**：车机本来就是按两槽上报（日志里 `#0(...) #1(...)`），
  `TouchRouter` 也把两个触点都往下传了，但 `CarLifeHijack.handleTouch` 第二行写着
  `if (slot != 0) return true`——第二根手指被当成「已处理」直接吞掉。
- **协议层的表达力**：单点消息（`0x68002/3/4`）的负载是 `CarlifeTouchSinglePoint{x,y}`，
  没有指针概念，双指在旧通道上根本表达不出来。所以改走**复合动作通道** `0x68001`
  （`CarlifeTouchAction{action,x,y}`），`action` 用原始 MotionEvent 动作码，
  指针索引放在高字节：第二根手指按下 = `5|(1<<8)` = **261**，抬起 = **262**
  ——这正是官方 HU SDK「新触摸方式」的用法。
- **单指路径一行未改**：只有出现第二根手指才切换到复合通道，直到整笔手势结束；
  收尾固定「先 `POINTER_UP(手指 1)` 再 `ACTION_UP`」，避免留下永不放开的幽灵触点。
- 新增诊断：首次触摸上报会记一行 `EVENT: 触摸格式 多槽（最多 2 指）` /
  `单指绝对坐标（车机只报一个触点）`——后者意味着这台车的 HID 不给第二个触点，App 侧无解。
- 详见 [docs/current/touch-multitouch.md](docs/current/touch-multitouch.md)。

**修二：本机蓝牙地址没填就点「启动连接」，只会换来一句笼统的「连接失败」。**

- 没填地址就发起连接，车机侧只会 SETUP 403 / CSM 静默丢弃，用户看不到原因。现在改成当场拦下。
- 门禁统一放在 `proceedToConnect()`：手动点「启动连接」、打开 App 后的自动连接、蓝牙/位置
  权限授权后继续，四个入口都汇到这一处，不存在「手动被拦、自动悄悄放行」。
- 判定用「生效地址」而不是「输入框非空」：机型能从 sysfs 自动读到真实地址就不拦，避免本来
  能用的机器被迫多填一步；自动解析也拿不到（该现象常见于脱敏机型）才拦。
- 未填写时的表现：按钮置灰但**仍可点**（禁用态点了没反馈，用户会以为卡死），点击即弹
  「本机蓝牙地址未填写」；英雄卡副标题同步变红字；MAC 输入框下方显示告警；焦点与滚动定位到输入框。
- 输入框里填了合法地址但忘了点「保存」时自动落盘，不会出现「我明明填了还说我没填」。
- 判断只用缓存值，不触发 shell 解析——该函数在 UI 线程高频调用，不能每次花 4 秒跑
  `content query`。

### 1.0.6 —— 2026-10-26（正式版 · 通话后重建音频流）

**修：微信来电挂断后，车机数据照收、却一直没有声音。**

1.0.5 新增的电平表与通话看门狗把这件事从「推断」变成了「读数」：

| 读数 | 数值 | 排除了什么 |
|---|---|---|
| 挂断后电平 | `电平 100%（非零 99%）` 持续 30 秒以上 | 推的是**真声音**，不是内容静音 |
| 车机 `/feedback` `sampleTime` | 32.16 s 内音频钟走了 32.16 s（**1.000 倍**） | 接收端跨通话仍在正常解码排播，不是掉链 |
| 视频 | 全程 60 fps，帧号连续 | 会话与链路都正常 |
| `GET_PARAMETER volume` | `200 OK` 但 **body 为空** | 车机不支持音量查询，改音量这条路无效 |

也就是说接收端在解码、在按实时排播，**只是它的音频输出设备在通话期间被释放后没重新打开**。

- **新增 `rebuildAudioChannel()`**：通话结束 2.5 秒后重建**一整条音频流**——
  新 `streamConnectionID`、新 dataPort/controlPort、新编码器、新同步锚点，并补发 `RECORD`
  把新流纳入已激活的会话。这是「重连一次就好了」在音频层的等价动作，**不动视频**。
- 顺序是「**先协商新的、成功了才停旧的**」：SETUP 被拒时旧流继续推，
  不会把「本来还有声」搞成「彻底没声」。
- 日志新增 `AUDIO: 音频流重建完成（新 dataPort=… controlPort=…）`；失败则
  `重建协商失败——保持原音频流继续推`。

> 若重建后**仍然**无声，说明卡的是车机音源选择（停在蓝牙/电话没切回 CarPlay），
> 车机上把音源切到「CarPlay/媒体」再切回即可恢复——这一步 App 侧没有可用的协议接口。

### 1.0.5 —— 2026-10-26（诊断版）

- **PCM 电平表**：每 5 秒报一次 `音频直通 … · 电平 X%（非零 Y%）`，
  一眼区分「引擎没声音」与「车机没放出来」。
- **通话状态看门狗**：每秒读 `AudioManager.mode`，记录 `NORMAL→IN_COMMUNICATION→NORMAL`；
  通话结束时重新核对车机音量并补一轮同步包重锚。
- **停摆判定修正**：原来按「完全无帧」判断，但来电时引擎仍发 0.8 fps 心跳帧，
  永远不会触发；改为按帧率低于 2 fps 判定。

### 1.0.4 —— 2026-10-26（正式版 · 音频握手修复）

**修：连上后一段时间内没有声音、来电挂断后一直没声音。**

两份日志定位到四个独立成因，详见 [docs/archive/audio-call-issues.md](docs/archive/audio-call-issues.md)。

- **音频同步包「发一次就死」**（真 bug）：音频 SETUP 后 1 秒，第一个同步包撞上
  车机还没监听的 `controlPort`，`ECONNREFUSED` 被当成致命错误，同步线程直接退出——
  整场会话再没有任何 `RTP↔NTP` 锚点。现在改为**每秒重试、连续失败 10 次重开套接字**，
  并在日志里区分「失败第 N 次」与「恢复」。
- **新增 `resyncAnchor()`**：引擎音频中断后恢复时（来电结束、路由切回）补发 3 个同步包，
  立刻重新对齐车机时钟，缩短恢复瞬间的开头静音。
- **识别引擎音频开停信号** `0x30002` / `0x30003`（长度 0 的音频包，此前只记一次「暂不处理」）：
  来电时引擎发 `0x30003` 停音频、挂断恢复播放发 `0x30002`，现在两者都会落日志。
- **画面源停摆看门狗**：8 秒没有新帧记一条带时长的日志，恢复时记停摆时长——
  用于把「引擎真没画面」与「链路/车机解码问题」分开（两者处置完全不同）。
- **暂停丢弃计数**：按媒体会话状态丢 PCM 的旧逻辑每 30 秒记一次丢弃包数，
  用来排查导航播报是否被误判成「音乐已暂停」而丢掉。
- **暂停截断改为 15 秒窗口**（原来一旦暂停就永久丢）：连上车机时手机里常驻一条暂停的
  音乐会话是常见情况，旧逻辑会把导航播报/提示音一直当「残留」丢掉——正是「开导航没声音」。

> **来电黑屏的定性**：日志显示链路全程正常（keepAlive/timesync/feedback 都有），
> 只是画面源在 37 秒里只给了 4 个心跳帧、零个新 IDR——通话界面是系统安全窗口，
> 录制拿不到内容，这是 Android 的限制，不是本 App 的链路问题。挂断后「无声音」
> 同理是引擎没恢复 PCM（`0x30002` 迟到 2.5 分钟），不是 App 停发。

### 1.0.3 —— 2026-10-25（正式版 · 交互精简）

**[下载](https://github.com/jjuugk/CarPToCarL/releases/tag/v1.0.3)** ——
`CarPToCarL-1.0.3-release.apk` / [`CarPToCarL-latest.apk`](https://github.com/jjuugk/CarPToCarL/releases/latest/download/CarPToCarL-latest.apk)

**上车就不用点按钮了**

- **「启动后自动连接」开关**（连接准备卡顶部，**默认开启**）：打开 App 即自动发起连接，
  走的是和手动点「启动连接」完全相同的链路（权限 → 蓝牙开关 → WLAN → 会话），会话启动本身幂等，不会双开。
  - 只在**冷启动**触发，旋转 / 重建不会重复发起。
  - 前置条件不齐时会等待而不是硬连：免责声明未接受时等接受；启动残留虚拟屏扫描未完成、
    或有残留待确认时等扫描结束（避免「是否清理残留屏」与热点确认弹窗抢焦点）。
  - 想在连之前先改「下次连接起效」的项（分辨率缩放、CarLife 劫持开关）时关掉它即可。
- **首页移除「画质增强」**：实测那条 MediaFormat 通道对码率 / 帧率无效，而写调试配置就会让
  CarLife 进入调试模式，白担开销。`MANAGE_EXTERNAL_STORAGE` 权限也随之不再需要。
- **目标帧率固定 60**：取消 30/60 二选一，会话建立时按 `DisplayPrefs.FPS = 60` 申请；
  英雄卡统计行由「分辨率 · 实测/目标 fps」改为「分辨率 · 实测 fps」。
  ⚠️ 真正决定出帧的仍是**荣耀车联「投屏显示设置 → 帧率」**（默认 20），见根 `README.md` 快速上手 / [`docs/current/PROJECT-GUIDE.md`](docs/current/PROJECT-GUIDE.md) §4。

**真机验证（2026-10-25 晚，荣耀 PTP-AN10）**

- `adb install -r` 从 1.0.1 覆盖安装成功（同签名证书，无冲突），`versionCode` 10003 生效。
- **自动连接整条链在真机上跑通**：冷启动后未触碰界面，日志自行出现
  `CARLIFE: → 帧率变更 id=98316 fps=60（上限 60）` 与连续的 `VIDEO: 帧 #N ... 已发送`，
  即「冷启动 → 700ms → 权限 / 蓝牙 / WLAN 前置 → 会话建立 → 推流」无需手动点按钮。
- 同时确认目标帧率按 60 申请（此前默认档为 30）。
- 验证方式供参考：release 包不可 `run-as`，看会话主线用
  `adb logcat -d | grep CarPlaySender`（需过滤荣耀系统噪音）。

### 1.0.2 —— 2026-10-25（正式版 · 合规补充）

**[下载](https://github.com/jjuugk/CarPToCarL/releases/tag/v1.0.2)** ——
`CarPToCarL-1.0.2-release.apk` / [`CarPToCarL-latest.apk`](https://github.com/jjuugk/CarPToCarL/releases/latest/download/CarPToCarL-latest.apk)

**把「来自哪里」写进说明**

- README 新增「与参考项目 CarDeck 的关系」：本项目参考了独立项目
  [CarDeck](https://github.com/shaonialife/cardeck)（MIT）的 iAP2 / AirPlay 协议实现、
  密码学封装、蓝牙链路与工程骨架；两者非同作者，其版权声明按 MIT 要求保留。
- `NOTICE` 新增第 0 节 `Provenance`（随 APK 打包进 `assets/NOTICE.txt`）；
  `docs/current/LEGAL-NOTES.md`、`DISCLAIMER.md` 同步标注来源。
- 运行时仍可见的历史命名（日志目录 `下载/CarDeck`、进程启动行 `CarDeck`）注明是渊源而非依赖。
- **功能无改动**：这一版只有文档与随包声明变化。

### 1.0.1 —— 2026-10-25（正式版 · 补丁）

**修：CarPlay 会话保持时，CarLife 断开重连后车机不再出画面。**

- `VideoSender.onSourceRestart()`：CarLife 换一轮会话 → 清 `configSent` 重发 VideoConfig、
  丢弃旧 IDR、新 IDR 到达前拒收 P 帧；`cachedCsd` 兜底（新 IDR 不带 SPS/PPS 也能发 config）。
- 会话中途 SPS 变化（改车联分辨率 / 引擎重建编码器）自动重发 config，不再花屏。
- 源重启后 4 秒零帧 → 自动请求引擎重建编码器（补 SPS+PPS+IDR）。
- `seedCsd()`：车机重新接上通道时先用缓存 SPS/PPS 预置 csd，缩掉「等引擎重建」的黑屏窗口。
- `frameCounter` 明确不归零（同一条流 nonce 不能复用），见 [`docs/archive/connect-recovery.md`](docs/archive/connect-recovery.md)（历史取证）。

**诊断可读性**

- 蓝牙会话收尾按 `BtSessionGate.sessionActive` 区分「iAP2 已迁到 WiFi 隧道（正常）」与
  「端点未拿到就断开（故障）」两种文案，不再把 WinPlay 的正常交接写成「等待接收端重连」。

### 1.0.0 —— 2026-10-25（首个正式版）

从 0.1 的实验性劫持走到「装完能日常用」，这一版把前面踩过的坑都收敛成了规则：

**连接与稳定性**

- 无线 iAP2 + AirPlay 全流程：0x4301 拿热点凭据 → PairVerify → H.264 推流 → HID 触摸回传
- 修 0x5001 **双重封包**：蓝牙链路多出 136B 净荷，对端接收进程当场崩（模拟器「接收进程异常」）
- 视频 socket 加**写锁**（nonce 依赖到达顺序，只锁写字节不够）+ 断链重连窗口（3×2s），  
  重连后重置帧计数 / IDR 缓存 / `configSent`
- 空闲 1.5s 起每 2s 重发**最后一个 IDR**（绝不重发 P 帧，重复 P 帧会花屏）
- 连接目标回退：目标设备连续 2 轮失败即放开全部已配对设备，不再死等 44s

**画面**

- CarLife 码流**直通**（不重编码），`VideoConfig` 声明跟车机画布
- SPS 解析修正（constraint flags 只读 8 位，多读 8 位会导致整段错位 → 一直解析失败）
- 帧率：车联「投屏显示设置 → 帧率 = 60」+ `98316` 申请 60，实测 ~60fps（默认档只有 20）
- 分辨率：车联保持「默认」，与车机实际分辨率对齐（`needAdapterScreen=true`，宁可黑边不拉伸）

**触摸**

- **命令 ID 纠正**：`DOWN=0x68002 / UP=0x68003 / MOVE=0x68004`（旧版全错一格，  
  手指一动就抬笔 → 「能点、点得准，但拖不动」）
- **坐标原样透传**：引擎自己按容器尺寸换算，App 再缩放一次就是「点偏」
- 异步队列：DOWN/UP 保序、MOVE 队尾合并、上限 8，连续滑动不积压
- 缺 UP 自愈：220ms 新手势判定补发 UP + 3s 超时兜底，躲开引擎 `eventIng` 死锁

**音频与媒体**

- PCM 直通，播放 / 暂停联动
- 歌名 / 歌手 / 歌词：98386 `MEDIA_LYRIC_SUPPORT=1` + iAP2 0x5001  
  （订阅按 1.5s/4s/8s/15s/25s 退避重试，不再「订阅那一刻没读到就整程空白」）
- 通知监听器自愈：`requestRebind` + watchdog；MagicOS 上该 API 不生效，需去设置页关开一次

**工程**

- 版本号单一来源：`appVersionName` 推导 `versionCode`（1.0.0 → 10000）
- lint 基线 + 提交前钩子；release 走 `lintVitalRelease`，构建不过直接失败
