# 车机热点凭据预热方案（待评审，2026-12-22）

> **状态**：📐 方案，未实施。本文只描述改动设计，不改任何代码。
> **目标**：把「加入车机热点」从凭据到达后才开始，提前到用户点「启动连接」时就开始，
> 消除偶发的 15s+20s+12s 阶梯等待。

## 1. 问题回顾

加入热点目前**必须等凭据**（`0x5703`，或新协议车的 `0x4301` 无线组）。凭据晚到时，
入网从零开始，最坏叠加：

| 段 | 等待 | 触发条件 |
|---|---|---|
| specifier 正式窗口 | 15s | 系统没静默满足请求 |
| 宽限（不解绑） | 20s | 系统没回 `onUnavailable`（确认框挂前台） |
| 建议兜底 | 12s × 最多 2 次 | specifier 失败且建议未授权 |
| **合计** | **最多 ~59s** | |

历史定谳（`archive/connect-hardening.md`）：某轮 29.7s = 车机回连 14.9s + WiFi 入网 7.7s
+ `/info` 应答 3.3s 叠加。这些超时都是被真机翻案过的结论，**不砍超时**，只让快路更常命中。

## 2. 核心洞察

`NetworkMemory` 已经持久化了**上次成功建链的完整凭据**（SSID/密码/信道/安全类型，
TTL 30 天，只记出过首帧的），但当前只用于「0x4301 不来时的端点合成」，没用于提前入网。

而 `WifiCarPlayConnector.registerSuggestion()` 是一个**可安全提前做**的动作：

- 幂等（重复登记返回 `ADD_DUPLICATE`，不刷屏）；
- 不弹确认框（只有首次一条授权通知，授权后进范围自动连）；
- 不碰当前绑定网络（不像 `requestNetwork` 会 `release()`）；
- 当前 `autoJoinCarWifi()` 已经在凭据到达后调用它——预热只是**把这一步提前**。

## 3. 改动设计（三处，全部小改动）

### 3.1 `startConnection()` 里加预热（主改动）

位置：`SessionController.startConnection()`，`ctrl 广播发布`之后、`bluetoothClient.start()`之前。

```kotlin
// 热点凭据预热：用上次成功建链的记忆，提前登记 WiFi 建议，让系统在后台先关联。
// 只登记建议（幂等/不弹框/不解绑），不发 requestNetwork——后者会 release 当前网络、
// 且可能弹确认框，凭据未确认前不能做。
Bg.run("wifi-prewarm") {
    val cached = NetworkMemory.pick(context)
    if (cached == null) {
        appendLog("WIFI 预热：无历史凭据，跳过")
        return@run
    }
    val ep = cached.endpoint
    if (!NetworkMemory.isCacheable(ep)) return@run
    val ok = wifiConnector?.registerSuggestion(ep.ssid, ep.passphrase, ep.securityType) == true
    appendLog(
        "WIFI 预热：登记 ${ep.ssid} 的建议（${NetworkMemory.describeAge(cached.savedAtMillis)}成功过）" +
            " → ${if (ok) "已登记，等系统后台关联" else "登记失败，沿用原流程"}"
    )
}
```

**为什么只登记建议、不做完整入网**：
- 目标车机可能还没开热点（还没连上蓝牙），此时 `requestNetwork` 必然超时 + 浪费一轮；
- 建议是「后台生效」的：系统一旦发现该热点就自动关联，等真凭据到达时手机可能已经挂在热点上，
  `autoJoinCarWifi` 里的 `adoptIfAlreadyConnected` 直接复用 → 从 15s+ 变成 0s；
- 不碰当前网络、不弹框，对已通车型零扰动。

### 3.2 预热只在「没有连接会话」时做

`startConnection()` 已有 `sessionWanted` / `attemptGate` 状态机。预热放在 `Bg.run` 里，
加一句 `if (!sessionWanted) return@run` 防止启动后立刻取消还去登记。

### 3.3 凭据到达时的命中校验 + 失败 forget

