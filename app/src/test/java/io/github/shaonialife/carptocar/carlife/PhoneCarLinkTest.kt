package io.github.shaonialife.carptocar.carlife

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 手机车联入口识别回归（2026-12-22 借鉴 hypercar）。
 *
 * 只测纯逻辑：给定「哪些路由能拉起 / 哪些包装了」，验证识别结果。
 * Android 层的 Activity 三要素校验不在 JVM 单测覆盖（PackageManager 是空壳）。
 */
class PhoneCarLinkTest {

    @Test
    fun 识别荣耀系统车联为可拉起且优先() {
        val d =
            PhoneCarLink.detect(
                manufacturer = "HONOR",
                canOpen = { it.packageName == "com.hihonor.auto" },
                isInstalled = { it == PhoneCarLink.Engine.HONOR },
            )
        assertEquals(PhoneCarLink.Source.HONOR_SYSTEM, d.recommended)
        assertTrue(d.launchable.contains(PhoneCarLink.Source.HONOR_SYSTEM))
        assertFalse(d.isEmpty)
    }

    @Test
    fun 小米CarWith与OppoCarPlus按路由识别() {
        val d =
            PhoneCarLink.detect(
                manufacturer = "Xiaomi",
                canOpen = {
                    it.packageName == "com.miui.carlink" || it.packageName == "com.oplus.ocar"
                },
                isInstalled = { false },
            )
        assertEquals(
            listOf(PhoneCarLink.Source.XIAOMI_CARWITH, PhoneCarLink.Source.OPPO_CARPLUS),
            d.launchable,
        )
        assertEquals(PhoneCarLink.Source.XIAOMI_CARWITH, d.recommended)
    }

    @Test
    fun 装了引擎但入口不可拉起只标installedOnly不自动拉起() {
        val d =
            PhoneCarLink.detect(
                manufacturer = "HONOR",
                canOpen = { false },
                isInstalled = { it == PhoneCarLink.Engine.HONOR },
            )
        assertTrue(d.launchable.isEmpty())
        assertNull(d.recommended)
        assertTrue(d.installedOnly.contains(PhoneCarLink.Source.HONOR_SYSTEM))
    }

    @Test
    fun 未识别手机返回空不猜路由() {
        val d =
            PhoneCarLink.detect(
                manufacturer = "UnknownBrand",
                canOpen = { false },
                isInstalled = { false },
            )
        assertTrue(d.isEmpty)
        assertNull(d.recommended)
    }

    @Test
    fun 同一方式多条路由只记一次() {
        // 荣耀有两条路由（带/不带 activityName），都命中时只应记一个 source。
        val d =
            PhoneCarLink.detect(
                manufacturer = "HONOR",
                canOpen = { it.packageName == "com.hihonor.auto" },
                isInstalled = { false },
            )
        assertEquals(1, d.launchable.size)
        assertEquals(PhoneCarLink.Source.HONOR_SYSTEM, d.launchable.single())
    }

    @Test
    fun 可拉起优先于installedOnly不重复列出() {
        val d =
            PhoneCarLink.detect(
                manufacturer = "HONOR",
                canOpen = { it.packageName == "com.hihonor.auto" },
                isInstalled = { it == PhoneCarLink.Engine.HONOR || it == PhoneCarLink.Engine.BAIDU },
            )
        assertTrue(d.installedOnly.isEmpty())
        assertTrue(d.launchable.contains(PhoneCarLink.Source.HONOR_SYSTEM))
    }
}
