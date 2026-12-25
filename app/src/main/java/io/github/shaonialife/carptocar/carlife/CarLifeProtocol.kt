package io.github.shaonialife.carptocar.carlife

/**
 * CarLife 车机端（HU）协议常量与小工具。
 *
 * 协议细节来自 2026-10-23 实机验证（见 docs/carlife-hijack-findings.md）：
 * 手机端（MD）监听 7 个 TCP 端口，车机端主动连接；控制通道 8 字节头，
 * 其余通道 12 字节头；protobuf 手写编码，不引入 protobuf 运行时。
 */
internal object CarLifeProtocol {

    // ---- 端口 ----
    const val PORT_CMD = 7240
    const val PORT_VIDEO = 8240
    const val PORT_MEDIA = 9240
    const val PORT_TTS = 9241
    const val PORT_VR = 9242
    const val PORT_TOUCH = 9340
    const val PORT_DATA = 9440

    // ---- 消息 ID ----
    const val HU_PROTOCOL_VERSION = 98305
    const val MD_VERSION_MATCH = 65538
    const val HU_STATISTICS = 98343
    const val MD_INFO = 65540
    const val HU_INFO = 98307
    const val HU_AUTHEN_ACK = 98380

    /** 手机请求鉴权（0x1004B）。OPPO/ColorOS 引擎用此 id。 */
    const val MD_AUTHEN_RESULT = 65611

    /** 鉴权应答（0x1804A）。与 carbridge 的 `HU_AUTHEN_RESULT` 同一个 id。 */
    const val HU_AUTHEN_RESULT = 98378
    const val HU_VIDEO_ENC_INIT = 98311
    const val VIDEO_ENC_START = 98313

    /**
     * 帧率变更请求 / 确认（`VIDEO_ENCODER_FRAME_RATE_CHANGE`）。
     *
     * 命令号来自手机包 `com.baidu.carlife.core.CommonParams` 的常量表：
     *  - MSG_CMD_VIDEO_ENCODER_FRAME_RATE_CHANGE      = 98316
     *  - MSG_CMD_VIDEO_ENCODER_FRAME_RATE_CHANGE_DONE = 65549
     *  - MSG_CMD_VIDEO_ENCODER_PAUSE = 98314 / RESET = 98315 / START = 98313
     *
     * 载荷是 `CarlifeVideoFrameRateProto.CarlifeVideoFrameRate`（field1 = frameRate）。
     * 98311 里自带的 fps 字段引擎**只回显不生效**，真正的帧率通道是这条。
     */
    const val HU_VIDEO_FRAME_RATE = 98316
    const val MD_VIDEO_FRAME_RATE_DONE = 65549

    /** 视频编码器暂停 / 复位（保留常量，便于排查，不要用来改帧率）。 */
    const val HU_VIDEO_ENC_PAUSE = 98314
    const val HU_VIDEO_ENC_RESET = 98315

    /**
     * 帧率变更命令候选 id（98316 `VIDEO_ENCODER_FRAME_RATE_CHANGE`）。
     *
     * 注意两层判定不同（2026-12-02 反编译 8.9.5 实证）：
     * - `VideoMsgHandler.changeFrameRate`（98316 入口）只接受 **3~30**，发 60 直接丢弃；
     * - `Recorder.changeFrameRate`（内部）才是 3~60。
     * 所以车机端申请帧率的上限是 30；60 档只能靠手机车联设置的开关，不靠协议申请。
     */
    val FRAME_RATE_PROBE_IDS = intArrayOf(HU_VIDEO_FRAME_RATE)

    const val MD_VIDEO_ENC_INIT = 65544
    const val VIDEO_ENC_DONE = 65551
    const val HU_FEATURE_CONFIG = 98386
    const val MD_FEATURE_CONFIG = 65617
    const val MD_MODULE_STATUS = 65574
    const val HU_MODULE_CONTROL = 98344
    // 引擎请求/结束使用车机麦克风（AMcar 实验桥的触发点，0x10024 / 0x10023）。
    const val MD_MIC_RECOGNITION = 65572
    const val MD_MIC_END = 65571

    /**
     * 65574 里的模块号（`ModuleStatusManage` 的 7 个 `ModuleStatusModel`，字节码实证）。
     *
     * 这是判断「语音键到底有没有被引擎接住」的唯一现成信号：引擎真的起语音时会报
     * `module=4 status=1`，结束报 `=0`。我们发了 `0x68008 0x21` 之后若一直没有
     * `module=4`，说明引擎把这条硬键丢了（不是车机没按、也不是我们没发）。
     *
     * 名字来自 `ModuleStatusManage.<init>` 里逐个 new 的 `ModuleStatusModel(id, 0)`：
     * 1 电话 / 2 导航 / 3 音乐 / 4 语音 / 6 麦克风 / 8 巡航 / 9 跟车。
     */
    object Module {
        const val PHONE = 1
        const val NAVI = 2
        const val MUSIC = 3
        const val VR = 4
        const val MIC = 6
        const val CRUISE = 8
        const val CRUISE_FOLLOW = 9

        fun name(id: Int): String = when (id) {
            PHONE -> "电话"
            NAVI -> "导航"
            MUSIC -> "音乐"
            VR -> "语音"
            MIC -> "麦克风"
            CRUISE -> "巡航"
            CRUISE_FOLLOW -> "跟车"
            else -> "模块$id"
        }
    }

    /**
     * 历史上被当作「98386 特征配置确认」的消息 ID（0x10022）。
     *
     * 2026-12-18 反编译 CarLife+ 8.8.5 引擎（`CommonParams`）定谳：
     * 65570 的真实名称是 `MSG_CMD_MIC_RECORD_WAKEUP_START`（唤醒录音），**不是 98386 的
     * 线上 ACK**。引擎收到 98386 后在 `FeatureConfigManager` 内部派发本地状态
     * `MSG_CONNECT_STATUS_FEATURE_CONFIG_SUCCESS=1007` / `_FAIL=1008`，并不回发确认报文。
     * 实测「发 98386 → 0.55~0.75s 收到 65570」只是同一时间窗口里的另一条消息。
     *
     * 保留这个常量名与现有门禁语义（把它当「配置已被接受的经验信号」），因为：
     * ① 同一条 TCP 命令通道严格有序，收到它时 98386 必然已被引擎读走；
     * ② 所有等待路径都有 2s 超时逃生，不回这条消息也能照常发 98311。
     * 不要再把它当官方 ACK 写新逻辑。
     */
    const val MD_FEATURE_CONFIG_DONE = 65570

    /**
     * 引擎要求「内容加密」握手（65642 / 0x1006A，RSA/AES 密钥交换的第一步）。
     *
     * **它是 98386 里 `CONTENT_ENCRYPTION=1` 的直接后果**（2026-11-11 18:48~18:53 四轮实证：
     * 每轮都是「发 98386（带该项）→ 同一毫秒收到 65642」，而不带该项的 2026-10-26 日志里
     * 一次都没出现）。我们没有任何密钥协商实现，收到之后引擎约 20 秒（实测 18.07s 起算于
     * 98311、20.1s 起算于建链）就把四条通道全部拆掉并重启会话——
     * 表现正是「CarLife 一直在重启」，同时媒体音频一个字节都不推（只有我们补的静音帧）。
     * 所以默认**不再下发** `CONTENT_ENCRYPTION`，这行日志留着当判据。
     */
    const val MD_ENCRYPT_SETUP = 65642

    /**
     * 手机端主动推送的媒体信息（歌名/歌手/专辑/封面/时长）。
     *
     * 命令号来自 `com.baidu.carlife.core.CommonParams.MSG_CMD_MEDIA_INFO = 0x00010035`，
     * 载荷是 `CarlifeMediaInfoListProto.CarlifeMediaInfoList`（见车机端参考实现
     * CTranRecvPackageProcess.cpp 的 0x10035 分支）。方向 MD→HU：手机 CarLife 内置
     * 播放器开始播放音乐时，由 `sendMusicInfoToVehicle` 主动推给车机。
     */
    const val MD_MEDIA_INFO = 65589

    /** 手机端媒体进度条（`MSG_CMD_MEDIA_PROGRESS_BAR = 0x00010036`，载荷 u32 progressBar）。 */
    const val MD_MEDIA_PROGRESS = 65590

