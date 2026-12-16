package io.github.shaonialife.carptocar.aap

import android.view.KeyEvent
import io.github.shaonialife.carptocar.carlife.CarLifeProtocol.HardKey
import io.github.shaonialife.carptocar.protocol.SourceRouter

/**
 * Android Auto 车机按键 → CarLife 源事件的映射表（纯映射，不碰会话状态）。
 *
 * AA 的 `InputReport.keyEvent.keycode` 与 Android [KeyEvent] 同值，所以这里直接按
 * Android keycode 匹配。输出分三类，避免把所有键都塞进同一条通道：
 *  - [Kind.MEDIA]：播放/暂停走源侧既有播放意图路由（硬键通道对它不可靠）；
 *  - [Kind.VOICE]：语音键走 touch 通道的 VR_START / VR_STOP；
 *  - [Kind.HARD]：其余界面/旋钮键走 touch 通道的 0x68008（command 通道写出成功但引擎不处理）。
 *
 * 切歌（SEEK_ADD / SEEK_SUB）按车机真实按键映射，但已知 CarLife+ 引擎对该键
 * 「写出成功、无回执」（见 SourceRouter.sendMediaKey 注释）；保留映射供真车验证，
 * 不拿它当播放意图的门禁。
 */
object AapKeyMapper {
    enum class Kind { MEDIA, VOICE, HARD }

    data class Mapped(
        val kind: Kind,
        val hardKey: Int = 0,
    )

    fun map(keycode: Int): Mapped? =
        when (keycode) {
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_STOP,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            -> Mapped(Kind.MEDIA)
            KeyEvent.KEYCODE_VOICE_ASSIST -> Mapped(Kind.VOICE)
            // 奥迪 MIB3 等车机把方控语音键上报成 SEARCH(84) 而非标准的 VOICE_ASSIST(231)。
            // 兜底映射为语音键：标准 231 路径不变，84 只是补一条，已跑通车型不报 84 故不受影响。
            KeyEvent.KEYCODE_SEARCH -> Mapped(Kind.VOICE)
            KeyEvent.KEYCODE_HOME -> Mapped(Kind.HARD, HardKey.HOME)
            KeyEvent.KEYCODE_BACK -> Mapped(Kind.HARD, HardKey.KNOB_BACK)
            KeyEvent.KEYCODE_CALL -> Mapped(Kind.HARD, HardKey.PHONE_CALL)
            KeyEvent.KEYCODE_ENDCALL -> Mapped(Kind.HARD, HardKey.PHONE_END)
            KeyEvent.KEYCODE_DPAD_CENTER -> Mapped(Kind.HARD, HardKey.KNOB_OK)
            KeyEvent.KEYCODE_DPAD_LEFT -> Mapped(Kind.HARD, HardKey.MOVE_LEFT)
            KeyEvent.KEYCODE_DPAD_RIGHT -> Mapped(Kind.HARD, HardKey.MOVE_RIGHT)
            KeyEvent.KEYCODE_DPAD_UP -> Mapped(Kind.HARD, HardKey.MOVE_UP)
            KeyEvent.KEYCODE_DPAD_DOWN -> Mapped(Kind.HARD, HardKey.MOVE_DOWN)
            KeyEvent.KEYCODE_MEDIA_NEXT -> Mapped(Kind.HARD, HardKey.SEEK_ADD)
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> Mapped(Kind.HARD, HardKey.SEEK_SUB)
            else -> null
        }

    /** 旋钮相对事件：正 delta 顺时针，负 delta 逆时针；一次报多个格时上限 8 格。 */
    fun knobSteps(delta: Int): Pair<Int, Int>? {
        if (delta == 0) return null
        val key = if (delta > 0) HardKey.KNOB_CLOCKWISE else HardKey.KNOB_ANTI_CLOCKWISE
        return key to java.lang.Math.min(kotlin.math.abs(delta), 8)
    }
}
