package net.prototux.aare.aap.host

/**
 * 16-bit PCM 重采样 / 声道数转换（纯 JVM，无 Android 依赖）。
 *
 * CarLife 劫持出的 PCM 固定 48 kHz（媒体立体声 / 导航单声道），而 AA 车机在
 * 服务发现里协商的 [targetRate]/[targetChannels] 可能是 16k/44.1k/32k、单或双声道。
 * AARE 的 AudioChannel.sendPcm 不解释采样率，只把字节透传并让车机按协商 config 播放，
 * 所以必须在送入前把 PCM 转成协商档位，否则车机按错误速率播放会变调/变速。
 *
 * 算法：线性插值（对语音/音乐足够，避免引入第三方 DSP 依赖）。逐帧独立、无状态，
 * 与 CarLife 每帧独立投递的语义一致；帧边界处不跨帧插值，代价是极小的时间不连续，
 * 但换来了"会话重启/丢帧后不需要重置内部状态"的确定性。
 */
object PcmResampler {
    /**
     * 把 [src]（16-bit little-endian PCM，交错声道）从 [srcRate]/[srcChannels] 转成
     * [targetRate]/[targetChannels]。无需转换时原样返回 [src]（零拷贝）。
     *
     * @param src 源 PCM，长度必须是 2 * srcChannels 的整数倍
     * @return 转换后的 PCM，长度 = round(srcFrames * targetRate/srcRate) * targetChannels * 2
     */
    fun convert(
        src: ByteArray,
        srcRate: Int,
        srcChannels: Int,
        targetRate: Int,
        targetChannels: Int,
    ): ByteArray {
        if (srcRate <= 0 || srcChannels <= 0 || targetRate <= 0 || targetChannels <= 0) return src
        val frameBytes = srcChannels * 2
        if (src.isEmpty() || src.size % frameBytes != 0) return src
        if (srcRate == targetRate && srcChannels == targetChannels) return src

        val srcFrames = src.size / frameBytes
        val outFrames = (srcFrames.toLong() * targetRate / srcRate).toInt().coerceAtLeast(1)
        val out = ByteArray(outFrames * targetChannels * 2)

        for (i in 0 until outFrames) {
            // 目标帧 i 对应的源帧位置（线性插值取相邻两帧）。
            val pos = i.toDouble() * srcRate / targetRate
            val i0 = pos.toInt().coerceIn(0, srcFrames - 1)
            val i1 = (i0 + 1).coerceAtMost(srcFrames - 1)
            val frac = pos - i0
            if (targetChannels == 1) {
                // 降单声道：左右取平均。
                val s0 = sampleMono(src, i0, srcChannels)
                val s1 = sampleMono(src, i1, srcChannels)
                val v = (s0 + (s1 - s0) * frac).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                write16(out, i * 2, v)
                continue
            }
            for (ch in 0 until targetChannels) {
                // 立体声目标：ch=0 左、ch=1 右；单声道源复制到两声道。
                val s0 = sample(src, i0, ch, srcChannels)
                val s1 = sample(src, i1, ch, srcChannels)
                val v = (s0 + (s1 - s0) * frac).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                write16(out, (i * targetChannels + ch) * 2, v)
            }
        }
        return out
    }

    private fun write16(out: ByteArray, off: Int, v: Int) {
        out[off] = (v and 0xff).toByte()
        out[off + 1] = ((v shr 8) and 0xff).toByte()
    }

    /** 取源帧 frame、目标声道 ch 的采样值；降混时左右取平均。 */
    private fun sample(src: ByteArray, frame: Int, ch: Int, srcChannels: Int): Int {
        val base = frame * srcChannels * 2
        return if (srcChannels == 1) {
            le16(src, base)
        } else if (ch == 0) {
            le16(src, base)
        } else {
            // 双声道目标：ch=1 取右声道。单声道源时两个目标声道都会走 le16(base)（上面 ch=0 分支
            // 不适用 ch=1），这里对 srcChannels==1 已在上面处理，所以此处源必为双声道。
            le16(src, base + 2)
        }
    }

    /** 单声道目标时的降混：左右平均；由 [convert] 在 targetChannels==1 时调用。 */
    private fun sampleMono(src: ByteArray, frame: Int, srcChannels: Int): Int =
        if (srcChannels == 1) le16(src, frame * 2)
        else {
            val b = frame * srcChannels * 2
            ((le16(src, b).toLong() + le16(src, b + 2).toLong()) / 2).toInt()
        }

    private fun le16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xff) or ((b[off + 1].toInt() and 0xff) shl 8)
}