    /**
     * 手机端导航诱导信息（`MSG_CMD_NAVI_NEXT_TURN = 0x00010030`），MD→HU 控制通道。
     *
     * 载荷是 `CarlifeNaviNextTurnInfoProto.CarlifeNaviNextTurnInfo` 裸消息，
     * 字段号与转向码表见 [CarLifeNaviGuide]；车机端参考实现是反编译目录里的
     * `b8/g.smali`（过滤 0x10030 → 组装高德广播）与 `w9/d.smali`（命令号→解析器注册）。
     */
    const val MD_NAVI_NEXT_TURN = 65584

    /**
     * 手机自发的状态广播，都是 0 字节、无需回应。
     *
     * 65563(0x1001B)/65560(0x10018) 在版本匹配前后就会到，属于引擎的常规状态上报。
     * 留着不打日志，避免每次握手都刷三行「未处理」，把真正有用的行挤掉。
     */
    val MD_IGNORED_IDS = intArrayOf(65560, 65563)

    // ---- 触控（9340 / Touch 通道，**控制帧格式** 8B 头）----
    //
    // 消息 ID 以 **HU 端官方 SDK** 为准（.tools/carlife-ref 的
    // CarLife-Android-Vehicle/src/com/baidu/carlifevehicle/CommonParams.java）：
    //
    //   0x68001 MSG_TOUCH_ACTION        复合动作（CarlifeTouchAction{action,x,y,…}）
    //   0x68002 MSG_TOUCH_ACTION_DOWN   单点（CarlifeTouchSinglePoint{x,y}）
    //   0x68003 MSG_TOUCH_ACTION_UP     单点
    //   0x68004 MSG_TOUCH_ACTION_MOVE   单点
    //   0x68005 SINGLE_CLICK · 0x68006 DOUBLE_CLICK · 0x68007 LONG_PRESS
    //   0x68008 CAR_HARD_KEY_CODE · 0x6800A ACTION_BEGIN · 0x6800D 复合（MD 端）
    //
    // **踩过的坑（2026-10-25）**：这里曾按「0x68001 DOWN / 0x68002 MOVE / 0x68003 UP」
    // 连号推断，结果整条手势全错位——`0x68002` 其实是 UP、`0x68003` 才是 UP 的邻居
    // 0x68003 同样是 UP（MOVE 在 0x68004）。于是车机端每次拖动变成：
    //   0x68001（复合动作，action 缺省=按下）→ 0x68002（=抬起！）→ …
    // 手指刚动第一下引擎就收到「抬起」，手势立刻结束，只剩原地一次点击。
    // 表现正是「能点、点得准，但拖不动、列表不跟手」。坐标映射一直是对的，别再去调缩放。
    const val TOUCH_ACTION = 425985 // 0x68001 复合动作：负载带原始动作码，双指手势走这里
    const val TOUCH_DOWN = 425986 // 0x68002
    const val TOUCH_UP = 425987 // 0x68003
    const val TOUCH_MOVE = 425988 // 0x68004

    /**
     * [TOUCH_ACTION] 负载里的动作码——就是 Android `MotionEvent` 的动作码，
     * 指针索引放在高字节（`action or (index shl 8)`），与官方 HU SDK
     * 「新触摸方式」`sendAction(event.getX(), event.getY(), event.getAction())` 一致。
     *
     * 为什么双指必须走这条路：单点消息（0x68002/3/4）的负载是
     * `CarlifeTouchSinglePoint{x,y}`，**没有指针概念**，第二根手指无从表达——
     * 旧实现直接把 slot 1 丢掉，双指缩放自然按不出来。
     */
    object TouchAction {
        const val DOWN = 0
        const val UP = 1
        const val MOVE = 2
        const val POINTER_DOWN = 5
        const val POINTER_UP = 6
        const val POINTER_INDEX_SHIFT = 8

        /** 给动作码带上指针索引（槽 0 → 手指 0，槽 1 → 手指 1）。 */
        fun withPointer(
            base: Int,
            pointerIndex: Int,
        ): Int = base or (pointerIndex shl POINTER_INDEX_SHIFT)
    }

    // ---- 车机 GPS（0x18010，HU → MD）----
    //
    // 命令号与载荷来自官方车机端 SDK：
    //   `CommonParams.MSG_CMD_CAR_GPS = 0x00018010`
    //   `CTranRecvPackageProcess::sendCmdCarGPS` → `CarlifeCarGps` protobuf
    //   `CarLife-Vehicle-Lib/LibSource/protobuf/proto/CarlifeCarGpsProto.proto`
    //
    // 方向是**车机 → 手机**：车把自己的定位喂给 CarLife+，手机端地图在
    // 「车机定位优先」时直接用它。这正是我们要的通道——车机 GPS 比车内手机强。
    //
    // **25 个字段里前 24 个是 required**：少一个 protobuf 解析就整条丢弃，所以
    // 未知项必须显式补 0，不能省略（[carGps] 已按 proto 顺序全量写出）。
    const val HU_PAUSE_MEDIA = 98318 // 0x0001800E MSG_CMD_PAUSE_MEDIA（兼容旧版 MD 控制指令）
    const val HU_CAR_GPS = 98320 // 0x00018010

    /**
     * 互联昼夜/主题切换（HU → MD，控制通道）：`0x00018078` = 98424。
     *
     * 字节码铁证（CarLife+ 车机端 8.8.x 反编译 `La9/r4;->b(I)V`）：
     * ```
     * CarLifeMessage.obtain(channel=1, serviceType=0x18078, length=0)
     *   .h(CarlifeThemeChangeProto.CarlifeThemeChange.newBuilder()
     *        .setThemeModes(mode).build())
     *   → Lh5/a;->v() 发往手机引擎
     * ```
     * 载荷是 protobuf `CarlifeThemeChange{ themeModes = 1 }`（field 1, varint），
     * 取值来自 `La9/s4`：MODE_DAY=0 / MODE_NIGHT=1。
     *
     * 这是把日夜状态**送进手机 CarLife+ 引擎**的唯一正确出口：引擎在自己的进程里
     * 决定地图/UI 配色。此前误用 `AUTONAVI_STANDARD_BROADCAST_SEND` 全局广播
     * （KEY_TYPE=0x2740）只是车机 App 收的高德广播，手机引擎根本不认。
     */
    const val HU_THEME_CHANGE = 98424 // 0x00018078 MSG_CMD_THEME_CHANGE

    // ---- 车机硬键（0x68008，HU → MD，控制通道）----
    //
    // `CommonParams.MSG_TOUCH_CAR_HARD_KEY_CODE = 0x00068008`，
    // 载荷 `CarlifeCarHardKeyCode{ keycode = 1 }`。
    // CarLife+ 8.8.5 `CarlifeConnectInitUtils` 实际处理的媒体/语音硬键：
    //   `KEYCODE_SEEK_SUB = 0x0F`（上一曲）· `KEYCODE_SEEK_ADD = 0x10`（下一曲）
    //   `KEYCODE_MEDIA_START = 0x1F`（开始播放，幂等）· `KEYCODE_MEDIA_STOP = 0x20`（暂停播放，幂等）
    //   `KEYCODE_VR_START = 0x21`（起语音识别）· `KEYCODE_VR_STOP = 0x22`（停语音识别）
    const val TOUCH_CAR_HARD_KEY_CODE = 425992 // 0x00068008

    /**
     * 车机硬键 keycode —— 与官方《接入详细指南》表 10.6-1（印刷页 130~134）逐项对齐。
     *
     * 该表定义 0x01~0x31 共 49 个键，其中 7 个标「已废弃」（0x04/08/0A/0C/0D/11/12），
     * 有效 42 个。本项目已实现 10 个（媒体/语音/旋钮/返回），本次把其余 32 个按官方
     * 名称补齐常量；**只补定义，不接路由**——是否下发由车机实际有哪些物理键决定，
     * 避免像 1.2.42 那样把切歌塞进硬键通道导致方向盘方控整体失灵（见 MediaKeyRoute）。
     *
     * 注意 0x06/0x07：PDF 名义是 Selector_Next/Previous（切换焦点），但 CarLife+ 8.8.5
     * 反编译证实引擎实际把它当旋钮顺/逆时针（内部键 300/301）。保留实证命名。
     */
    object HardKey {
        // ---- 系统/界面跳转（场景：车机）----
        /** PDF KEYCODE_Home：相当于点击手机 Home 键。 */
        const val HOME = 0x01

