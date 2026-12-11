package io.github.shaonialife.carptocar.aap

import aap_protobuf.service.media.sink.message.VideoCodecResolutionTypeOuterClass.VideoCodecResolutionType
import aap_protobuf.service.media.sink.message.VideoConfigurationOuterClass.VideoConfiguration
import aap_protobuf.service.media.sink.message.VideoFrameRateTypeOuterClass.VideoFrameRateType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * AA 车机档位解读：枚举 → 像素、帧率、挑档顺序。
 *
 * 这几条是「AA 分辨率从哪来」的唯一依据——挑错档位不会报错，只会让车机按错的尺寸
 * 解码（放大裁切或黑屏），所以用单测把判据钉死。
 */
class AapVideoConfigTest {
    private fun config(
        resolution: VideoCodecResolutionType,
        fps: VideoFrameRateType = VideoFrameRateType.VIDEO_FPS_30,
        widthMargin: Int = 0,
        heightMargin: Int = 0,
    ): VideoConfiguration =
        VideoConfiguration.newBuilder()
            .setCodecResolution(resolution)
            .setFrameRate(fps)
            .setWidthMargin(widthMargin)
            .setHeightMargin(heightMargin)
            .build()

    @Test
    fun `resolution enum maps to pixels`() {
        assertEquals(
            AapVideoConfig.Size(800, 480),
            AapVideoConfig.sizeOf(config(VideoCodecResolutionType.VIDEO_800x480)),
        )
        assertEquals(
            AapVideoConfig.Size(1280, 720),
            AapVideoConfig.sizeOf(config(VideoCodecResolutionType.VIDEO_1280x720)),
        )
        assertEquals(
            AapVideoConfig.Size(1920, 1080),
            AapVideoConfig.sizeOf(config(VideoCodecResolutionType.VIDEO_1920x1080)),
        )
        assertEquals(
            AapVideoConfig.Size(1080, 1920),
            AapVideoConfig.sizeOf(config(VideoCodecResolutionType.VIDEO_1080x1920)),
        )
    }

    @Test
    fun `unknown resolution yields null instead of zero`() {
        val bare = VideoConfiguration.newBuilder().build()
        assertNull(AapVideoConfig.sizeOf(bare))
    }

    @Test
    fun `usable content size subtracts head unit margins from negotiated frame`() {
        val config = config(
            VideoCodecResolutionType.VIDEO_1920x1080,
            fps = VideoFrameRateType.VIDEO_FPS_60,
            widthMargin = 508,
            heightMargin = 426,
        )
        assertEquals(AapVideoConfig.Size(1920, 1080), AapVideoConfig.sizeOf(config))
        assertEquals(AapVideoConfig.Size(1412, 654), AapVideoConfig.usableContentSize(config))
    }

    @Test
    fun `request size follows the effective area when it is enabled`() {
        val config = config(
            VideoCodecResolutionType.VIDEO_1920x1080,
            fps = VideoFrameRateType.VIDEO_FPS_60,
            widthMargin = 508,
            heightMargin = 426,
        )
        // 按有效区申请：CarLife 的 UI 按 1412×654 排版，AA 侧 1:1 放回内容矩形
        assertEquals(AapVideoConfig.Size(1412, 654), AapVideoConfig.requestSize(config, effective = true))
        // 关掉即历史行为：申请整帧，源帧与画布同尺寸、可以直通不重编码
        assertEquals(AapVideoConfig.Size(1920, 1080), AapVideoConfig.requestSize(config, effective = false))
    }

    @Test
    fun `request size is the frame when the head unit declares no margins`() {
        val config = config(VideoCodecResolutionType.VIDEO_1280x720)
        // 边距为 0 的车机，两种口径完全等价——新开关对它们逐字节无影响
        assertEquals(AapVideoConfig.Size(1280, 720), AapVideoConfig.requestSize(config, effective = true))
        assertEquals(AapVideoConfig.Size(1280, 720), AapVideoConfig.requestSize(config, effective = false))
    }

    @Test
    fun `request size falls back to the frame when margins eat the whole area`() {
        val config = config(
            VideoCodecResolutionType.VIDEO_800x480,
            widthMargin = 900,
            heightMargin = 600,
        )
        // 有效区算出来是负数/0：不能拿非法尺寸去申请编码器，回落整帧
        assertEquals(AapVideoConfig.Size(800, 480), AapVideoConfig.requestSize(config, effective = true))
    }

    @Test
    fun `request size ignores an unknown resolution instead of returning zero`() {
        assertNull(AapVideoConfig.requestSize(VideoConfiguration.newBuilder().build(), effective = true))
    }

    @Test
    fun `frame rate enum 2 is 30fps and everything else is 60`() {        assertEquals(30, AapVideoConfig.fpsOf(config(VideoCodecResolutionType.VIDEO_1280x720, VideoFrameRateType.VIDEO_FPS_30)))
        assertEquals(60, AapVideoConfig.fpsOf(config(VideoCodecResolutionType.VIDEO_1280x720, VideoFrameRateType.VIDEO_FPS_60)))
    }

    @Test
    fun `choose follows head unit preference order`() {
        val configs =
            listOf(
                config(VideoCodecResolutionType.VIDEO_800x480),
                config(VideoCodecResolutionType.VIDEO_1280x720),
                config(VideoCodecResolutionType.VIDEO_1920x1080),
            )
        // 车机首选 1920×1080：不能被「1280×720 更省」的直觉压掉（奥迪 MIB3 实证）
        assertEquals(2, AapVideoConfig.choose(configs, preferred = listOf(2, 1)))
        assertEquals(1, AapVideoConfig.choose(configs, preferred = listOf(1, 2)))
    }

    @Test
    fun `choose skips resolutions CarLife cannot encode`() {
        val configs =
            listOf(
                config(VideoCodecResolutionType.VIDEO_3840x2160),
                config(VideoCodecResolutionType.VIDEO_1080x1920),
                config(VideoCodecResolutionType.VIDEO_1920x1080),
            )
        // 4K 超引擎白名单、竖屏与 CarLife 横屏 UI 不匹配 → 落到 1920×1080
        assertEquals(2, AapVideoConfig.choose(configs, preferred = listOf(0, 1, 2)))
    }

    @Test
    fun `choose falls back to first preferred when nothing fits`() {
        val configs = listOf(config(VideoCodecResolutionType.VIDEO_3840x2160))
        assertEquals(0, AapVideoConfig.choose(configs, preferred = listOf(0)))
        // preferred 为空也不能越界
        assertEquals(0, AapVideoConfig.choose(configs, preferred = emptyList()))
    }

    @Test
    fun `describe carries pixels fps margins and density`() {
        val described =
            AapVideoConfig.describe(
                VideoConfiguration.newBuilder()
                    .setCodecResolution(VideoCodecResolutionType.VIDEO_1920x1080)
                    .setFrameRate(VideoFrameRateType.VIDEO_FPS_60)
                    .setWidthMargin(0)
                    .setHeightMargin(128)
                    .setDensity(240)
                    .build(),
            )
        assertEquals("1920×1080@60 边距 0×128 密度 240", described)
    }
}
