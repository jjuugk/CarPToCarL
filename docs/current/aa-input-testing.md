# AA 输入验证：DHU 车机形态 + adb 按键注入

验证 Android Auto 的按键映射（`aap/AapKeyMapper`）与触摸回注时，有两种手段，互不替代。

## 1. DHU 车机形态（声明能力）

DHU 不是 USB HID：AA 的输入走 AAP `InputSource` 通道，DHU 通过 ini 向手机**声明**
支持哪些输入源，再用 `-i` 决定自己怎么接收你的操作。

```
desktop-head-unit --adb=5277 -c <配置.ini> -i touch|rotary|hybrid
```

本机预设放在 `.tools/dhu-bench/configs/`（该目录不进仓库），`run-dhu.bat` 无参双击弹菜单：

| 配置 | 分辨率 | 声明能力 | 用途 |
|---|---|---|---|
| `touch_720p` | 1280×720 | touch | 最常用，触摸坐标验证 |
| `touch_1080p` | 1920×1080 | touch | 真车常见档位 |
| `touch_1080p60` | 1920×1080 | touch | 60fps 档位 |
| `rotary_800` | 800×480 | controller + playbackstatus + **instrumentcluster** | **旋钮车机**，DPAD/确认/返回/播放键 + 仪表箭头 |
| `hybrid_720p` | 1280×720 | touchpad + touchpadnavigation + controller | 触控板 + 控制器混合 |
| `margin_1080p` | 1920×1080 | touch + `marginheight=128` | **margin 验证**（奥迪类底部状态栏） |
| `full_720p` | 1280×720 | 全部（含 instrumentcluster） | 服务发现全能力 |

ini 里可配的键：`touch`、`touchpad`、`touchpadnavigation`、`touchtapasselect`、
`controller`、`instrumentcluster`、`playbackstatus`、`resolution`、`dpi`、`framerate`、
`marginwidth`、`marginheight`。

**局限**：DHU 只能把 PC 键盘映射成有限几个键（方向键 / 回车 / 返回），方控键、
语音键、旋钮格数在 DHU 里按不出来。

## 2. adb 按键注入（覆盖全部键）

`AapLinkManager` 在 debug 包启动时挂一个轮询线程，读 `files/aa_key_inject`
（执行后删除），把命令送进**与车机 `InputReport` 完全相同**的分发路径
（`dispatchKey` / `dispatchKnob`），所以测出来的行为就是真车行为。

```bash
adb shell "run-as io.github.shaonialife.carptocar.debug sh -c 'cd files && printf \
\"key 87 down\nkey 87 up\nkey 85 down\nkey 85 up\nkey 231 down\nkey 231 up\nknob 3\ntouch 400 240 down\ntouch 400 240 up\n\" > aa_key_inject'"
```

命令：

| 命令 | 含义 |
|---|---|
| `key <keycode> down\|up` | 单个 Android keycode（与 AA `InputReport` 同值） |
| `knob <delta>` | 旋钮相对事件，正 = 顺时针，一次最多 8 格 |
| `touch <x> <y> down\|up` | 触摸边沿，坐标域 = AA 帧像素（需会话已定档） |
| `navi <icon> <remainMeters> [road...]` | 一条导航诱导，`icon` 是高德 ICON 码（2 左转 / 3 右转 / 11 进环岛…） |
| `naviend` | 导航结束，发 `NavigationStatus.INACTIVE` |

常用 keycode：`85` 播放/暂停、`87` 下一首、`88` 上一首、`231` 语音、
`4` 返回、`3` HOME、`19/20/21/22` 上下左右、`23` 确认。

`navi` 走 `CarLifeHijack.injectNaviNextTurn`，也就是引擎真推 `0x10030` 时
**完全相同**的扇出路径（含 `latestNaviNextTurn` 与全部监听器）。DHU 自己不导航，
没有这条命令就无法验证仪表箭头：

```bash
adb shell "run-as io.github.shaonialife.carptocar.debug sh -c 'cd files && printf \
\"navi 2 450 人民路\\nnavi 3 1200 建设大道\\nnaviend\\n\" > aa_key_inject'"
```

前提是车机**声明了** `instrumentcluster`（`NavigationStatusService`），否则 host
不建 `navStatus` 通道，diag 会写一次「车机未声明 NavigationStatusService」。

结果看 `files/aap_tcp_diag.log` 的 `INJECT ...` 行；实际发送结果在 logcat 的
`AA key keycode=... kind=... sent=...` / `AA knob delta=...` /
`tx navstatus NAV_STATUS|NAV_STATE`（`NAV_CURRENT_POSITION` 属高频流，
AARE 的 `ProtocolTrace` 刻意不打印，但确实会发）。

## 3. 注意事项

- **App 在后台会被 Android 冻结**，轮询线程停摆，写文件没反应；注入要在 App
  前台或 AA 会话活跃时做。
- `files/start_aap_tcp` 是**写完即删**的标志，app 每次重启后 5277 不会自起，
  必须重新注入标志再启动。
- DHU 退出后 `adb forward tcp:5277` 会丢，重连前要重建。
- 注入只读第一份快照：一次写入的多行按顺序执行，写完即删，不做去重。