`onWifiCredentials()` 里已有 `ctrlAdvertiser?.ensureForNetwork(wifi.ssid)` 做对齐。
预热后增加一条日志，说明「预热是否命中」：

```kotlin
val cached = NetworkMemory.pick(context)
if (cached?.endpoint?.ssid == wifi.ssid) {
    appendLog("WIFI 预热命中：${wifi.ssid} 的建议已提前登记（本轮走快路）")
} else if (cached != null) {
    appendLog("WIFI 预热未命中：缓存 ${cached.endpoint.ssid} ≠ 本轮 ${wifi.ssid}，以真凭据为准")
}
```

入网失败路径（`joinCarWifiOnce` 返回 `Unavailable` 且已确认不是用户取消）保持现有
`NetworkMemory.forget()` 语义——预热用的是同一份记忆、同一条失败路径，不需要额外 forget。

## 4. 安全边界与红线

1. **不改任何已通车型默认行为**：预热只加一个幂等登记，不碰 specifier 窗口/宽限/建议等待的
   任何超时值，不改入网决策树（`WifiJoinGate` / `NetworkReusePolicy` / `SilentJoinPolicy` 全部不动）。
2. **不弹框**：`registerSuggestion` 首次只发一条系统通知（不是模态框），用户不点也不影响本轮；
   授权后长期有效。
3. **不拿错密码**：`NetworkMemory.pick(currentSsid)` 在手机已挂在某热点时优先同名条目；
   真凭据到达后按 SSID 核对，不一致以真凭据为准（缓存只用于提前登记，不用于冒充本轮凭据）。
4. **凭据永不上云**：`NetworkMemory` 是本地 SharedPreferences（用户 2026-11-21 已选定明文落盘），
   预热只读本地，不涉及任何网络外发。
5. **失败可自愈**：预热建议未授权 → `registerSuggestion` 返回失败 → 仅记日志，沿用原流程；
   缓存密码过期 → 真凭据到达时覆盖、或入网失败时 `forget`。

## 5. 验证计划

| 场景 | 预期日志 | 预期效果 |
|---|---|---|
| 首次连接（无记忆） | `WIFI 预热：无历史凭据，跳过` | 行为与现在完全一致 |
| 第二次连接（同车机） | `WIFI 预热：登记 XXX 的建议` → `WIFI 预热命中` | 若系统后台已关联，`adoptIfAlreadyConnected` 秒级复用 |
| 凭据未到但建议已生效 | `WIFI 复用判定：系统已关联 → 绑定即可用` | 省掉 15s+20s |
| 换车机（不同 SSID） | `WIFI 预热未命中：缓存 A ≠ 本轮 B` | 以真凭据为准，不拿错密码 |
| 建议未授权 | `登记失败，沿用原流程` | 退回现在的路径，无回归 |

单测：`NetworkMemory.pick/merge/fresh` 已有覆盖；预热逻辑本身是 Android 调用，
不做纯逻辑单测，靠日志与真机 A/B 验证。

## 6. 不做的事（明确排除）

- 不提前 `requestNetwork` / `WifiNetworkSpecifier`（会 release 网络 + 弹确认框，凭据未确认前危险）；
- 不砍 `SPECIFIER_JOIN_TIMEOUT_MS` / `GRACE_MS` / `SUGGESTION_SILENT_WAIT_MS`（真机翻案过的结论）；
- 不改 `WifiJoinGate` / `SilentJoinPolicy` / `NetworkReusePolicy` 的决策树；
- 不引入 Shizuku / root（已移除）。

## 7. 风险与回滚

- **风险**：预热建议可能让手机在用户没准备连接时自动连上别的车机热点（同一台车多热点场景）。
  缓解：`NetworkMemory.pick(currentSsid)` 同名优先 + 只记最近 5 台 + 30 天 TTL。
- **回滚**：删掉 3.1 的 `Bg.run("wifi-prewarm")` 块即可，其余代码零改动。
