package io.github.shaonialife.carptocar.buick

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 别克 B233 身份判定的锁定测试（含既有 mock 身份不误触）。 */
class B233IdentityTest {

    @Test
    fun `三重标记齐备则判定为 B233`() {
        assertTrue(B233Identity.confirmsB233("Buick B233 SAIC General Motors"))
    }

    @Test
    fun `大小写不敏感`() {
        assertTrue(B233Identity.confirmsB233("BUICK E2LB saic general motors"))
    }

    @Test
    fun `model 标记用 e2lb 也可以`() {
        assertTrue(B233Identity.confirmsB233("buick e2lb saic general motors"))
    }

    @Test
    fun `缺厂商标记 saic general motors 则不判`() {
        assertFalse(B233Identity.confirmsB233("Buick B233 Wireless CarPlay"))
    }

    @Test
    fun `缺厂商标记 buick 则不判`() {
        assertFalse(B233Identity.confirmsB233("SAIC General Motors B233"))
    }

    @Test
    fun `缺 model 标记则不判`() {
        assertFalse(B233Identity.confirmsB233("buick saic general motors infinity"))
    }

    @Test
    fun `null 与空白不判`() {
        assertFalse(B233Identity.confirmsB233(null))
        assertFalse(B233Identity.confirmsB233(""))
        assertFalse(B233Identity.confirmsB233("   "))
    }

    @Test
    fun `单测 mock 身份不误触 B233`() {
        val mockIdentity = "MockCarPlay MU-1 Cinemo Mock Manufacturer"
        assertFalse(B233Identity.confirmsB233(mockIdentity))
        assertFalse(B233Identity.confirmsB233("mockcarplay mu-1 cinemo mock manufacturer"))
    }
}
