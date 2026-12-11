# AA CHECK_DEVICE 提示页与视频处理 — 2026-12-10

> 结论：3874 的投屏焦点批准与视频可用状态独立，PROJECTED 不保证显示画面；已增加 AA 源门控、测试画面与可选硬件转码。状态：固件静态核查、单元测试和 Android 模拟器验证；尚无真实手机硬件/车机验收。

## 固件证据

核查本地 3874 MMX3 的 opt_ivi 镜像，未将厂商产物复制入仓库：

- `AndroidAutoScreenManagerImpl` 建立 3 秒 `AndroidAutoVideoTimeout`；单独订阅 DSI `videoAvailable`，默认 false；PROJECTED 焦点启动计时器。
- `androidauto/screen/model/Projected.videoState()`：被遮挡→PAUSED；视频可用→ACTIVE；超时且未可用→CHECK_DEVICE；其余→SETUP。其 `videoFocus()` 独立返回 PROJECTED。
- 镜像偏移 759853184 的前端 bundle 将 CheckDevice 路由到 `check-device`；769495168 的 bundle 定义对应 `Screen:TERMINAL_MODE_CHECK_DEVICE` 和查看手机的提示文案。
- 中文翻译未逐字抽取；native `videoAvailable` 的全部置位条件未反汇编确认，因此不能宣称它必然只由首帧解码成功触发。

两份现场日志均认证成功并获得 PROJECTED。第一轮 AA 选 1080p、源仍确认 720p；第二轮实际 SPS 已是 1080p，仍持续送帧和收到 ACK。尺寸不匹配不能解释所有轮次；码流 Profile/Level 与车机运行日志仍缺失。USB EIO 是另一个待定位问题。

## 当前处理

仅 AA 路径不回放旧 GOP。源参数集完整、实际尺寸匹配协商档位、存在真实 IDR 后放行；参数集变更重新等待 IDR。完整扫描 Annex-B 的三/四字节起始码与所有 NAL，AUD/SEI 前置不影响 IDR 判断。CarPlay 默认回放和首包路径保留。

桥接区分入队、写出和 ACK，未获得焦点/等待 IDR 不报告成功。关键帧请求不再是空标记：直通源用 CarLife 已有编码器重建接口兜底，3 秒限频；尺寸恢复最多两次；转码/测试画面请求本地编码器 IDR。

转码流程：实际源 SPS/PPS→硬件 H.264 解码→SurfaceTexture/GL 缩放→协商尺寸的硬件 H.264 Baseline、零 B 帧编码→相同 AA VideoChannel。编码器选择验证硬件能力，配置失败明确记录，不自动退软件、不悄悄退回不匹配的视频。分辨率/帧率决定 Level。媒体 PTS 使用 elapsedRealtime，源重建不归零。

## 设置与实车验证顺序

设置选择 AA 后显示「视频兼容与诊断」，所有开关默认关闭，下次重连生效：

1. 先保持转码/测试画面关闭，尝试修复后的直通。
2. 仍停提示页，开「显示测试画面」后重连。车机应显示动态彩条和移动黑块，不需要 CarLife 视频源。测试画面优先于转码设置。
3. 色条能显示，关闭色条、开启「硬件转码」再重连。仍使用 CarLife 内容，但编码规格和输出尺寸由本地编码器控制。
4. 要取证时开启「保存视频诊断样本」并重连。下载/CarPToCarL 下生成 `CarPToCarL-AA-时间-source.h264` 和 `output.h264`，每路最多 8 MiB；测试模式只产生 output。样本包含实际画面。存储队列满会停止采样并记录，不能把不完整样本当源损坏。
5. 开启采样的直通会对首 IDR 做最多 2 秒本机解码探针，日志 `AA source decode probe=PASS/NO_FRAME/FAILED`；本机能解码不能证明车机兼容。源/输出 Profile、Level、coded/visible 尺寸与 NAL 诊断写入现有导出日志。

取得样本后可用 FFmpeg 实际解码：`ffmpeg -v error -i sample.h264 -f null -`；用 ffprobe 查看 profile/level/尺寸/像素格式，并检查关键帧序列。当前没有原始现场视频，因此未宣称验证了现场 CarLife 的真实编码规格。

若色条也不显示，应取得车机 `observeVideoAvailable`、`AndroidAutoVideoTimeout`、VideoRenderer/VideoSinkCallbackHandler 初始化与失败日志，核对媒体会话和显示资源。不要继续用 ACK 或手机「送帧中」作为出画证据。

## 本地验证与边界

- 单元测试覆盖混合起始码、AUD/SEI 前置、SPS 独立包、尺寸不匹配、参数集换代、B slice 检测与转码输入/输出门控差异。
- AA 真实协议回环覆盖首次参数集、IDR 请求、源重启后 P 帧拒收。
- Android instrumentation 实际启动 EGL 和 MediaCodec，生成动态色条、解码真实 IDR，并做尺寸变换后再次解码。模拟器测试允许软件 codec，仅用于验证管线；产品代码默认且只使用硬件 codec。
- 未具备已连接的真实手机和车机，厂商硬件兼容性、长时温度/功耗/延迟与实车出画未验证。
- 所有转码/测试资源跟随 AA 会话释放，输入队列限长；源拥塞后等待 IDR 并限频请求源重建。