        /** PDF KEYCODE_Phone_Call：用 CarLife 应用拨打/接听电话（车机、方向盘）。 */
        const val PHONE_CALL = 0x02

        /** PDF KEYCODE_Phone_End：用 CarLife 应用挂断电话（车机、方向盘）。 */
        const val PHONE_END = 0x03

        // 0x04 KEYCODE_Phone_End_Mute（挂断并静音多媒体）—— PDF 标注「已废弃」
        /** PDF KEYCODE_HFP：切换免提电话与移动设备电话（车机）。 */
        const val HFP = 0x05

        /** PDF KEYCODE_Media：切到多媒体界面（车机）。 */
        const val MEDIA = 0x09

        // 0x0A KEYCODE_Radio —— PDF 标注「已废弃」
        /** PDF KEYCODE_Navi：切到导航界面（车机）。 */
        const val NAVI = 0x0B

        // 0x0C KEYCODE_SRC / 0x0D KEYCODE_Mode —— PDF 标注「已废弃」

        /** PDF KEYCODE_Back：返回到 CarLife 应用上一个界面（车机）。已实现。 */
        const val KNOB_BACK = 0x0E

        /** 上一曲（PDF KEYCODE_Seek_Sub）。已实现。 */
        const val SEEK_SUB = 0x0F

        /** 下一曲（PDF KEYCODE_Seek_Add）。已实现。 */
        const val SEEK_ADD = 0x10

        // 0x11 KEYCODE_Volume_Sub / 0x12 KEYCODE_Volume_Add —— PDF 标注「已废弃」

        /** PDF KEYCODE_Mute：电话过程中静音（车机，用于 mute 电话）。 */
        const val MUTE = 0x13

        /** PDF KEYCODE_OK：选择焦点后按下确认（车机）。已实现（旋钮按下 = KNOB_OK）。 */
        const val OK = 0x14

        /** 旋钮按下确认（= [OK] / PDF KEYCODE_OK）。已实现。 */
        const val KNOB_OK = 0x14

        // ---- 焦点移动（场景：旋钮；PDF 10.6.1.2.1 地图拖动模式）----
        // 这批正是 2026-11-28 撤销的「旋钮焦点模式」所用键（备份分支 backup/knob-focus-1.2.90）。
        // 只补定义供对照，不要盲目重接——当时未跑通。
        /** PDF KEYCODE_Move_Left：焦点区域左移（旋钮）。 */
        const val MOVE_LEFT = 0x15

        /** PDF KEYCODE_Move_Right：焦点区域右移（旋钮）。 */
        const val MOVE_RIGHT = 0x16

        /** PDF KEYCODE_Move_Up：焦点区域上移（旋钮）。 */
        const val MOVE_UP = 0x17

        /** PDF KEYCODE_Move_Down：焦点区域下移（旋钮）。 */
        const val MOVE_DOWN = 0x18

        /** PDF KEYCODE_Move_Up_Left：左上移动（旋钮，仅地图底图界面）。 */
        const val MOVE_UP_LEFT = 0x19

        /** PDF KEYCODE_Move_Up_Right：右上移动（旋钮，仅地图底图界面）。 */
        const val MOVE_UP_RIGHT = 0x1A

        /** PDF KEYCODE_Move_Down_Left：左下移动（旋钮，仅地图底图界面）。 */
        const val MOVE_DOWN_LEFT = 0x1B

        /** PDF KEYCODE_Move_Down_Right：右下移动（旋钮，仅地图底图界面）。 */
        const val MOVE_DOWN_RIGHT = 0x1C

        /** PDF KEYCODE_TEL：切到电话界面（车机）。 */
        const val TEL = 0x1D

        /** PDF KEYCODE_MAIN：切到主界面/第一页（车机）。 */
        const val MAIN = 0x1E

        /** 开始/恢复音乐播放（PDF KEYCODE_Media_Start，幂等，对应 `startMusic(false)`）。已实现。 */
        const val MEDIA_START = 0x1F

        /** 暂停音乐播放（PDF KEYCODE_Media_Stop，幂等，对应 `pauseMusic(false)`）。已实现。 */
        const val MEDIA_STOP = 0x20

        /** 起语音识别（PDF KEYCODE_VR_Start，车机/方向盘可长按）。已实现。 */
        const val VR_START = 0x21

        /** 停语音识别（PDF KEYCODE_VR_Stop）。已实现。 */
        const val VR_STOP = 0x22

        // ---- 电话数字键盘（场景：车机，拨打电话时输入）----
        const val NUMBER_0 = 0x23
        const val NUMBER_1 = 0x24
        const val NUMBER_2 = 0x25
        const val NUMBER_3 = 0x26
        const val NUMBER_4 = 0x27
        const val NUMBER_5 = 0x28
        const val NUMBER_6 = 0x29
        const val NUMBER_7 = 0x2A
        const val NUMBER_8 = 0x2B
        const val NUMBER_9 = 0x2C
        /** 字符键 `*`（PDF KEYCODE_NUMBER_10）。 */
        const val NUMBER_STAR = 0x2D
        /** 字符键 `#`（PDF KEYCODE_NUMBER_11）。 */
        const val NUMBER_POUND = 0x2E
        /** 删除拨号输入框的一个字符（PDF KEYCODE_NUMBER_DEL）。 */
        const val NUMBER_DEL = 0x2F
        /** 清除拨号输入框的所有字符（PDF KEYCODE_NUMBER_CLEAR）。 */
        const val NUMBER_CLEAR = 0x30
        /** `+` 键（PDF KEYCODE_NUMBER_PLUS，长按 `*` 时发送；V1.0.5 新增）。 */
        const val NUMBER_PLUS = 0x31

        // ---- 旋钮/面板键（反编译 CarLife+ 8.8.5 实证）----
        //
        // CarlifeTouchManager.onHardKeyCodeEvent 的 switch：
        //   6  → onKeyKnobClockwise()      → sendKeyDownUpSync(300)
        //   7  → onKeyKnobAntiClockwise()  → sendKeyDownUpSync(301)
        //   20 → onKeyOkEvent()            （旋钮按下确认）
        //   14 → onKeyBackEvent()          （返回）
        // 前两者有 `MultiScreenManager.isRemoteAlive()` 前置门，是否随普通连接置位待实车验证
        // （见 input/KnobHardKeyOption 的 KDoc）。
        /** 旋钮顺时针一格（PDF KEYCODE_Selector_Next；CarLife 内部键 300）。已实现。 */
        const val KNOB_CLOCKWISE = 0x06

        /** 旋钮逆时针一格（PDF KEYCODE_Selector_Previous；CarLife 内部键 301）。已实现。 */
        const val KNOB_ANTI_CLOCKWISE = 0x07

    }

    // ---- 车机语音控制（0x10066，HU → MD，控制通道）----
    //
    // `CommonParams.MSG_CMD_HU_VOICE_CONTROL = 0x00010066`（1.2.78 起替代 0x68008 唤小度）。
    //
    // 为什么换：`0x68008 KEYCODE_VR_START(0x21)` 在 CarLife+ 8.8.5 上**是死的**——
    // 2026-11-21 实车日志 20:36:45 发出去，引擎 8.5 秒零反应；同一份日志里 11-20 那次
    // 更长，发完按了 25 分钟都没等到 `语音=1`。硬键通路的媒体键（0x10/0x0F）也是
    // 「写出成功、没有回执」（2026-11-16），说明这条通道整体不被引擎处理。
    //
    // 载荷是 `CarlifeVoiceControlRequestProto.CarlifeVoiceControlRequest`（dex 实证两字段）：
    //   1 command int32（required）
    //   2 opt     int32（required）
    // 手机包里没有可对照的发送方（VM 引擎不回显 HU 指令），所以 command/opt 的具体取值
    // **只能靠实车试**：[VoiceControl.START_COMMAND] / [VoiceControl.START_OPT] 就是
    // 首次尝试的那组值，改这两个常量即可换组合，不必动发送代码。
    const val HU_VOICE_CONTROL = 65638 // 0x00010066

