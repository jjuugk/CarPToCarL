# AA 能力接入矩阵（2026-12-08）

> 口径：**已接入** = 有代码路径且在本机 DHU 会话里跑出过日志；**未接入** = AARE 有通道/能力，
> 但主仓没有任何消费者（或压根没建通道）。真车未验的一律标在备注里，不写成已通过。

## 1. 主链路

| 能力 | 状态 | 实现位置 | 备注 |
|---|---|---|---|
| 画面（CarLife → AA） | 已接入 | `AapVideoSink` + `AapFrameBridge` | DHU 出图，`frames/ACK/csd` 都有数 |
| 媒体音频 | 已接入 | `AapAudioSink`（有状态 Catmull-Rom） | 44.1k→48k 由车机档位决定 |
| 导航播报音频 | 已接入 | 第二个 `AapAudioSink`（GUIDANCE） | 16k/1 档位存在时优先 48k/1 |
| 触控回注 | 已接入 | `TouchMapper` + `CarLifeHijack.handleTouch` | 坐标域取车机 `touchscreen` 声明，未声明回落画布 |
| 物理键 / 旋钮 | 已接入 | `AapKeyMapper` + `dispatchKey/dispatchKnob` | 与 adb 注入共用同一条路径 |
| 分辨率 | 已接入 | `AapVideoConfig` + 98311/98386 | `force=true` 重建分支已实测（800×480@30） |
| 有线（USB AOA） | 已接入（未真车） | `AapUsbAccessoryActivity` / `AapUsbProbe` | 权限弹窗与 accessory 时序未验 |
| 无线（RFCOMM→WiFi→TCP） | 已接入（未真车） | `WirelessConnector` + `WirelessAutoStarter` | 车机 ACL 一上来就自动连，非 AA 协议时忽略 |

## 2. 本轮补齐（2026-12-08 下午）

| 能力 | 状态 | 说明 |
|---|---|---|
| 音频焦点 | 已接入 | RUNNING 后 `requestAudioFocus(GAIN)`；收到 `LOSS/LOSS_TRANSIENT` 才停送 PCM，DUCK 不衰减 |
| 车机电量 | 已接入 | `AapBatteryReporter` 挂到 RUNNING/CLOSED（原来整个类没有调用者） |
| Now-Playing | 已接入 | `AapNowPlaying`：CarLife `MD_MEDIA_INFO` → `MediaPlaybackChannel.metadata`，播放状态 2s 轮询去重 |
| 蓝牙通道 | 已接入 | 车机列了 `bluetoothService` 就打开；本机地址拿不到（Android 隐藏）时不发配对请求 |
| Wi-Fi 投影通道 | 已接入 | 车机列了就打开（部分车机据此判断能力匹配） |
| 无线自动连接 | 已接入 | `WirelessAutoStarter` 常驻进程；仅 AA 协议 + 无会话时发起 |
| 导航状态（仪表箭头） | 已接入（未真车） | `AapNaviGuide`：CarLife `0x10030` / 高德 → `NavigationStatusService`。1.6+ 发 `NavigationState`+`CurrentPosition`，1.5 及更老发 `NextTurnEvent`+`DistanceEvent`；两源按 `amap_navi_source` 互斥 |

## 3. 仍未接入

| 能力 | 现状 | 影响 / 代价 |
|---|---|---|
| 通话状态（`PhoneStatusChannel`） | 未建通道 | 车机不能显示/操作通话。通话本身走蓝牙 HFP，不影响通话可用性 |
| 传感器（车速/挡位/日夜/手刹） | 通道建了，数据丢弃 | CarLife 用手机 GPS 与自身日夜模式；车机数据没有回灌引擎 |
| 车机麦克风 | 通道建了，数据丢弃 | 语音键走 CarLife `VR_START` → 手机麦；车机麦没有消费者 |
| `width_margin` / `height_margin` 留边 | 未处理 | 带边距的车机（奥迪 1920×1080 + 底部 128）底部会被压掉；要真解决需转码/合成层 |
| 副屏 / 仪表视频（`displayType != 0`） | 未过滤 | 多屏车机可能把副屏档位当成主屏。当前按「第一个带 videoConfigs 的 mediaSink」取，真车多屏时需按 `displayType==0` 过滤 |
| 会话健康（CPU 锁 / 卡顿监控 / 断线重拨） | 未接入 | 参考工程有 `acquireCpuWakeLock` / `startStallMonitor` / `wirelessRedials`；本项目靠前台 Activity，息屏后进程会被冻结 |

## 4. 已知坑

- `start_aap_tcp` 写完即删：App 每次重启都要重新注入，否则 5277 不监听；DHU 退出后 `adb forward` 也会丢。
- 部分 ROM 吞第三方 logcat：关键节点必须写 `files/aap_tcp_diag.log`，否则无法取证。
- 息屏后进程被冻结：注入通道与 accept 都会停摆，验证时必须 `svc power stayon true` 且保持解锁。
