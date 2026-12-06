package com.aatorque.stats;

import java.util.ArrayDeque;

/** Rolling mean of distinct, quality-checked MSL GPS fixes. Main-thread owned. */
final class ElevationAverage {
    private static final long WINDOW_MS = 15000L;
    private static final long MAX_GAP_MS = 3500L;
    private static final int MIN_SAMPLES = 5;
    private static final class Sample {
        final long time;
        final double metres;
        Sample(long time, double metres) { this.time = time; this.metres = metres; }
    }
    private final ArrayDeque<Sample> samples = new ArrayDeque<>();
    private long lastFix = -1L;
    private long lastNmea = -1L;
    void clear() { samples.clear(); lastFix = -1L; lastNmea = -1L; }
    int size() { return samples.size(); }
    Double add(long fixMs, long nmeaMs, double metres, long nowMs) {
        if (lastFix >= 0 && nowMs - lastFix > MAX_GAP_MS) clear();
        if (Double.isFinite(metres) && fixMs > lastFix && nmeaMs > lastNmea
                && (lastFix < 0 || fixMs - lastFix >= 900L)) {
            samples.addLast(new Sample(fixMs, metres));
            lastFix = fixMs;
            lastNmea = nmeaMs;
        }
        while (!samples.isEmpty() && nowMs - samples.peekFirst().time >= WINDOW_MS) samples.removeFirst();
        if (samples.size() < MIN_SAMPLES) return null;
        double sum = 0.0;
        for (Sample sample : samples) sum += sample.metres;
        return sum / samples.size();
    }
}
