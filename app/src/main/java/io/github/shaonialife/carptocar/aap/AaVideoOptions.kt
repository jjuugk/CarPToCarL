package io.github.shaonialife.carptocar.aap

import android.content.Context

/**
 * Read once per video session: toggling settings never mutates a running codec.
 *
 * 只剩一项本地彩条测试。转码、抓帧、每帧重复头、强制档位、按车机边距摆位、
 * High Profile、焦点重试补 IDR、GOP 重放、首帧占位彩条均已移除。
 */
internal data class AaVideoOptions(
    /** 本地彩条测试图：不接 CarLife 源，直接产出一条合法 Baseline 码流。 */
    val testPattern: Boolean,
) {
    companion object {
        private const val KEY_TEST_PATTERN = "test_pattern"

        fun read(context: Context): AaVideoOptions =
            AaVideoOptions(
                context.getSharedPreferences("aa_video", Context.MODE_PRIVATE)
                    .getBoolean(KEY_TEST_PATTERN, false),
            )

        fun set(
            context: Context,
            key: String,
            enabled: Boolean,
        ) {
            require(key == KEY_TEST_PATTERN)
            context
                .getSharedPreferences("aa_video", Context.MODE_PRIVATE)
                .edit()
                .putBoolean(key, enabled)
                .apply()
        }
    }
}
