package io.github.shaonialife.carptocar.launcher.settings

import android.content.Context

/**
 * 「显示」面板偏好：帧率、触摸域、画面归属等。
 *
 * - 帧率：**没有设置项**。车机 `/info displays[0].maxFPS` 报了就跟随，没报按 [FPS]（60）
 *   ——判定在 `video/StreamFps.kt`，本文件只提供默认值。
 * - 分辨率：**没有设置项**（2026-11-26 移除缩放滑条）。直通模式下码流尺寸由 CarLife
 *   引擎决定，VideoConfig 画布取车机 `/info` 通告值，缩放偏好对视频流不起作用。
 *   这里只保留「上次会话分辨率快照」供未连接时展示。
 *
 * 「实际生效值」由 SessionController 在会话建立时记录（activeTargetFps 等）；
 * 英雄卡显示运行时分辨率与实测帧率。
 */
object DisplayPrefs {
    /** 车机没声明 maxFPS 时的目标帧率（无设置项，判定见 `video/StreamFps.kt`）。 */
    const val FPS = 60

    /**
     * 触摸域自适应的默认值：**关**。
     *
     * 绝大多数车机上报域 = 显示域，原样透传才对（二次缩放见 v0.2.15/v0.2.17 的教训）。
     * 只有「上报域明显比画面大（点右侧总落到右边缘）」的个别车机才需要打开，
     * 判定与换算见 `input/TouchDomainMapping.kt`。
     */
    const val ADAPTIVE_TOUCH_DEFAULT = false

    /**
     * 车机拿走主屏时是否保留视频流（实验，**默认关**）。
     *
     * 关 = 旧行为：车机一接管就 `TEARDOWN` 屏幕流，归还/`requestUI` 后重新 `SETUP`+`RECORD`。
     * 开 = 只承认「归属不是手机」，**不断流、不停编码器**，归还时补关键帧 + 重整 HID。
     *
     * 依据（2026-11-21）：别克 6369 上「让屏 → 申请 → 100~170ms 又被夺」连了 12 轮，
     * 每轮都白做一次完整重建，一帧留不住；而 link_plus（别克可用的同源项目）从不拆流，
     * 只在界面归还后补关键帧。见 `CarPlayResourceStreams.applyScreen`。
     */
    const val KEEP_SCREEN_STREAM_DEFAULT = false

    /**
     * 投屏到仪表 / 第 2 屏（CarPlay Alt Screen，type=111）：**默认关**。
     *
     * 必须同时满足两个条件才投：①用户显式打开本开关；②车机 SETUP 声明 `altScreen`
     * 且 `/info displays[]` 给出第二块带 uuid 的屏。车机不支持时开开关也不会投，
     * 只会在日志里说明原因。主屏链路不受影响，仪表屏协商失败也只丢仪表屏。
     */
    const val CLUSTER_VIDEO_DEFAULT = false

    /**
     * 第二屏（仪表 / CarPlay Alt Screen，type=111）**总闸：整体屏蔽**。
     *
     * 2026-12-22 用户决定：先把第二屏出画相关全部屏蔽，设置页开关也一起屏蔽。
     * 依据：BMW MGU-81 日志证实 type=111 流每次都协商成功、帧也进了接收端前级，
     * 但车机 HMI 从未发 `showUI`/`stopUI`，画面始终没上交仪表；同时该轮伴随高频
     * 热点断连，先排除第二屏这条支路的影响。
     *
     * - 置 true 时 [clusterVideo] 恒为 false、[setClusterVideo] 不写盘，会话层拿不到
     *   用户意愿 → 不 SETUP type=111、不建仪表发送端、不推第二屏帧；
     * - 主屏链路、SETUP 里 `altScreen` 能力声明都不动（已通车型报文逐字节保护）；
     * - 恢复时改回 false，并把 `view_settings_page.xml` 的 `clusterVideoRow` 改回 visible。
     */
    const val CLUSTER_VIDEO_DISABLED = true

    /** 连上后主动取一次主音频（实验，**默认关**；不按车机指纹判定，由用户按车型自行开启）。 */
    const val PROACTIVE_AUDIO_DEFAULT = false