    object VoiceControl {
        /** 首次尝试：command=1（唤醒）。 */
        const val START_COMMAND = 1

        /** 首次尝试：opt=2（取自 HU 侧常用组合；无效时优先改这里）。 */
        const val START_OPT = 2
    }

    /** 车机语音控制：`CarlifeVoiceControlRequest{ command = 1, opt = 2 }`（两个字段都是 required）。 */
    fun voiceControlRequest(
        command: Int,
        opt: Int,
    ): ByteArray = pbVarint(1, command) + pbVarint(2, opt)

    const val HEARTBEAT = 131074

    /** CONNECT_TYPE：5 = Wi-Fi 局域网 */
    const val CONNECT_TYPE_WIFI = 5

    // ---- 音频（9240 媒体 / 9241 TTS）----
    //
    // 音频通道是**裸字节流**，每包 = 12B 包头 + 负载：
    //   [0..3] 负载长度 BE | [4..7] 时间戳 ms BE | [8..11] 包类型 BE
    // 手机端 `CommonParams` / `PCMMediaManager` 与官方 Vehicle Lib 一致：
    //   INIT = 0x30001、STOP = 0x30002、PAUSE = 0x30003、RESUME_PLAY = 0x30004、NORMAL = 0x30006。
    const val AUDIO_HEAD_LEN = 12
    const val MUSIC_PKG_INIT = 0x30001
    const val MUSIC_PKG_STOP = 0x30002
    const val MUSIC_PKG_PAUSE = 0x30003
    const val MUSIC_PKG_RESUME = 0x30004
    const val MUSIC_PKG_NORMAL = 0x30006

    // ---- TTS（9241 端口）：导航播报 / 语音提示 ----
    //
    // 与媒体通道完全独立：
    //   0x40001 → 格式宣告（CarlifeMusicInit 同构）
    //   0x40002 → 停止（CarLife Vehicle Lib MSG_TTS_STOP，长度 0）
    //   0x40003 → 裸 PCM（导航播报数据）
    const val TTS_PKG_INIT = 0x40001
    const val TTS_PKG_STOP = 0x40002
    const val TTS_PKG_NORMAL = 0x40003

    /** TTS 未宣告格式时的兜底采样率（导航播报常见 16k 单声道，AudioSender 会重采样到 48k）。 */
    const val TTS_DEFAULT_RATE = 16_000

    // ---- 帧格式 ----

    /** 控制通道（Channel 1）：[u16 len][u16 reserved][u32 service_type] */
    fun packCommand(serviceType: Int, payload: ByteArray): ByteArray {
        val out = ByteArray(8 + payload.size)
        writeU16(out, 0, payload.size)
        writeU16(out, 2, 0)
        writeU32(out, 4, serviceType)
        System.arraycopy(payload, 0, out, 8, payload.size)
        return out
    }

    /** 数据通道（非 Channel 1）：[u32 len][u32 seq][u32 service_type] */
    fun packStream(seq: Int, serviceType: Int, payload: ByteArray): ByteArray {
        val out = ByteArray(12 + payload.size)
        writeU32(out, 0, payload.size)
        writeU32(out, 4, seq)
        writeU32(out, 8, serviceType)
        System.arraycopy(payload, 0, out, 12, payload.size)
        return out
    }

    // ---- protobuf 手写编码 ----

    fun pbVarint(field: Int, value: Int): ByteArray = tagBytes(field, 0) + varintBytes(value.toLong())

    fun pbString(field: Int, value: String): ByteArray = pbBytes(field, value.toByteArray(Charsets.UTF_8))

    fun pbBytes(field: Int, value: ByteArray): ByteArray = tagBytes(field, 2) + varintBytes(value.size.toLong()) + value

    /**
     * protobuf 的 tag 本身也是 varint：字段号 ≥ 16 时（tag ≥ 0x80）必须写两个字节。
     *
     * 踩过的坑（2026-11-04）：这里原本是 `byteArrayOf(((field shl 3) or wire).toByte())`，
     * 字段 16 会写成单字节 `0x80`——对端读到的 tag 低 7 位是 0、且没有结束位，于是继续
     * 读下一个字节当高位，整条消息从第 16 个字段起全部错位（车机 GPS 的 pdop 之后全丢）。
     * 之前的消息字段号都 ≤ 15，所以这个 bug 一直没暴露。
     */
    private fun tagBytes(
        field: Int,
        wire: Int,
    ): ByteArray = varintBytes((field.toLong() shl 3) or wire.toLong())

    private fun varintBytes(input: Long): ByteArray {
        var value = input
        val out = ArrayList<Byte>(8)
        while (true) {
            val low = (value and 0x7F).toInt()
            value = value ushr 7
            if (value == 0L) {
                out.add(low.toByte())
                return out.toByteArray()
            }
            out.add((low or 0x80).toByte())
        }
    }

    // ---- 载荷构造 ----

    /** CarLife+ 车机端 `La9/s4` 主题枚举取值（0=日间 / 1=夜间）。 */
    const val MODE_DAY = 0
    const val MODE_NIGHT = 1

    /**
     * 昼夜/主题切换载荷：`CarlifeThemeChange{ themeModes = mode }`（field 1 varint）。
     * [mode] 取 [MODE_DAY]/[MODE_NIGHT]，与车机端 `La9/s4` 枚举一致（0=日间, 1=夜间）。
     */
    fun themeChange(mode: Int): ByteArray = pbVarint(1, mode)

    /**
     * 协议版本 **3.2**（2026-12-02 起），不是 4.0。
     *
     * bytecode 实证（com.baidu.carlife 8.9.5 `CarlifeProtocolVersionInfoManager.updateVehicleVersion`）：
     * ```
     * major == 4        → setVehicleSDK(true) + setNewVehicleVersion(true)
     * major == 3 && minor == 2 → setNewVehicleVersion(true)   ← 只置这个，不碰 VehicleSDK
     * 其它              → 什么都不置
     * ```
     * 两个标志作用不同：
     * - `NewVehicleVersion=true` → 手机端 `MediaFormatUtils` 会**自己**算出
     *   `res_accuracy=true` 并上报车联宿主（高精度分辨率直通），`CarlifeScreenUtil`
     *   走「新车机」宽屏适配分支。注意 `res_accuracy` **不是车机端协议字段**，
     *   车机端不发送它，只能通过版本 3.2 + 98386 的 DISABLE_RESOLUTION_OPTION=1
     *   间接满足手机端的两个前置判据；
     * - `VehicleSDK=true` → 强制 RSA/AES SDK 鉴权、永不下发 65611，会话静默挂死。
     *
     * 所以发 3.2 正是用户要的平衡点：**拿到 3.2 的分辨率解锁，又不触发 4.0 的强制鉴权**，
     * `CONTENT_ENCRYPTION=0` 明文路径照走、零额外耗电。手机支持列表含 3.2，match=1。
     *
     * 历史：原报 3.0（major=3,minor=0），两个标志都不置，res_accuracy 恒 false。
     * 旧注释把 "(3,2) 会走加密鉴权" 写错了——那只是 NewVehicleVersion，不是 VehicleSDK。
     *
     * 协议版本候选阶梯（2026-12-02）：3.2 → 3.0 → 2.0 → 1.0。
     * 首选 3.2，若某台手机引擎对 3.2 不回 MD_VERSION_MATCH，逐级降级到兼容档。
     * 全程 `CONTENT_ENCRYPTION=0` 明文，不引入任何 RSA/AES 开销。
     */
    val PROTOCOL_VERSION_LADDER =
        arrayOf(
            3 to 2,
            3 to 0,
            2 to 0,
            1 to 0,
        )

    /**
     * OPPO 引擎（`com.baidu.carlife.oppo`，由 `com.oplus.ocar` 拉起）的协议版本阶梯：
     * **4.0 → 3.2 → 3.0 → 2.0 → 1.0**。
     *
     * 2026-11-09 在 OPPO 真机上把主版本钉成 4.0 后引擎才按协商档位建编码器；
     * 4.0 若不回 MD_VERSION_MATCH 会等满 1.2 秒后自动降 3.2，最坏只是每轮多 1.2 秒。
     * 仅对 OPPO 生效：官方荣耀引擎按 bytecode 3.2 是平衡点，4.0 会触发强制鉴权。
     */
    val PROTOCOL_VERSION_LADDER_OPPO =
        arrayOf(
            4 to 0,
            3 to 2,
            3 to 0,
            2 to 0,
            1 to 0,
        )

