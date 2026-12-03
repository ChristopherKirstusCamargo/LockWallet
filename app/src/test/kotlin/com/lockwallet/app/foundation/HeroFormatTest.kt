package com.lockwallet.app.foundation

import com.lockwallet.app.ui.AppLanguage
import com.lockwallet.app.ui.Compact
import com.lockwallet.app.ui.I18n
import com.lockwallet.app.ui.foundation.HeroFormat
import com.lockwallet.app.ui.foundation.heroPercent
import com.lockwallet.data.price.Fiat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

/** Hero number rules in every language: ≤ 2 decimals (truncated), "< 0,01" for dust, compact from one million. */
class HeroFormatTest {
    @After fun reset() { I18n.resetForTests(manual = "pt-BR"); Compact.enabled = true }

    private val values = listOf("0", "0.001", "0.004", "0.019", "1", "10.419", "1234.5", "999999.999", "1000000", "1259000000",
        "987654321098", "4200000000123.456789", "987654321098765432109876")

    @Test fun neverMoreThanTwoDecimalsAndPartsAreLossless() {
        for (lang in AppLanguage.entries) {
            I18n.resetForTests(manual = lang.tag)
            for (compact in listOf(true, false)) for (fiat in listOf(Fiat.BRL, Fiat.USD, Fiat.EUR)) for (v in values) {
                val t = HeroFormat.fiat(BigDecimal(v), fiat, compact)
                val p = HeroFormat.split(t)
                assertEquals("$lang $v", t, p.text)
                assertTrue("$lang $v '$t' shows ${HeroFormat.shownDecimals(t)} decimals", HeroFormat.shownDecimals(t) <= 2)
                assertFalse("$lang $v '$t' contains a line break", t.contains('\n'))
                if (compact) assertTrue("$lang $v '$t' too long for the hero", t.length <= 24)
            }
        }
    }

    @Test fun truncatesNeverRounds() {
        I18n.resetForTests(manual = "pt-BR")
        assertTrue(HeroFormat.fiat(BigDecimal("10.419"), Fiat.BRL).endsWith("10,41"))
        assertTrue(HeroFormat.fiat(BigDecimal("0.019"), Fiat.BRL).endsWith("0,01"))
        assertTrue(HeroFormat.fiat(BigDecimal("999999.999"), Fiat.BRL).endsWith("999.999,99"))
        assertTrue(HeroFormat.fiat(BigDecimal("1259999999"), Fiat.BRL).contains("1,25"))
        I18n.resetForTests(manual = "en")
        assertTrue(HeroFormat.fiat(BigDecimal("1259999999"), Fiat.USD).contains("1.25"))
    }

    @Test fun dustShowsLessThanOneCent() {
        for (lang in listOf("pt-BR", "en", "fr", "ar")) {
            I18n.resetForTests(manual = lang)
            val t = HeroFormat.fiat(BigDecimal("0.004"), Fiat.BRL)
            assertTrue("$lang '$t'", t.startsWith("<"))
            assertTrue("$lang '$t'", t.endsWith("01"))
            assertTrue(HeroFormat.sol(1L).startsWith("<"))
        }
    }

    @Test fun splitsCurrencyWholeFractionAndScaleWord() {
        I18n.resetForTests(manual = "pt-BR")
        val p = HeroFormat.split(HeroFormat.fiat(BigDecimal("1259000000"), Fiat.BRL))
        assertEquals("1", p.whole); assertEquals(",25", p.fraction); assertTrue(p.prefix.startsWith("R$")); assertEquals("\u00A0bi", p.suffix)
        val q = HeroFormat.split(HeroFormat.fiat(BigDecimal("1234.5"), Fiat.BRL))
        assertEquals("1.234", q.whole); assertEquals(",50", q.fraction)
        I18n.resetForTests(manual = "en")
        val r = HeroFormat.split(HeroFormat.fiat(BigDecimal("1234.5"), Fiat.USD))
        assertEquals("1,234", r.whole); assertEquals(".50", r.fraction)
        // Scientific form is never split.
        val s = HeroFormat.split(HeroFormat.fiat(BigDecimal("987654321098765432109876"), Fiat.USD))
        assertEquals("", s.fraction)
    }

    @Test fun percentUsesTheLanguageSeparatorAndTrueMinus() {
        I18n.resetForTests(manual = "pt-BR")
        assertEquals("+2,31%", heroPercent(BigDecimal("0.0231")))
        assertEquals("−0,40%", heroPercent(BigDecimal("-0.004")))
        assertEquals("0,00%", heroPercent(BigDecimal("0.00001")))
        I18n.resetForTests(manual = "en")
        assertEquals("+2.31%", heroPercent(BigDecimal("0.0231")))
    }
}
