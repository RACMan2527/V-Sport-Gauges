package com.aatorque.stats;

import org.junit.Test;
import static org.junit.Assert.*;

public class ElevationAverageTest {
    private static void sample(ElevationAverage average, long time, double metres) {
        assertTrue(average.add(time, 100000L + time, metres, time));
    }

    private static ElevationAverage ready() {
        ElevationAverage average = new ElevationAverage();
        sample(average, 1000, 10);
        sample(average, 2000, 20);
        sample(average, 3000, 30);
        return average;
    }

    @Test public void requiresThreeDistinctSamples() {
        ElevationAverage average = new ElevationAverage();
        sample(average, 1000, 10);
        sample(average, 2000, 20);
        assertNull(average.value(2000));
        assertFalse(average.add(2000, 102000, 99, 2001));
        assertFalse(average.add(2500, 102500, 99, 2500));
        assertFalse(average.add(3000, 102000, 99, 3000));
        assertNull(average.value(3000));
        sample(average, 3000, 30);
        assertEquals(20.0, average.value(3000), 0.0001);
    }

    @Test public void fiveSecondWindowRollsByElapsedTime() {
        ElevationAverage average = ready();
        sample(average, 4000, 40);
        sample(average, 5000, 50);
        sample(average, 6000, 60);
        assertEquals(5, average.size());
        assertEquals(40.0, average.value(6000), 0.0001);
    }

    @Test public void rejectedCallbacksDoNotBlankOrExtendEstimate() {
        ElevationAverage average = ready();
        assertFalse(average.add(3000, 103000, 30, 4000));
        assertFalse(average.add(4000, 104000, Double.NaN, 4000));
        assertEquals(20.0, average.value(4000), 0.0001);
        assertEquals(ElevationAverage.State.VALID, average.state(6499));
        assertEquals(ElevationAverage.State.RETAINED, average.state(6500));
        assertEquals(11500L, average.nextTransitionDelay(6500));
        assertEquals(20.0, average.value(17999), 0.0001);
        assertEquals(ElevationAverage.State.UNAVAILABLE, average.state(18000));
        assertNull(average.value(18000));
        assertEquals(-1L, average.nextTransitionDelay(18000));
    }

    @Test public void intermittentSamplesRecoverWithoutFlashing() {
        ElevationAverage average = ready();
        assertEquals(20.0, average.value(7500), 0.0001);
        sample(average, 8000, 50);
        assertEquals(20.0, average.value(8000), 0.0001);
        sample(average, 10000, 60);
        assertEquals(20.0, average.value(10000), 0.0001);
        sample(average, 12000, 70);
        assertEquals(60.0, average.value(12000), 0.0001);
        assertEquals(ElevationAverage.State.VALID, average.state(12000));
        assertEquals(3500L, average.nextTransitionDelay(12000));
        assertEquals(ElevationAverage.State.RETAINED, average.state(15500));
        assertNull(average.value(27000));
    }

    @Test public void silenceExpiresWithoutMoreCallbacks() {
        ElevationAverage average = ready();
        assertEquals(3500L, average.nextTransitionDelay(3000));
        assertEquals(11500L, average.nextTransitionDelay(6500));
        assertNull(average.value(18000));
        assertEquals(0, average.size());
        assertEquals(-1L, average.nextTransitionDelay(18000));
    }

    @Test public void duplicateAfterWindowAndStaleFixCannotResurrectValue() {
        ElevationAverage average = ready();
        assertNull(average.value(18000));
        assertFalse(average.add(3000, 103000, 90, 18000));
        assertFalse(average.add(10000, 110000, 90, 18000));
        assertFalse(average.add(19000, 119000, 90, 18000));
        sample(average, 18000, -3);
        sample(average, 19000, -6);
        assertNull(average.value(19000));
        sample(average, 20000, -9);
        assertEquals(-6.0, average.value(20000), 0.0001);
    }

    @Test public void explicitResetClearsRetainedValueAndSampleHistory() {
        ElevationAverage average = ready();
        average.clear();
        assertNull(average.value(3001));
        assertEquals(0, average.size());
        assertEquals(-1L, average.nextTransitionDelay(3001));
        sample(average, 4000, 5);
        assertNull(average.value(4000));
    }
}