    /** 按是否 OPPO 设备选择版本阶梯；非 OPPO 返回官方 3.2 起阶梯。 */
    fun protocolVersionLadder(oppoMode: Boolean): Array<Pair<Int, Int>> =
        if (oppoMode) PROTOCOL_VERSION_LADDER_OPPO else PROTOCOL_VERSION_LADDER

    fun protocolVersion(): ByteArray = protocolVersion(3, 2)

    /** 按 OPPO 模式选择首档协议版本（OPPO 4.0 / 官方 3.2）。 */
    fun protocolVersion(oppoMode: Boolean): ByteArray =
        if (oppoMode) protocolVersion(4, 0) else protocolVersion(3, 2)

    /** 指定 (major, minor) 的版本协商载荷 `CarlifeProtocolVersion{1:major, 2:minor}`。 */
    fun protocolVersion(
        major: Int,
        minor: Int,
    ): ByteArray = pbVarint(1, major) + pbVarint(2, minor)

    fun statisticsInfo(oppoMode: Boolean = false): ByteArray =
        pbString(1, "12345678") + // cuid
            pbString(2, "4.0.0") + // versionName
            pbVarint(3, 16) + // versionCode
            pbString(4, "20029999") + // channel
            // OPPO 引擎（carbridge 同款）要求补 5/6/7 为 0，否则统计包被视为不完整上报。
            if (oppoMode) pbVarint(5, 0) + pbVarint(6, 0) + pbVarint(7, 0) else ByteArray(0)

    /**
     * 车机设备信息（98307 HU_INFO）。字段号必须与官方车机版 `CarlifeDeviceInfoProto` 一致：
     * 1 os, 2 board, 3 bootloader, 4 brand, 5 cpuAbi, 6 cpuAbi2, 7 device, 8 display,
     * 13 manufacturer, 14 model, 19 release, 20 sdk, 21 sdkInt, 23 btaddress。
     *
     * 早期按猜测把字符串写进 sdkInt 等整型位，对端 protobuf 解析抛异常后静默断链。
     * 2026-12-02 补齐 13/14/19/20/21/23：手机端 `CarlifeDeviceInfoManager` 会读这些字段
     * 做品牌适配与认证信息记录，缺字段时走默认分支，可能影响 OPPO/vivo/小米/荣耀宿主适配。
     * 只补官方 proto 明确定义的字段——字段 24 未查到 wire type，不臆造（写错类型会整包解析失败）。
     */
    fun deviceInfo(
        display: String = "1280x720",
        oppoMode: Boolean = false,
    ): ByteArray =
        pbString(1, "Android") +
            pbString(2, if (oppoMode) "universal" else "msm8998") +
            pbString(3, "unknown") +
            pbString(4, "baidu") +
            pbString(5, "arm64-v8a") +
            pbString(6, "arm64-v8a") +
            pbString(7, "CarLifeVehicle") +
            pbString(8, display) +
            // 13 manufacturer / 14 model：品牌适配（手机端按 manufacturer 走厂商分支）
            pbString(13, "baidu") +
            pbString(14, "CarLifeVehicle") +
            // 19 release / 20 sdk / 21 sdkInt：Android 版本画像
            pbString(19, "12") +
            pbString(20, "31") +
            pbVarint(21, 31) +
            // 23 btaddress：认证记录用，空串即可
            pbString(23, "")

    /**
     * 每多少个 P 帧插一个 I 帧。
     *
     * 原值 300 = 20fps 下 **15 秒才一个 I 帧**：车机端一旦丢包/花屏要熬 15 秒才自愈，
     * 且 I 帧稀少意味着长时间没有完整画面重建。改成 20（=1 秒）后：
     *  - 车机端花屏 1 秒内自愈；
     *  - 每秒都有完整帧，平均码率随之上升（I 帧远大于 P 帧），1080p 下的块效应明显减轻。
     */
    const val I_FRAME_INTERVAL_DEFAULT = 20

    /**
     * OPPO `carlife.oppo` 8.6.8 引擎不读 `I_FRAME_INTERVAL`（5 个 dex 中零引用），
     * 这里沿用与 carbridge 对齐时的 300；仅 OPPO 模式下使用。
     */
    const val I_FRAME_INTERVAL_OPPO = 300

    /**
     * 特征配置：CONNECT_TYPE + I 帧间隔 + 分辨率直通 + 内容加密 + 歌词支持。
     *
     * 2026-10-25 逆向 `FeatureConfigManager.excute()`（手机引擎）实证两条关键开关：
     *  - `DISABLE_RESOLUTION_OPTION = 1` → `Recorder.useVehicleResolution = true`：
     *    引擎不再按宽度把 98311 上报的车机分辨率分档（1412 会被压成 1280×720），
     *    而是直接用 `mVehiclWidth × mVehiclHigh`（即 98311 的真实宽高）编码，
     *    **21:9 车机不再被横向拉伸**。
     *  - `MEDIA_LYRIC_SUPPORT = 1` → 引擎 dispatch `carlife_other_media_lyric_support`，
     *    开启歌词支持。
     *
     * 2026-11-08 曾补 `CONTENT_ENCRYPTION = 1`（参考 OcarPlay 的同一份清单）。**2026-11-11 撤回**：
     * 带上它以后引擎立刻发 65642（见 [MD_ENCRYPT_SETUP]）要 RSA/AES 密钥，我们不应答 →
     * 约 20 秒后整条会话被引擎拆掉、CarLife+ 重启，且媒体音频再也不推 PCM。
     * 同一台荣耀机 2026-10-26（不带该项）连续放音 6 分钟，媒体音频格式、PCM 都正常，
     * 所以这是一条可 A/B 的单变量：默认关，需要时再显式打开。
     */
    fun featureConfig(
        connectType: Int = CONNECT_TYPE_WIFI,
        iFrameInterval: Int = I_FRAME_INTERVAL_DEFAULT,
        useVehicleResolution: Boolean = true,
        mediaLyricSupport: Boolean = true,
        contentEncryption: Boolean = false,
        oppoMode: Boolean = false,
        /**
         * 引擎媒体 PCM 采样率宣告（`MEDIA_SAMPLE_RATE`）。
         *
         * 反编译 carlife.apk 证实：`AudioUtil.isSampleRate48K()` = `mSampleRateSupported == 1`，
         * 而 `mSampleRateSupported` 由 featureConfig 里 `key=="MEDIA_SAMPLE_RATE"` 的 value 设置。
         * `1` → 引擎输出 48k，其它值 → 44.1k；**只在引擎 `is48k` 偏好尚未写过时生效**（默认值）。
         * null = 不下发这一项（保持旧行为，让引擎/车机自行决定）。
         */
        mediaSampleRate: Int? = null,
    ): ByteArray {
        val items = ArrayList<ByteArray>()
        // OPPO 引擎按 USB_MTU 判断链路形态；缺失时会停在「未知连接」分支不推进鉴权。
        if (oppoMode) items += pbString(1, "USB_MTU") + pbVarint(2, 16384)
        items += pbString(1, "I_FRAME_INTERVAL") + pbVarint(2, if (oppoMode) I_FRAME_INTERVAL_OPPO else iFrameInterval)
        items += pbString(1, "CONNECT_TYPE") + pbVarint(2, connectType)
        items += pbString(1, "DISABLE_RESOLUTION_OPTION") + pbVarint(2, if (useVehicleResolution) 1 else 0)
        items += pbString(1, "CONTENT_ENCRYPTION") + pbVarint(2, if (contentEncryption) 1 else 0)
        // OPPO 引擎不认 MEDIA_LYRIC_SUPPORT，统一显式写 0。
        items += pbString(1, "MEDIA_LYRIC_SUPPORT") + pbVarint(2, if (!oppoMode && mediaLyricSupport) 1 else 0)
        if (mediaSampleRate != null) {
            items += pbString(1, "MEDIA_SAMPLE_RATE") + pbVarint(2, mediaSampleRate)
        }
        var list = ByteArray(0)
        for (item in items) list += pbBytes(2, item)
        val cnt = items.size
        // OPPO：车机标识用官方车机版名字 CarLife_PC，且不发 field 3（carbridge 实证）。
        // 非 OPPO：保持官方 CarPToCarL 报文逐字节不变。
        return if (oppoMode) {
            pbVarint(1, cnt) + list + pbString(4, "CarLife_PC") + pbString(5, "00:11:22:33:44:55")
        } else {
            pbVarint(1, cnt) + list + pbVarint(3, 0) + pbString(4, "CarPToCarL") + pbString(5, "00:11:22:33:44:55")
        }
    }

