package io.github.shaonialife.carptocar.buick

/**
 * 别克 B233（E5 平台）身份判定。
 *
 * B233 的 iAP2 行为与通用 Cinemo 路径有系统性差异：不收 0x5702、0x4301 需要
 * 双 group 的 0x4300 报文体、MFi 严格 32B 挑战、0x4300 之后有静默窗口——必须在
 * MFi 交换**之前**识别出来并走专用建链。
 *
 * 判定规则（全部小写比对）：
 * - [IDENTITY_MARKERS] 两项都要命中（厂商族）
 * - [MODEL_MARKERS] 至少一项命中（具体机型）
 *
 * 单测的 mock 身份（`MockCarPlay` / `Cinemo Mock Manufacturer`）不含这些标记，
 * 不会误触 B233 路径。
 */
object B233Identity {
    private val IDENTITY_MARKERS = listOf("buick", "saic general motors")
    private val MODEL_MARKERS = listOf("b233", "e2lb")

    /**
     * 当前会话是否已确认对端为别克 B233（由 [io.github.shaonialife.carptocar.carplay.iap2.Iap2SenderSession]
     * 在 0x1D01 识别点覆盖写入，每轮开头先清零）。
     *
     * 供 AirPlay/视频/资源层做 B233 专属默认值（等比居中视口、让屏保留流），避免改动
     * 其它已通车型的默认报文。
     */
    @Volatile
    var sessionConfirmed: Boolean = false

    /** 身份文本（name/model/manufacturer 拼接）是否确认是别克 B233。 */
    fun confirmsB233(identityText: String?): Boolean {
        if (identityText.isNullOrBlank()) return false
        val text = identityText.lowercase()
        return IDENTITY_MARKERS.all { text.contains(it) } && MODEL_MARKERS.any { text.contains(it) }
    }
}
