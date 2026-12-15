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

    @Test fun roundingIsPreservedAtEveryIntermediateStep() {
        val smoother = VirtualPidSmoother(2000L)
        val formatter = ViewFormulaPrecision.formatter(1, Locale.US)
        smoother.accept(21.3, 1000L)
        smoother.accept(22.7, 1000L)
        assertEquals("21.3", formatter.format(smoother.valueAt(1000L)!!))
        assertEquals("21.6", formatter.format(smoother.valueAt(1450L)!!))
        assertEquals("22", formatter.format(smoother.valueAt(2000L)!!))
        assertEquals("22.4", formatter.format(smoother.valueAt(2550L)!!))
        assertEquals("22.7", formatter.format(smoother.valueAt(3000L)!!))
        // The underlying interpolated value must retain full precision.
        assertEquals(21.65, smoother.valueAt(1500L)!!, 0.000001)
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
