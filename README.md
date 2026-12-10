# CarPToCarL-Samsung

面向国行三星 Galaxy 的 [CarPToCarL](https://github.com/jjuugk/CarPToCarL) 适配分支。手机通过系统「三星车联」里的百度 CarLife+ 提供车机界面，本应用将 H.264 码流直通到无线 CarPlay 接收端，并将接收端触控回传给 CarLife+。

这是独立的兼容性实验项目。请在停车时配置和测试。许可证、版权声明和使用边界见 [LICENSE](LICENSE)、[NOTICE](NOTICE) 和 [DISCLAIMER.md](DISCLAIMER.md)。

## 已验证的平台

| 手机与接收端 | 实测结果 |
| --- | --- |
| 国行 Galaxy S24 → DiPlay | `1.2.70-samsung-test3` 实测出画和触控正常。CarLife+ 实际码流与 DiPlay 触控视图均为 **2296×1080**，该轮未触发 720p 回退。 |
| 国行 Galaxy S24 → Porsche Macan EV | `1.2.97-samsung-test7` 已收到本机引擎的 1280×720 首帧。两次实测均在首次 RFCOMM 写入时遇到 Broken pipe，iAP2 会话未建立。`test10` 待实车验证。 |

DiPlay 成功的一轮从接收端连接到真实画面约 22 秒，其中本机 CarLife+ 引擎接通后约 2.3 秒收到首帧。具体时间以当次设备和连接状态为准。

## 三星适配改动

- **三星车联入口**。在「连接准备」中加入「打开三星车联设置」。按钮只在系统能解析到已启用、可公开启动的三星车联设置页时显示。进入设置后，由用户继续进入百度 CarLife+ 的无线连接流程。
- **按接收端尺寸初始化**。每次创建本机 CarLife+ 引擎会话时读取最近一次接收端通告的画布尺寸，包括同一次应用运行中的重连。没有记录时使用 1280×720。
- **首帧超时回退**。三星设备已下发编码初始化、所申请的宽或高超过 1280×720、且约 10 秒仍未收到引擎帧时，本次引擎会话尝试一次 1280×720。触控继续使用接收端视图坐标。
- **连接日志**。「复制日志」和导出日志可保留较早的关键事件，包括接收端通告尺寸、编码申请、引擎确认、引擎首帧、SPS 实际尺寸和提示帧。iAP2 协商中止时记录通道耗时、成功写入量、收到的字节数和对端帧数。
- **测试包**。Debug 版为 `1.3.5-samsung-test10`，包名 `io.github.shaonialife.carptocar.samsungtest10`。本版使用独立调试签名，可与 test9 并存。首次启动需单独授权并配置本机蓝牙地址和目标车机。

## 使用方法

1. 在 Galaxy 上保留系统「三星车联」(`com.samsung.android.carlink`) 和系统百度 CarLife+ 组件 (`com.baidu.carlife.samsung`)。
2. 在手机中打开 **三星车联 → 百度 CarLife+ → 无线连接**。如果应用中显示「打开三星车联设置」，也可从该入口进入。
3. 让 DiPlay 进入无线接收模式，用本应用启动连接。如果接收端先显示「已连接，但没有 CarLife 画面」，进入上述无线连接页并等待本机引擎出帧。
4. 若仍停在提示页，通过应用的「复制日志」或「导出日志」查看本轮编码请求、确认回包和首帧记录。对外分享日志前请移除设备标识、蓝牙地址和网络信息。

已指定目标车机时，应用只连接此设备。换车或用 DiPlay 做对照时，请在「连接准备」中改选接收端，或切到「自动（不指定目标）」。蓝牙可发现默认关闭。确需在车机上搜索新手机时，可在「连接准备」中开启蓝牙可发现，再手动点「启动连接」并确认系统弹窗。

## 构建 Debug APK

需要 JDK 17 和 Android SDK Platform 34。手机安装要求 Android 12 或以上。

```bash
./gradlew :app:assembleDebug
```

生成位置为 `app/build/outputs/apk/debug/app-debug.apk`。

GitHub Actions 的 **Android Debug APK** 工作流会在 `main` 或 `samsung-upstream-*` 分支推送时构建，也可手动触发。构建成功后，在对应运行记录的 Artifacts 中下载 `CarPToCarL-Samsung-debug`。

## 上游

基于 [jjuugk/CarPToCarL 主线 `3b4b883`](https://github.com/jjuugk/CarPToCarL/tree/3b4b883)。本次合入正式版之后的 CarLife 8.9.1 歌词通道（默认关闭）、MBUX 方向盘与通话按键映射，以及间奏歌词保留。此前已同步 CarLife 3.2 协商与车机画布适配、蓝牙重新发现、iAP2 与 AirPlay 会话修复、自动唤醒优先级调整，以及用于排查 DiPlay 播放音乐掉线的绝对时间对时开关（默认关闭）。详情见 [上游变更记录](CHANGELOG.md) 和 [上游使用说明](https://github.com/jjuugk/CarPToCarL/blob/v1.3.5/README.md)。感谢上游作者以及 [CarDeck](https://github.com/shaonialife/cardeck) 项目。
