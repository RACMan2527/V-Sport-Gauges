package com.aatorque.stats;

import java.util.ArrayDeque;

/** Rolling MSL average and independent display retention. Main-thread owned. */
final class ElevationAverage {
    private static final long WINDOW_MS = 5000L;
    private static final long FRESH_MS = 3500L;
    private static final long RETAIN_MS = 15000L;
    private static final int MIN_SAMPLES = 3;
    enum State { VALID, RETAINED, UNAVAILABLE }

    private static final class Sample {
        final long time;
        final double metres;
        Sample(long time, double metres) { this.time = time; this.metres = metres; }
    }
    private final ArrayDeque<Sample> samples = new ArrayDeque<>();
    private long lastFix = -1L;
    private long lastNmea = -1L;
    private long lastMeanFix = -1L;
    private Double lastMean;

    void clear() {
        samples.clear(); lastFix = -1L; lastNmea = -1L;
        lastMeanFix = -1L; lastMean = null;
    }
    int size() { return samples.size(); }

    private void prune(long nowMs) {
        while (!samples.isEmpty() && nowMs - samples.peekFirst().time >= WINDOW_MS) {
            samples.removeFirst();
        }
    }

    /** Only new, distinct quality-checked pairs may refresh the retained estimate. */
    boolean add(long fixMs, long nmeaMs, double metres, long nowMs) {
        prune(nowMs);
        if (!Double.isFinite(metres) || fixMs < 0 || nmeaMs <= 0
                || nowMs - fixMs < 0 || nowMs - fixMs > FRESH_MS
                || fixMs <= lastFix || nmeaMs <= lastNmea
                || (lastFix >= 0 && fixMs - lastFix < 900L)) return false;
        samples.addLast(new Sample(fixMs, metres));
        lastFix = fixMs;
        lastNmea = nmeaMs;
        if (samples.size() >= MIN_SAMPLES) {
            double sum = 0.0;
            for (Sample sample : samples) sum += sample.metres;
            lastMean = sum / samples.size();
            lastMeanFix = fixMs;
        }
        return true;
    }

    State state(long nowMs) {
        prune(nowMs);
        if (lastMean == null || nowMs - lastMeanFix >= RETAIN_MS) return State.UNAVAILABLE;
        return nowMs - lastMeanFix < FRESH_MS ? State.VALID : State.RETAINED;
    }

    Double value(long nowMs) {
        return state(nowMs) == State.UNAVAILABLE ? null : lastMean;
    }

    /** Next display-state boundary, anchored to the last actual averaged fix. */
    long nextTransitionDelay(long nowMs) {
        switch (state(nowMs)) {
            case VALID: return lastMeanFix + FRESH_MS - nowMs;
            case RETAINED: return lastMeanFix + RETAIN_MS - nowMs;
            default: return -1L;
        }
    }

    long meanAge(long nowMs) { return lastMeanFix < 0 ? -1L : nowMs - lastMeanFix; }
}