    /**
     * 车机 → 手机的编码参数申请（98311）。
     *
     * 8.8.5 的 `CarlifeVideoEncoderInfo` 比旧版 proto 多 6 个字段（逆向 `writeTo` 实证）：
     * ```
     * 1 width  int32 | 2 height int32 | 3 frameRate int32
     * 4 saveAreaWidth int32 | 5 saveAreaHeight int32 | 6 saveAreaX int32 | 7 saveAreaY int32
     * 8 drawUIOutsideSafeArea bool | 9 needAdapterScreen bool
     * ```
     * 这些不是装饰：`MediaFormatUtils.setVendorEncoderParams` 会把它们打包进
     * `dispatcherAction("carlife_encode_format", map)` 交给**厂商适配层（荣耀 mix 模块）**，
     * 由厂商层决定最终 `MediaFormat` 的 width/height（返回非 null 时覆盖引擎自己算的值）。
     * 所以只发 width/height 时，厂商层拿不到「车机真实画布 / 安全区 / 是否需适配」，
     * 会按自己的规则回 1280×720 → 21:9 车机被横向拉伸（2026-10-25 实测）。
     *
     * @param needAdapterScreen 车机画面比例与编码比例不一致时请引擎做适配（等比，不拉伸）
     * @param saveArea 车机安全区 [宽, 高, x, y]；null 表示不声明
     */
    fun videoEncoderInfo(
        width: Int,
        height: Int,
        fps: Int,
        needAdapterScreen: Boolean = false,
        saveArea: IntArray? = null,
        drawUIOutsideSafeArea: Boolean = false,
    ): ByteArray {
        var out = pbVarint(1, width) + pbVarint(2, height) + pbVarint(3, fps)
        if (saveArea != null && saveArea.size == 4) {
            out += pbVarint(4, saveArea[0]) +
                pbVarint(5, saveArea[1]) +
                pbVarint(6, saveArea[2]) +
                pbVarint(7, saveArea[3])
        }
        if (drawUIOutsideSafeArea) out += pbVarint(8, 1)
        if (needAdapterScreen) out += pbVarint(9, 1)
        return out
    }

    /** `CarlifeVideoFrameRate{frameRate = 1}`。 */
    fun videoFrameRate(fps: Int): ByteArray = pbVarint(1, fps)

    /** 模块状态列表回复：把每个模块状态置 1（开启）。 */
    fun moduleControl(moduleIds: List<Int>): ByteArray {
        var out = pbVarint(1, moduleIds.size)
        for (id in moduleIds) {
            out += pbBytes(2, pbVarint(1, id) + pbVarint(2, 1))
        }
        return out
    }

    /**
     * 从 65574 模块状态里挑出要回 98344 置 1 的模块。
     *
     * module 4（语音）/ 6（麦克风）上报 **0 是有意义的当前状态**——「引擎此刻没有
     * 语音会话」「麦克风走手机侧」，不是「请求开启」。旧代码把全部模块（含这两个的
     * 0）无条件回置 1：我们发了 `0x68008 0x21`，引擎报 VR=0，我们立刻回一条把它
     * 置 1，等于压着引擎的语音态不放。这是「硬键已送达但语音模块始终=0」的一个
     * 可操作解释。
     *
     * 对齐 AuDiCar `CarLifeVoiceProtocol.modulesToEnable()`（1.0.47）的这一条：
     * 语音桥启用时 module 4/6 的 0 排除。本次只搬这一处，**其余模块的 0 照旧回置 1**，
     * 不改 main 既有行为；1 的模块原本也在回包里，这里保持原样。
     *
     * 注意不要把规则扩大成「只回 status==0 的模块」——那会改变所有模块的既有报文。
     */
    fun modulesToEnable(modules: List<Pair<Int, Int>>): List<Int> =
        modules
            .filterNot { (id, status) -> status == 0 && (id == Module.VR || id == Module.MIC) }
            .map { it.first }

    /** 车机硬键：`CarlifeCarHardKeyCode{ keycode = 1 }`（键值见 [HardKey]）。 */
    fun carHardKeyCode(keycode: Int): ByteArray = pbVarint(1, keycode)

    /**
     * 车机 GPS：`CarlifeCarGps`（25 字段，前 24 个 required）。
     *
     * 单位换算来自官方 C 结构体 `S_CAR_GPS` 的注释（`CCarLifeLibWrapper.h`）：
     * 纬度/经度 1/1,000,000 度；高度 0.1 米；速度 0.01 km/h；航向 0.1 度；
     * hdop/pdop/vdop 0.1；三轴速度 0.01 m/s。
     *
     * **required 字段一个都不能省**——手机端是强类型 protobuf，缺字段会抛解析异常并
     * 丢掉整条消息。未知项（信号质量 dBHz、定位误差）显式补 0 而不是省略。
     *
     * @param fix 定位快照（经纬度必填）
     * @param nowMillis 时间戳（字段 25，u64，毫秒）
     */
    fun carGps(
        fix: CarGpsFix,
        nowMillis: Long,
    ): ByteArray {
        val lat = Math.round(fix.latitude * 1_000_000.0).toInt()
        val lon = Math.round(fix.longitude * 1_000_000.0).toInt()
        val height = Math.round((fix.altitudeMeters ?: 0.0) * 10.0).toInt()
        val speed = Math.round((fix.speedKmh ?: 0.0) * 100.0).toInt().coerceAtLeast(0)
        val heading = Math.round((fix.headingDeg ?: 0.0) * 10.0).toInt().coerceAtLeast(0)
        // 三轴速度：由地速 + 航向分解（0.01 m/s）。航向未知时只给北向=地速，东向=0。
        val speedMps = (fix.speedKmh ?: 0.0) / 3.6
        val rad = Math.toRadians(fix.headingDeg ?: 0.0)
        val north = Math.round(speedMps * Math.cos(rad) * 100.0).toInt()
        val east = Math.round(speedMps * Math.sin(rad) * 100.0).toInt()

        var out = pbVarint(1, 1) // antennaState：1 = 天线正常（车机只在这条通道有数据时才发）
        out += pbVarint(2, 0) // signalQuality：车机未给 dBHz，界面信号格用，补 0
        out += pbVarint(3, lat)
        out += pbVarint(4, lon)
        out += pbVarint(5, height)
        out += pbVarint(6, speed)
        out += pbVarint(7, heading)
        out += pbVarint(8, fix.utcYear)
        out += pbVarint(9, fix.utcMonth)
        out += pbVarint(10, fix.utcDay)
        out += pbVarint(11, fix.utcHour)
        out += pbVarint(12, fix.utcMinute)
        out += pbVarint(13, fix.utcSecond)
        out += pbVarint(14, fix.fixQuality)
        out += pbVarint(15, Math.round((fix.hdop ?: 0.0) * 10.0).toInt())
        out += pbVarint(16, Math.round((fix.pdop ?: 0.0) * 10.0).toInt())
        out += pbVarint(17, Math.round((fix.vdop ?: 0.0) * 10.0).toInt())
        out += pbVarint(18, fix.satellitesUsed)
        out += pbVarint(19, fix.satellitesVisible)
        out += pbVarint(20, 0) // horPosError：未提供
        out += pbVarint(21, 0) // vertPosError：未提供
        out += pbVarint(22, north)
        out += pbVarint(23, east)
        out += pbVarint(24, 0) // vertSpeed
        out += pbVarint64(25, nowMillis)
        return out
    }

