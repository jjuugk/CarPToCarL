package io.github.shaonialife.carptocar.carplay.media.audio

import io.github.shaonialife.carptocar.carplay.media.audio.AudioSender

/** 音频负载编码方式：决定采集后如何打包 RTP。 */
enum class AudioCodec {
    /** 裸 PCM（大端 s16），type=100 通路。 */
    PCM,

    /** AAC-LC 裸帧（无 ADTS/AU 头），type=102 通路。 */
    AAC_LC,

    /** Opus 裸帧（RFC 6716，每帧 20ms / 960 采样），type=101 AltAudio 通路。 */
    OPUS,
}

/**
 * 一次可选的音频档位：流类型 + `audioType` + 格式位 + 采样率 + 延迟 + 编码方式。
 *
 * 为什么需要「档位」（2026-10-20 Honda HFT / Alpine 8A250-30A 实测结论）：
 * 车机 `/info` 的 `audioFormats` 是 **按 (type, audioType) 分档声明各自位图** 的，
 * 不同车机真正的「媒体音频通路」落在不同档上：
 *  - 奥迪等：`type=100 media` + PCM 48k/44.1k 即可播放（作者 2026-10-17 打通）；
 *  - 本台 Honda：`type=100 media` 只声明 PCM 44.1k，SETUP 回 200、给 dataPort、
 *    但 `controlPort=0`、应答只有 3 个字段，车机 `/feedback` 里该流 `sampleTime`
 *    始终为 0（一个样本都没消费），约 6.5s 后车机把整条会话拆掉；
 *    而它真正的媒体通路是 **`type=102`（MainHighAudio）+ `media` + AAC-LC 44.1k**
 *    （`0x400000`，bit22）——真 iPhone 的媒体音频就走这条。
 *
 * 所以候选必须是**跨流类型、跨编码**的多档，失败一档换下一档，并把结论按车机
 * 持久化（[AudioProfileMemory]）。
 */
data class AudioProfile(
    /** audioType 原值（media / compatibility / default …），SETUP 里原样回给车机。 */
    val audioType: String,
    /** 音频格式位（catplay `AudioFormat`：PCM48k=1<<15、PCM44.1k=1<<11、AAC-LC44.1k=1<<22）。 */
    val formatBit: Long,
    /** 与 [formatBit] 对应的采集采样率——`AudioSender` 必须用同一值采集。 */
    val sampleRate: Int,
    /** SETUP 的 audioLatencyMs。 */
    val latencyMs: Long,
    /** RTP 流类型：100=MainAudio（PCM 通路）、102=MainHighAudio（AAC-LC 通路）。 */
    val streamType: Long = 100L,
    /** 负载编码方式。 */
    val codec: AudioCodec = AudioCodec.PCM,
    /**
     * true = **麦克风上行流**（车机 → 手机），SETUP 里 `input=true`。
     *
     * 通话要成对两条流：下行（对方声音 → 车机喇叭）与上行（车机麦克风 → 手机）。
     * 上行流我们只**收**不推，所以 [codec]/[sampleRate] 描述的是接收格式。
     * 媒体音频永远只有下行（isInput=false），这是它与通话档的结构性差异。
     */
    val isInput: Boolean = false,
    /**
     * 车机 `/info` 对这一档 `(type, audioType)` 声明的 **`audioInputFormats` 位图**。
     *
     * 麦克风上行端口能不能挂在这条流上，唯一的判据是它——**不是 `audioType` 的名字**。
     * 两处实车把它分得很清楚：
     *  - 宝马 G38 `type=102 media`：`input=0x0`，我们往这条流塞 `dataPort` 后车机关通道、
     *    整机重启（2026-11-09）；
     *  - 奥迪 MIB3H（3874/3873）走 `type=100 media`，audioType 同样叫 media，但它自己
     *    声明了输入位——按名字判会把它一起误杀。
     *
     * `null` = `/info` 没给这一档（或没拿到 /info），此时保守不声明。
     */
    val inputFormats: Long? = null,
    /**
     * 该档的声道数：1 = 单声道，2 = 立体声（默认）。
     *
     * 为什么要有（1.2.72）：`101 AltAudio / default` 上，奥迪 MIB3 只声明**单声道** PCM
     * （`0x40004400`：bit14 = PCM48k mono + bit10 = PCM44.1k mono + bit30 = Opus48k mono）。
     * 发送端固定发立体声就永远挑不到那一档——导航播报也就没有通路。车机按 SETUP 里的
     * 格式位解码，所以这里必须与位图逐位对应。
     *
     * 放在**参数表末尾**是刻意的：`audioCandidates` 里有一处按位置传前四个参数的构造，
     * 插在中间会把 latencyMs 挤歪（编译期就炸，但没必要让人踩一次）。
     */
    val channels: Int = 2,
) {
    /**
     * 这一档有没有麦克风输入能力：`null` 未知、`false` 车机明确说没有、`true` 有。
     *
     * 判据只认车机自己写的这张能力表；`media` 这个名字既不是必要条件也不是充分条件。
     */
    val micInputDeclared: Boolean?
        get() = inputFormats?.let { it != 0L }

    /**
     * 持久化记忆的键（含流类型与编码：同一 audioType/格式 在不同通路上完全不同）。
     *
     * 下行档**不带后缀**：旧版本写下的媒体档记忆（`2026-10-19` 起的踩雷名单）必须继续有效，
     * 加后缀等于把整份历史作废。上行档才追加 `|in` 区分。
     */
    val key: String
        get() = "$streamType|${audioType.lowercase()}|$formatBit|${codec.name}" + if (isInput) "|in" else ""

    /** 日志用短标签（上行带 ↑ 前缀，一眼区分收发方向）。 */
    val label: String
        get() =
            "${if (isInput) "↑" else ""}t$streamType/$audioType/0x${formatBit.toString(16)}" +
                "(${sampleRate}Hz,${if (channels == 1) "单声道" else "立体声"},${codec.name},$latencyMs ms)"
}
