package io.github.shaonialife.carptocar.aap

import aap_protobuf.service.media.sink.message.VideoConfigurationOuterClass.VideoConfiguration

/**
 * AA 车机视频档位（`VideoConfiguration`）的解读与挑选。
 *
 * ## AA 与 CarPlay 拿分辨率的方式完全不同
 *
 * - CarPlay：AirPlay `/info` 里报一个**自由像素**画布（1412×654 这种），车机说多少就是多少；
 * - AA：车机在服务发现里列一组**固定枚举**档位（800×480 / 1280×720 / 1920×1080 …），
 *   外加 `width_margin`/`height_margin`（车机自己要占掉的边）与 `density`，
 *   手机在 START 里回一个**档位下标**。
 *
 * 所以 AA 侧不存在「把车机像素原样转给 CarLife」这条路：只能把枚举翻成像素，再按像素
 * 申请 `98311`，让 CarLife 引擎按这个尺寸建编码器。见 [AapLinkManager] 的 onVideoReady。
 *
 * 枚举取值来自 `VideoCodecResolutionType.proto`（1..9），帧率 1 = 60fps、2 = 30fps
 * （旧版 aasdk/AACS 把这两个写反过，这里按 AARE 的 proto 注释为准）。
 */
internal object AapVideoConfig {
    /** 一档视频配置的像素尺寸。 */
    data class Size(
        val width: Int,
        val height: Int,
    )

    /** 枚举 → 像素；未知档位返回 null（不要拿 0 去申请编码器）。 */
    fun sizeOf(config: VideoConfiguration): Size? {
        if (!config.hasCodecResolution()) return null
        return when (config.codecResolution.number) {
            1 -> Size(800, 480)
            2 -> Size(1280, 720)
            3 -> Size(1920, 1080)
            4 -> Size(2560, 1440)
            5 -> Size(3840, 2160)
            6 -> Size(720, 1280)
            7 -> Size(1080, 1920)
            8 -> Size(1440, 2560)
            9 -> Size(2160, 3840)
            else -> null
        }
    }

    /**
     * The head unit's width/height margins are reserved from the selected AA frame.
     * This is the remaining content rectangle, not a replacement for the negotiated frame size.
     */
    fun usableContentSize(config: VideoConfiguration): Size? {
        val frame = sizeOf(config) ?: return null
        return Size(
            (frame.width - config.widthMargin.coerceAtLeast(0)).coerceAtLeast(0),
            (frame.height - config.heightMargin.coerceAtLeast(0)).coerceAtLeast(0),
        )
    }

    /**
     * 向 CarLife 引擎（98311）申请的编码尺寸。
     *
     * [effective] = true 时申请**有效区**（frame − 车机 margin）：车机只把这块当投影画面，
     * margin 那部分是它自己的边框/HUD 区。申请整帧会让 CarLife 的 UI 按更大的、比例也
     * 不同的画布排版，再被压进有效区，结果是文字被压扁、边缘内容被裁掉。
     *
     * [effective] = false 是历史行为：申请后与 AA 帧同尺寸（1920×1080），像素域一一对应，
     * CarLife 的帧可以原样直通给车机（不重编码）。
     *
     * margin 为 0 时两者相同——所以这个开关对没声明边距的车机没有影响。
     * margin 大到把有效区吃成 0 时回落整帧，不拿非法尺寸去申请编码器。
     */
    fun requestSize(
        config: VideoConfiguration,
        effective: Boolean,
    ): Size? {
        val frame = sizeOf(config) ?: return null
        if (!effective) return frame
        val content = usableContentSize(config) ?: return frame
        return if (content.width >= 16 && content.height >= 16) content else frame
    }

    /** 档位帧率；未声明按 60（AA 的默认枚举就是 60）。 */
    fun fpsOf(config: VideoConfiguration): Int = if (config.hasFrameRate() && config.frameRate.number == 2) 30 else 60

    /**
     * 在车机给的档位里挑一档。
     *
     * 判据与 AADisplay（真实奥迪 MIB3 验证过）一致：**按车机 preferred 顺序**，
     * 只收「横屏 + CarLife 引擎稳吃下」的范围（800..1920 × 480..1080）。
     *
     * - 不偏向 1280×720：奥迪 preferred 是 1920×1080，硬压到 720p 会把车机自己的
     *   margin 区浪费掉，画面被放大裁切；
     * - 不收 2K/4K：CarLife 引擎白名单吃不下，手机侧编码也扛不住；
     * - 不收竖屏：CarLife 是横屏 UI，竖屏档位只可能是车机另一套布局（AA 自有 UI）用的。
     */
    fun choose(
        configs: List<VideoConfiguration>,
        preferred: List<Int>,
    ): Int {
        for (idx in preferred) {
            val config = configs.getOrNull(idx) ?: continue
            val size = sizeOf(config) ?: continue
            if (size.width in 800..1920 && size.height in 480..1080) return idx
        }
        return preferred.firstOrNull()?.takeIf { it in configs.indices } ?: 0
    }

    /** 一行描述，日志与界面共用：「1920×1080@60 边距 0×128 密度 240」。 */
    fun describe(config: VideoConfiguration): String {
        val size = sizeOf(config)
        val pixels = if (size != null) "${size.width}×${size.height}" else "未知档位(${config.codecResolution.number})"
        val margins =
            if (config.widthMargin > 0 || config.heightMargin > 0) {
                " 边距 ${config.widthMargin}×${config.heightMargin}"
            } else {
                ""
            }
        return "$pixels@${fpsOf(config)}$margins 密度 ${config.density}"
    }
}