    /** uint64 / 大数 varint（时间戳超过 Int 范围）。 */
    fun pbVarint64(
        field: Int,
        value: Long,
    ): ByteArray = tagBytes(field, 0) + varintBytes(value)

    /**
     * 单点触控负载 `CarlifeTouchSinglePoint{x=1, y=2}`（proto 里只有这两个字段）。
     * 注意动作不在负载里——DOWN/MOVE/UP 分别用 [TOUCH_DOWN]/[TOUCH_MOVE]/[TOUCH_UP]。
     */
    fun touchPoint(
        x: Int,
        y: Int,
    ): ByteArray = pbVarint(1, x) + pbVarint(2, y)

    /**
     * 复合动作负载 `CarlifeTouchAction{action=1, x=2, y=3}`。
     *
     * `action` 是**原始 MotionEvent 动作码**，指针索引用 Android 的高字节约定：
     * 第二根手指按下 = `ACTION_POINTER_DOWN or (1 shl 8)` = 261，抬起 = 262。
     * 这是官方 HU SDK「新触摸方式」（`TouchListenerManager.sendAction`）的用法，
     * 也是这条通道里**唯一能表达「哪根手指」**的地方——单点消息（0x68002/3/4）
     * 的负载只有 x/y，多点手势靠它无从表达，这正是「双指按不出来」的根因。
     */
    fun touchAction(
        action: Int,
        x: Int,
        y: Int,
    ): ByteArray = pbVarint(1, action) + pbVarint(2, x) + pbVarint(3, y)

    /** 解析 65574 模块状态列表，返回 (moduleId, status) 列表。 */
    fun parseModuleStatus(payload: ByteArray): List<Pair<Int, Int>> {
        val result = ArrayList<Pair<Int, Int>>()
        var index = 0
        // 手写解析必须自己守边界：这个包来自车机引擎（重启/拼包异常时会截断），
        // 越界异常会冒到 CarLifeHuClient.workerLoop 的 catch → finally 直接 stop()，
        // 也就是「一个畸形包把整条 CarLife 连接（cmd/视频/音频）全部拆掉重来」。
        try {
            while (index < payload.size) {
                val tag = payload[index].toInt() and 0xFF
                index++
                if (tag == 0x08) {
                    // cnt，跳过
                    while (index < payload.size && (payload[index].toInt() and 0x80) != 0) index++
                    index++
                } else if (tag == 0x12) {
                    if (index >= payload.size) break
                    val length = payload[index].toInt() and 0xFF
                    index++
                    val end = (index + length).coerceAtMost(payload.size)
                    var moduleId = 0
                    var status = 0
                    var cursor = index
                    while (cursor < end) {
                        val subTag = payload[cursor].toInt() and 0xFF
                        cursor++
                        when (subTag) {
                            0x08 -> {
                                if (cursor >= end) break
                                moduleId = payload[cursor].toInt() and 0xFF
                            }

                            0x10 -> {
                                if (cursor >= end) break
                                status = payload[cursor].toInt() and 0xFF
                            }

                            else -> break
                        }
                        cursor++
                    }
                    result += moduleId to status
                    index = end
                } else {
                    break
                }
            }
        } catch (_: RuntimeException) {
            // 截断/畸形包：返回已解析出来的部分，绝不把异常交给上层（见上）。
        }
        return result
    }

    /**
     * 解析 `CarlifeMediaInfoList`（0x10035 的载荷）为媒体信息列表。
     *
     * proto 定义（CarlifeMediaInfoListProto.java）：
     *   CarlifeMediaInfoList { required int32 cnt = 1; repeated CarlifeMediaInfo mediaInfo = 2; }
     *   CarlifeMediaInfo     { required string source=1; required string song=2;
     *                          required string artist=3; required string album=4;
     *                          required bytes albumArt=5; required int32 duration=6;
     *                          required int32 playlistNum=7; required string songId=8;
     *                          required int32 mode=9; }
     *
     * 手写 wire 解析（不引 protobuf 运行时）：
     *   field 1 (cnt)      → tag 0x08 (varint)
     *   field 2 (mediaInfo)→ tag 0x12 (length-delimited，内嵌完整 CarlifeMediaInfo 子消息)
     */
    fun parseMediaInfoList(payload: ByteArray): List<CarLifeMediaInfo> {
        // 同 parseModuleStatus：截断包不能让异常逃到 workerLoop（否则整条 CarLife
        // 连接被 finally 的 stop() 拆掉）。
        try {
            // 两种载荷形态：
            //  A. 8.8.5 实测（2026-11-02 hex 实证）：payload **直接**就是一个
            //     CarlifeMediaInfo，首字节 0x0a = field1(source, string)。
            //  B. 旧形态：0x08 cnt + 0x12 mediaInfo 子消息包装，首字节 0x08 = cnt(varint)。
            // 按顶层标签的 wireType 区分，而不是无条件先试 A——对 B 形态直接解析会把
            // 整个子消息字节串当成歌名（非空），返回一条假信息。
            val first = payload.firstOrNull()?.toInt()?.and(0xFF) ?: return emptyList()
            if ((first ushr 3) == 1 && (first and 0x07) == 2) {
                parseMediaInfo(payload, 0, payload.size)?.let { return listOf(it) }
            }

            val result = ArrayList<CarLifeMediaInfo>()
            var index = 0
            while (index < payload.size) {
                val tag = payload[index].toInt() and 0xFF
                index++
                when (tag) {
                    0x08 -> {
                        // cnt（varint），跳过即可
                        index = skipVarint(payload, index)
                    }

                    0x12 -> {
                        // mediaInfo 子消息（length-delimited）
                        val length = readVarint(payload, index)
                        index += varintLen(payload, index)
                        val end = (index + length).coerceAtMost(payload.size)
                        if (index <= end) parseMediaInfo(payload, index, end)?.let { result += it }
                        index = end
                    }

                    else -> {
                        // 未知字段：无法安全跳过，停止解析（保护性退出）
                        return result
                    }
                }
            }
            return result
        } catch (_: RuntimeException) {
            return emptyList()
        }
    }

    /**
     * 8.8.5 的 `CarlifeMediaInfo.duration` 单位是**秒**（日志里 dur=193 对应 3:13 那首歌），
     * 而 iAP2 `0x5001` 的 duration 要毫秒。1..3600 视为秒，超出则当已经换算过。
     */
    private fun normalizeDuration(value: Int): Int = if (value in 1..3_600) value * 1_000 else value

    /**
     * 解析媒体进度（`MD_MEDIA_PROGRESS` / 0x10036）载荷，单位 ms。
     *
     * **只等价于 [parseMediaProgressDetail].progressMs**；歌词请走结构化版本。
     * 保留这个签名是为了不动 8.8.5 及更早版本的既有调用点与测试。
     *
     * 两条路径：
     *  1. protobuf field 1 的 varint（`0x08 <varint>`）——8.8.5 实际形态；
     *  2. 裸 u32 大端（旧引擎可能直接给 4 字节），作为兼容保留。
     *
     * 两条路径都做 ≤24 小时的合理性校验。2026-11-16 实车日志里旧实现按裸 u32 读出了
     * 1.4～1.5 亿 ms（≈40 小时）且乱跳——真实载荷是 `08 <varint>`，把 tag 字节 0x08
     * 当成大端最高位就成了那个天文数字；按 varint 解回来是 21.1s，且逐拍 +10 秒。
     * 校验作为兜底：解析失败返回 null，调用方只打诊断，不把垃圾值送进车机进度条。
     */
    fun parseMediaProgress(payload: ByteArray): Int? = parseMediaProgressDetail(payload).progressMs

