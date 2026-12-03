package com.aatorque.stats

import org.junit.Assert.assertEquals
import org.junit.Test

class GaugeScaleTest {
    @Test fun independentGaugeSettingsRoundTrip() {
        val first = com.aatorque.datastore.Display.newBuilder().setPid("same")
            .setScaleTickCount(11).setScaleLabelCount(6).build()
        val second = first.toBuilder().setScaleTickCount(21).setScaleLabelCount(5).build()
        val horizontal = first.toBuilder().setScaleTickCount(7).setScaleLabelCount(4).build()
        val saved = com.aatorque.datastore.UserPreference.newBuilder()
            .addScreens(com.aatorque.datastore.Screen.newBuilder().addGauges(first)
                .addGauges(second).setHorizontalGauge(horizontal)).build()
        val restored = com.aatorque.datastore.UserPreference.parseFrom(saved.toByteArray()).getScreens(0)
        assertEquals(GaugeScaleSettings.Counts(11, 6), GaugeScaleSettings.read(restored.getGauges(0), true))
        assertEquals(GaugeScaleSettings.Counts(21, 5), GaugeScaleSettings.read(restored.getGauges(1), true))
        assertEquals(GaugeScaleSettings.Counts(7, 4), GaugeScaleSettings.read(restored.horizontalGauge, false))
        assertEquals(GaugeScaleSettings.Counts(11, 3), GaugeScaleSettings.read(com.aatorque.datastore.Display.getDefaultInstance(), true))
        assertEquals(GaugeScaleSettings.Counts(11, 6), GaugeScaleSettings.read(com.aatorque.datastore.Display.getDefaultInstance(), false))
    }

    @Test fun roundedLabelsDoNotChangeScale() {
        val locale = java.util.Locale.US
        val precision = GaugeScale.labelPrecision(0.0, 500.0, 4)
        assertEquals(0, precision)
        assertEquals("167", GaugeScale.formatLabel(500.0 / 3.0, locale, precision))
        assertEquals("333", GaugeScale.formatLabel(1000.0 / 3.0, locale, precision))
        assertEquals("0", GaugeScale.formatLabel(-0.000001, locale, precision))
        assertEquals("0.2", GaugeScale.formatLabel(0.166666, locale, GaugeScale.labelPrecision(0.0, 1.0, 7)))
        assertEquals(1, GaugeScale.labelPrecision(-0.5, 2.0, 3))
    }

    @Test fun defaultRoundLabels() {
        assertEquals(listOf(0, 5, 10), GaugeScale.labelIndices(11, 3))
    }
    @Test fun defaultHorizontalLabels() {
        assertEquals(listOf(0, 2, 4, 6, 8, 10), GaugeScale.labelIndices(11, 6))
    }
    @Test fun zeroCrossingRequiresOddAlignedLabels() {
        assertEquals(listOf(3, 5, 7, 9, 11), GaugeScale.labelCounts(11, true))
        assertEquals(listOf(0, 5, 10, 15, 20), GaugeScale.labelIndices(21, 5, true))
        assertEquals(listOf(0, 3, 5, 7, 10), GaugeScale.labelIndices(11, 5, true))
        assertEquals(listOf(0, 2, 3, 5, 7, 8, 10), GaugeScale.labelIndices(11, 7, true))
        assertEquals(7, GaugeScale.compatibleLabels(11, 6, true))
    }
    @Test fun everyCrossingLabelCountIncludesAlignedEndpointsAndZero() {
        for (ticks in GaugeScale.tickCounts) {
            for (labels in GaugeScale.labelCounts(ticks, true)) {
                val indices = GaugeScale.labelIndices(ticks, labels, true)
                assertEquals(labels, indices.size)
                assertEquals(indices, indices.distinct().sorted())
                assertEquals(0, indices.first())
                assertEquals(ticks - 1, indices.last())
                assertEquals((ticks - 1) / 2, indices[labels / 2])
                assertEquals(indices, indices.asReversed().map { ticks - 1 - it })
                assertEquals(0.0, GaugeScale.valueAt(indices[labels / 2].toDouble() / (ticks - 1), -20.0, 60.0), 0.0)
            }
        }
    }

    @Test fun crossingChoicesSurviveDisplayRoundTrip() {
        val display = com.aatorque.datastore.Display.newBuilder()
            .setMinValue(-20).setMaxValue(60)
            .setScaleTickCount(11).setScaleLabelCount(7).build()
        val restored = com.aatorque.datastore.Display.parseFrom(display.toByteArray())
        assertEquals(GaugeScaleSettings.Counts(11, 7), GaugeScaleSettings.read(restored, true))
        assertEquals(GaugeScaleSettings.Counts(11, 7), GaugeScaleSettings.read(restored, false))
        val horizontalOverride = restored.toBuilder().setMinValue(0)
            .setHorizontalMinValue(-0.5).setHorizontalMaxValue(2.0).build()
        assertEquals(GaugeScaleSettings.Counts(11, 7), GaugeScaleSettings.read(horizontalOverride, false))
        assertEquals(1, GaugeScale.labelPrecision(-0.5, 2.0, 7, 11))
        assertEquals(2, GaugeScale.labelPrecision(-0.05, 2.0, 7, 11))
    }

    @Test fun asymmetricZeroCrossing() {
        assertEquals(0.5, GaugeScale.fraction(0.0, -50.0, 100.0), 1e-9)
        assertEquals(0.25, GaugeScale.fraction(-25.0, -50.0, 100.0), 1e-9)
        assertEquals(0.75, GaugeScale.fraction(50.0, -50.0, 100.0), 1e-9)
        for (i in 0..20) {
            val f = i / 20.0
            assertEquals(f, GaugeScale.fraction(GaugeScale.valueAt(f, -50.0, 100.0), -50.0, 100.0), 1e-9)
        }
    }
}
