package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale
import com.ezylang.evalex.Expression

class ViewFormulaPrecisionTest {
    @Test fun explicitFinalRound() {
        assertEquals(1, ViewFormulaPrecision.digits("round(a,1)"))
        assertEquals(1, ViewFormulaPrecision.digits(" ROUND(a * 0.621371, 1) "))
        assertEquals(2, ViewFormulaPrecision.digits("round(max(a, 0),2)"))
        assertEquals(0, ViewFormulaPrecision.digits("round(a,0)"))
        assertNull(ViewFormulaPrecision.digits("round(a,1) * 2"))
        assertNull(ViewFormulaPrecision.digits("a * 0.621371"))
        assertNull(ViewFormulaPrecision.digits("round(a,3)"))
        assertNull(ViewFormulaPrecision.digits("round(a,1)+round(a,1)"))
    }

    @Test fun rangeLimitRetainsConfiguredPrecision() {
        val formatter = ViewFormulaPrecision.formatter(1, Locale.US)
        assertEquals("99", formatter.format(ViewRange.bound(250.4, 0, 99)))
        assertEquals("21.7", formatter.format(ViewRange.bound(21.66, 0, 99)))
        assertEquals("-5", formatter.format(ViewRange.bound(-8.3, -5, 99)))
    }

    @Test fun viewFormattingRetainsOneDecimal() {
        val formatter = ViewFormulaPrecision.formatter(1, Locale.US)
        val converted = Expression("round(a,1)").with("a", 23.46).evaluate().numberValue
        assertEquals("23.5", formatter.format(converted))
        assertEquals("23.5", formatter.format(23.46))
        assertEquals("23", formatter.format(23.0))
        assertEquals("-23.5", formatter.format(-23.46))
        assertEquals("1,234.5", formatter.format(1234.46))
        assertEquals("23,5", ViewFormulaPrecision.formatter(1, Locale.GERMANY).format(23.46))
    }
}