    /**
     * 解析 `0x10036` 的结构化结果。
     *
     * ## 8.9.1 起歌词也走这条路
     *
     * 反编译 CarLife+ 8.9.1（`com.baidu.carlife.oppo` / versionCode 279）的
     * `MusicInfoSender.sendTimeStampToVehicle()`：它把进度和歌词一起塞进
     * `CarlifeMediaProgressBar` 发给车机，serviceType 仍是 **0x10036**，但 proto 多了第二项：
     *
     * ```
     * field 1 : progressBar (varint)   ← 老版本就有
     * field 2 : mediaLyric  (string)   ← 8.9.1 新增，逐行歌词
     * ```
     *
     * 字段号实读字节码：`PROGRESSBAR_FIELD_NUMBER = 1`、`MEDIALYRIC_FIELD_NUMBER = 2`。
     * 入口 Intent extra 也叫 `mediaLyric`（由 Car+ 的 `carlife_vehicle_music_progress`
     * 推来）。8.6.8 全 dex 既没有这个字段也没有这个 action——旧歌词只走 0x10035 的
     * `song` 字段（见 [LyricLines]）。
     *
     * 旧实现 `wireType == 2` 一律跳过，于是歌词到达手机却被静默丢弃：
     * 进度照常显示、0x10035 的歌名/封面照常显示，**只有歌词没了**（2026-12-02 实车现象）。
     *
     * 本函数兼容两种形态：8.8.5 及更早版本没有 field 2，[lyric] 为 null；
     * 裸 u32 大端的旧进度包仍按老规则兜底。
     */
    fun parseMediaProgressDetail(payload: ByteArray): CarLifeMediaProgress {
        var index = 0
        var found: Int? = null
        var lyric: String? = null
        while (index < payload.size) {
            val tag = payload[index].toInt() and 0xFF
            index++
            val field = tag ushr 3
            val wireType = tag and 0x07
            when {
                wireType == 0 -> {
                    val value = readVarint(payload, index)
                    index += varintLen(payload, index)
                    if (field == 1) found = value
                }

                wireType == 2 -> {
                    val length = readVarint(payload, index)
                    index += varintLen(payload, index)
                    val start = index
                    val end = (start + length).coerceAtMost(payload.size)
                    if (field == 2 && length > 0 && start < end) {
                        lyric = String(payload, start, end - start, Charsets.UTF_8)
                    }
                    index = end
                }

                wireType == 5 -> index += 4
                wireType == 1 -> index += 8
                else -> break
            }
        }
        var progress = found?.takeIf { it in 0..MAX_SANE_PROGRESS_MS }
        if (progress == null && payload.size == 4) {
            val raw =
                ((payload[0].toInt() and 0xFF) shl 24) or
                    ((payload[1].toInt() and 0xFF) shl 16) or
                    ((payload[2].toInt() and 0xFF) shl 8) or
                    (payload[3].toInt() and 0xFF)
            if (raw in 0..MAX_SANE_PROGRESS_MS) progress = raw
        }
        return CarLifeMediaProgress(progressMs = progress, lyric = lyric?.trim()?.takeIf { it.isNotEmpty() })
    }

    /** 合理的播放进度上限：24 小时。 */
    private const val MAX_SANE_PROGRESS_MS = 24 * 60 * 60 * 1_000

    /** 解析单个 CarlifeMediaInfo 子消息；解析不出歌名时返回 null。 */
    private fun parseMediaInfo(
        payload: ByteArray,
        start: Int,
        end: Int,
    ): CarLifeMediaInfo? {
        var source = ""
        var song = ""
        var artist = ""
        var album = ""
        var albumArt: ByteArray? = null
        var duration = 0
        var playlistNum = 0
        var songId = ""
        var mode = 0
        var index = start
        while (index < end) {
            val tag = payload[index].toInt() and 0xFF
            index++
            val field = tag ushr 3
            val wireType = tag and 0x07
            when {
                // string/bytes（length-delimited, wireType=2）
                wireType == 2 -> {
                    val length = readVarint(payload, index)
                    index += varintLen(payload, index)
                    val valueEnd = (index + length).coerceAtMost(end)
                    // varint 可能跨过子消息边界（畸形包）：此时 index > valueEnd，
                    // copyOfRange 会抛 IllegalArgumentException。
                    if (index > valueEnd) return null
                    val bytes = payload.copyOfRange(index, valueEnd)
                    when (field) {
                        1 -> source = bytes.toString(Charsets.UTF_8)
                        2 -> song = bytes.toString(Charsets.UTF_8)
                        3 -> artist = bytes.toString(Charsets.UTF_8)
                        4 -> album = bytes.toString(Charsets.UTF_8)
                        5 -> albumArt = bytes
                        8 -> songId = bytes.toString(Charsets.UTF_8)
                    }
                    index = valueEnd
                }

                // int32（varint, wireType=0）
                wireType == 0 -> {
                    val value = readVarint(payload, index)
                    index += varintLen(payload, index)
                    when (field) {
                        6 -> duration = normalizeDuration(value)
                        7 -> playlistNum = value
                        9 -> mode = value
                    }
                }

                // fixed32/fixed64：不认识也要能跳过。实测 24KB 的媒体信息里封面
                // （field 5）之后还跟着几十字节别的字段；旧实现遇到非 0/2 的
                // wireType 直接 return null，整条信息（含歌名）就废了。
                wireType == 5 -> index += 4
                wireType == 1 -> index += 8

                // wireType 3/4 是已废弃的 group 编码，无法安全跳过
                else -> return null
            }
        }
        if (song.isBlank() && artist.isBlank()) return null
        return CarLifeMediaInfo(source, song, artist, album, albumArt, duration, playlistNum, songId, mode)
    }

    private fun readVarint(
        payload: ByteArray,
        index: Int,
    ): Int {
        var result = 0
        var shift = 0
        var i = index
        while (i < payload.size && shift < 35) {
            val b = payload[i].toInt() and 0xFF
            result = result or ((b and 0x7F) shl shift)
            i++
            if (b and 0x80 == 0) break
            shift += 7
        }
        return result
    }

    private fun varintLen(
        payload: ByteArray,
        index: Int,
    ): Int {
        var len = 0
        var i = index
        while (i < payload.size && len < 5) {
            len++
            if (payload[i].toInt() and 0x80 == 0) break
            i++
        }
        return len
    }

    private fun skipVarint(
        payload: ByteArray,
        index: Int,
    ): Int = index + varintLen(payload, index)

    private fun writeU16(target: ByteArray, offset: Int, value: Int) {
        target[offset] = ((value ushr 8) and 0xFF).toByte()
        target[offset + 1] = (value and 0xFF).toByte()
    }

    private fun writeU32(target: ByteArray, offset: Int, value: Int) {
        target[offset] = ((value ushr 24) and 0xFF).toByte()
        target[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        target[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        target[offset + 3] = (value and 0xFF).toByte()
    }
}

/** CarLife 车机侧收到的一条媒体信息（0x10035 载荷的单个元素）。 */
data class CarLifeMediaInfo(
    val source: String,
    val song: String,
    val artist: String,
    val album: String,
    val albumArt: ByteArray?,
    val duration: Int,
    val playlistNum: Int,
    val songId: String,
    val mode: Int,
)

/**
 * `0x10036`（`MD_MEDIA_PROGRESS`）的结构化载荷。
 *
 * 8.9.1 起 [lyric] 非空：逐行歌词随进度一起下发；8.6.8/8.8.5 没有这一项。
 */
data class CarLifeMediaProgress(
    val progressMs: Int?,
    val lyric: String?,
)

/**
 * 一条「车机 GPS」快照（[CarLifeProtocol.HU_CAR_GPS] 的输入）。
 *
 * 与 `iap2/NmeaLocation.kt` 的 `NmeaFix` 分开：这边是 CarLife 协议的单位约定
 * （度 / 0.1 米 / 0.01 km/h / 0.1 度），那边是 NMEA 的原始语义（ddmm.mmmm、
 * 节、UTC 时分秒）。转换放在两边各自最清楚的位置，避免协议层被迫认识 NMEA。
 */
data class CarGpsFix(
    /** 十进制度；南纬为负。 */
    val latitude: Double,
    /** 十进制度；西经为负。 */
    val longitude: Double,
    val altitudeMeters: Double?,
    val speedKmh: Double?,
    val headingDeg: Double?,
    /** NMEA fix quality：0=无效、1=GPS、2=DGPS、4=RTK…（0 时上层不该发）。 */
    val fixQuality: Int,
    val satellitesUsed: Int,
    val satellitesVisible: Int,
    val hdop: Double?,
    val pdop: Double?,
    val vdop: Double?,
    val utcYear: Int,
    val utcMonth: Int,
    val utcDay: Int,
    val utcHour: Int,
    val utcMinute: Int,
    val utcSecond: Int,
)
