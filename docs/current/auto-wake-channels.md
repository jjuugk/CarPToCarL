# 自动拉起：两条唤醒通道（2026-11-30）

> 状态：现行。对应代码：`bt/CarApproachWake.kt`、`bt/CarApproachReceiver.kt`、
> `bt/CarAclDisconnectReceiver.kt`、`bt/CarCompanionWake.kt`、`bt/CarCompanionService.kt`。
> 历史结论见 `archive/car-approach-autostart.md`（1.2.0–1.2.6，时序与抑制规则仍有效）。

## 1. 收敛原则：两条信号，一个入口

- **系统伴生设备 presence（主通道，Android 12+）**：设置页显式关联目标车机后，
  `CompanionDeviceManager.startObservingDevicePresence(mac)` 让系统直接绑定
  `CarCompanionService`；`onDeviceAppeared` 在冷启动/锁屏/进程被杀时都能收到。
- **蓝牙 ACL 广播（兜底）**：`CarApproachReceiver` 静态收 `ACL_CONNECTED`，进程被杀后
  系统投递时也能拉起。

两条路都只调用 `CarApproachWake.onCarAppeared()`：地址匹配 → `CarApproachPolicy`
（开关 / 目标 / 已有会话 / 抑制 / 90 秒节流 / 重试中）→ 拉 `MainActivity` 并带
`EXTRA_CAR_APPROACH` → 前台 `maybeAutoConnect()`。3.5 秒核章失败发兜底通知。

**不能后台直连**：1.2.2 实车结论——后台直连握手能过但车机收不到数据，因为 CarLife
7240 接管、编码器、MediaProjection 授权、启动自检都挂在 Activity 上。伴生设备带来的
FGS 后台启动豁免只抬进程优先级，不能替代 Activity。

**静默触发（2026-11-30 修）**：`car_approach_silent_ui` 的 1.2 秒退后台由
`MainActivity.scheduleSilentExit()` 统一负责，`onCreate`（冷启动）与 `onNewIntent`
（任务栈复用，即第二次以后靠近的正常路径）都会走。以前 `onNewIntent` 不读该偏好，
导致「第一次静默、以后必弹界面」。用户正盯着 App 时不退；免责声明未接受时不退。
权限授权后续跑沿用原始 `allowDiscoverable` 来源，自动拉起不会被当成手动请求可发现。

## 2. 组件启停与收摊

| 组件 | 触发 | 随开关启停 |
|---|---|---|
| `CarApproachReceiver` | `ACL_CONNECTED` → 拉起 | **是**（`setComponentEnabledSetting`，`DONT_KILL_APP`） |
| `CarAclDisconnectReceiver` | `ACL_DISCONNECTED` → 30 秒收摊 | **否**，必须常驻 |
| `CarCompanionService` | 系统按 association 绑定 | 由 `CarCompanionWake.sync()` 的观察状态控制 |

若把断开接收器也禁用，关掉自动拉起后进程再也不会收摊；这是拆分的原因。
`SenderApp.onCreate`、自动启动开关、目标车机变更、`onResume` 都会同步这三者状态。

**闹钟到点不等于一次性判定**（2026-11-30）：`CarIdleGuard.onTimeout()` 命中
`STREAMING` / `UI_VISIBLE` 时会重排复查闹钟（10 秒 / 30 秒），直到条件变成 `CLOSE` 才收摊。
原因是 `disableBluetooth` 交接本身会断 ACL，而 30 秒后画面往往还在 Wi-Fi 上推；旧实现
判一次 `STREAMING` 就 return，之后会话结束也没有新的 ACL 事件来重启计时，进程会一直挂着。
`STILL_CONNECTED` 不重排——回连由 ACL_CONNECTED 路径接管。

## 3. 伴生关联约束

- 必须在设置页「增强发现（伴生设备唤醒）」里**显式申请**，系统确认框由用户点；
  默认不关联，关掉自动启动时 `sync()` 停观察，换车机时解除旧关联。
- API 31/32 与 33+ 走两套重载：31/32 用 `associate(request, callback, handler)` +
  `onActivityResult` 收口；33+ 用 `associate(request, executor, callback)` +
  `onAssociationCreated`。`myAssociations` / `disassociate(id)` 仅 33+，旧版用
  `associations` / `disassociate(address)`。
- 清单新增三项 `REQUEST_COMPANION_*` 权限与 `android.software.companion_device_setup`
  feature；`CarCompanionService` 需 `BIND_COMPANION_DEVICE_SERVICE` + 对应 intent-filter。

## 4. 通知点击兜底

`CarPlayService` 常驻通知与「被系统拦下」提示的 PendingIntent 都带
`EXTRA_CAR_APPROACH`。以前不带：点击只把界面打开，`onNewIntent` 直接 return，
服务被回收后点残留通知不会重连。

## 5. 蓝牙可发现弹窗（2026-11-30）

`ACTION_REQUEST_DISCOVERABLE` 的系统授权框**不能由应用代点**，隐藏的 `setScanMode()`
需系统签名且 API 31+ 反射被拦。要「不弹窗」只能不请求：

- 新增 `bt/DiscoverableOption`（偏好 `bt_request_discoverable_v1`，**默认关**）；
- 自动拉起路径 `startConnectionNow()` 默认 `allowDiscoverable=false`，绝不弹框；
- 只有用户手动点「启动连接」且开关打开时才请求；荣耀实测申请 300 秒会被系统截断为 120 秒。
- 已配对车机按配对关系回连即可，不需要手机回应 inquiry；只有 MBUX「CarPlay 列表为空」
  这类「只列本轮扫描结果」的场景才需要临时打开该开关。

## 6. 尚未做 / 验证边界

- 伴生通道**未实车回归**：需在荣耀/一加的 Android 12/13/14 上验证系统确认框、
  冷启动、锁屏、进程被杀四条路径，以及厂商冻结后系统是否仍会绑定服务。
- 车机侧反拉（`PackageManager` 找投屏入口 + 8 秒断流 watchdog）本轮未实现。
- 7240 首帧仍只作为素材就绪信号，**不作为自动拨号触发器**（已知会把荣耀欢迎页当画面）。