    private const val PREFS_NAME = "settings"
    private const val KEY_ADAPTIVE_TOUCH = "adaptive_touch_domain"
    private const val KEY_KEEP_SCREEN_STREAM = "keep_screen_stream_on_take"
    private const val KEY_CLUSTER_VIDEO = "cluster_video_cast"
    private const val KEY_PROACTIVE_AUDIO = "proactive_audio_on_link"
    private const val KEY_NAVIGATION_NOW_PLAYING = "navigation_now_playing"
    private const val KEY_AA_NAVIGATION_GUIDE = "aa_navigation_guide"
    private const val KEY_AMAP_NAVI_SOURCE = "amap_navi_source"
    private const val KEY_ARROW_DARK_TILE = "arrow_dark_tile"
    private const val KEY_LAST_CAR_WIDTH = "last_car_width"
    private const val KEY_LAST_CAR_HEIGHT = "last_car_height"
    private const val KEY_LAST_CAR_FROM_CAR = "last_car_from_car"
    private const val KEY_LAST_STREAM_WIDTH = "last_stream_width"
    private const val KEY_LAST_STREAM_HEIGHT = "last_stream_height"

    fun navigationNowPlaying(context: Context): Boolean =
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_NAVIGATION_NOW_PLAYING, false)

    /** AA instrument guidance and its matching navigation overlay on the media-information channel. */
    fun aaNavigationGuide(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_AA_NAVIGATION_GUIDE, true)

    fun setAaNavigationGuide(
        context: Context,
        enabled: Boolean,
    ) {
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AA_NAVIGATION_GUIDE, enabled)
            .apply()
    }

    fun setNavigationNowPlaying(
        context: Context,
        enabled: Boolean,
    ) {
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_NAVIGATION_NOW_PLAYING, enabled)
            .apply()
    }

    /**
     * 「转向箭头加深色底」（默认**关**）。
     *
     * 媒体卡片上的转向箭头来自官方图标，是**纯白透明底 PNG**。车机/测试台的卡片若是
     * 浅色底，白箭头等于隐形——打开这个开关，发出去之前把箭头压成「深底白箭头 JPEG」，
     * 深浅两种底都看得见。
     *
     * 为什么默认关：转成 JPEG 就不再是原图（失去透明通道，多一块深色方块）。
     * 深色卡片的车上原样发就很好看，不该为了浅色场景默认改变它的观感。
     */
    fun arrowDarkTile(context: Context): Boolean =
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ARROW_DARK_TILE, false)

    fun setArrowDarkTile(
        context: Context,
        enabled: Boolean,
    ) {
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ARROW_DARK_TILE, enabled)
            .apply()
    }

    /**
     * 「使用手机高德地图获取导航数据」（默认关）。
     *
     * 打开后仪表/HUD 的导航诱导**改为只读手机高德地图**（linksdk 私有服务），
     * CarLife `0x10030` 的诱导不再上仪表——是**替换**，不是叠加，也不是兜底。
     * 关掉则完全回到 CarLife 一手包办的原行为。
     *
     * 为什么必须是显式开关而不是自动切换：两路同时往一个 HUD 推会互相顶掉，
     * 箭头来回跳；且"这次为什么是 A"无法排查。实现见 `amap/AmapNaviSource.kt`。
     */
    fun amapNaviSource(context: Context): Boolean =
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AMAP_NAVI_SOURCE, false)

    fun setAmapNaviSource(
        context: Context,
        enabled: Boolean,
    ) {
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AMAP_NAVI_SOURCE, enabled)
            .apply()
    }

    /**
     * 上一次会话的分辨率快照（供「没连接时」界面展示）。
     *
     * 车机分辨率只在 AirPlay SETUP 拉 `/info` 之后才知道，没连上时界面本来无从显示。
     * 落盘之后至少能给用户一个「上次这台车是多少×多少」的参照。
     */
    data class LastSession(
        val carWidth: Int,
        val carHeight: Int,
        /** 车机是否真的通告了分辨率（false = 当时用的是手机横屏兜底值）。 */
        val carFromCar: Boolean,
        val streamWidth: Int,
        val streamHeight: Int,
    )

    /** 会话建立时记录一份分辨率快照。 */
    fun recordSession(
        context: Context,
        carWidth: Int,
        carHeight: Int,
        carFromCar: Boolean,
        streamWidth: Int,
        streamHeight: Int,
    ) {
        if (carWidth <= 0 || carHeight <= 0) return
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_LAST_CAR_WIDTH, carWidth)
            .putInt(KEY_LAST_CAR_HEIGHT, carHeight)
            .putBoolean(KEY_LAST_CAR_FROM_CAR, carFromCar)
            .putInt(KEY_LAST_STREAM_WIDTH, streamWidth)
            .putInt(KEY_LAST_STREAM_HEIGHT, streamHeight)
            .apply()
    }

    /**
     * 用**码流真实尺寸**（SPS 解析值）修正上一次会话快照里的流尺寸。
     *
     * [recordSession] 只能先记「协商档位」——那时还没收到首帧，引擎也没决定实际编码
     * 尺寸。等 SPS 到手才知道引擎可能降档（申请 1412×654 实编 1280×720，2026-10-29
     * 实测），不修正的话断连态会一直显示一个从没真正推过的尺寸。
     */
    fun updateLastStream(
        context: Context,
        streamWidth: Int,
        streamHeight: Int,
    ) {
        if (streamWidth <= 0 || streamHeight <= 0) return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getInt(KEY_LAST_CAR_WIDTH, 0) <= 0) return
        if (prefs.getInt(KEY_LAST_STREAM_WIDTH, 0) == streamWidth &&
            prefs.getInt(KEY_LAST_STREAM_HEIGHT, 0) == streamHeight
        ) {
            return
        }
        prefs
            .edit()
            .putInt(KEY_LAST_STREAM_WIDTH, streamWidth)
            .putInt(KEY_LAST_STREAM_HEIGHT, streamHeight)
            .apply()
    }

    /** 上一次会话的分辨率快照；从未连过返回 null。 */
    fun lastSession(context: Context): LastSession? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val carWidth = prefs.getInt(KEY_LAST_CAR_WIDTH, 0)
        val carHeight = prefs.getInt(KEY_LAST_CAR_HEIGHT, 0)
        if (carWidth <= 0 || carHeight <= 0) return null
        return LastSession(
            carWidth = carWidth,
            carHeight = carHeight,
            carFromCar = prefs.getBoolean(KEY_LAST_CAR_FROM_CAR, true),
            streamWidth = prefs.getInt(KEY_LAST_STREAM_WIDTH, 0),
            streamHeight = prefs.getInt(KEY_LAST_STREAM_HEIGHT, 0),
        )
    }

    /**
     * 触摸域自适应（默认关）：上报坐标域大于画面时，按观测到的最大坐标线性缩到画面尺寸。
     *
     * 只影响触摸坐标，不改分辨率、不改码流。换算见 `input/TouchDomainMapping.kt`。
     */
    fun adaptiveTouchDomain(context: Context): Boolean =
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ADAPTIVE_TOUCH, ADAPTIVE_TOUCH_DEFAULT)

    fun setAdaptiveTouchDomain(
        context: Context,
        enabled: Boolean,
    ) {
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ADAPTIVE_TOUCH, enabled)
            .apply()
    }

    /**
     * 车机拿走主屏时保留视频流（实验，默认关）。
     *
     * 只影响「车机接管主屏」后的处置：打开后不 `TEARDOWN`、不停编码器，车机归还画面时
     * 直接接着推（补关键帧 + 重发 `hidSetInputMode`），不再付一次 SETUP/RECORD 的代价。
     */
    fun keepScreenStreamOnTake(context: Context): Boolean =
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_KEEP_SCREEN_STREAM, KEEP_SCREEN_STREAM_DEFAULT)

    fun setKeepScreenStreamOnTake(
        context: Context,
        enabled: Boolean,
    ) {
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_KEEP_SCREEN_STREAM, enabled)
            .apply()
    }

    /**
     * 投屏到仪表 / 第 2 屏（默认关）：仅表示用户意愿，车机能力另算。
     *
     * 会话层还必须满足 `setup.altScreenSupported`，两者缺一不可（见 [clusterVideoAllowed]）。
     */
    fun clusterVideo(context: Context): Boolean {
        if (CLUSTER_VIDEO_DISABLED) return false
        return context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_CLUSTER_VIDEO, CLUSTER_VIDEO_DEFAULT)
    }

    fun setClusterVideo(
        context: Context,
        enabled: Boolean,
    ) {
        if (CLUSTER_VIDEO_DISABLED) return
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CLUSTER_VIDEO, enabled)
            .apply()
    }

    /** 第 2 屏是否真的投：用户开关 AND 车机声明 altScreen + 第二块屏 uuid。 */
    fun clusterVideoAllowed(
        userEnabled: Boolean,
        carSupported: Boolean,
    ): Boolean = userEnabled && carSupported

    /**
     * 连上后主动取一次主音频（实验，默认关）。
     *
     * 宝马 MGU-50-J：视频在送、车机 ACK 正常，但「没有音频会话就不交屏」——必须等用户
     * 放首歌才进 CarPlay。打开后会话建立 1.5 秒、首帧已出后自动申请一次主音频。
     * **不按车机指纹自动判定**：部分车机确实需要这一步才出画面，由用户按车型自行开启。
     */
    fun proactiveAudioOnLink(context: Context): Boolean =
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_PROACTIVE_AUDIO, PROACTIVE_AUDIO_DEFAULT)

    fun setProactiveAudioOnLink(
        context: Context,
        enabled: Boolean,
    ) {
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_PROACTIVE_AUDIO, enabled)
            .apply()
    }
}
