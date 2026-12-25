package com.aatorque.stats;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Read-only experiment. No ignition state interpretation and no dependency on Torque's PID catalog. */
final class IgnitionPowerProbePolicy {
    static final String HEADER = "7E0";
    static final String COMMAND = "22207E";
    static final long NORMAL_DELAY_MS = 5_000L;
    static final long UNDECODED_DELAY_MS = 15_000L;
    static final long SLOW_DELAY_MS = 60_000L;
    static final long SLOW_MS = 1_000L;

    private long epoch;
    private long nextDue;
    private long slowUntil;
    private boolean pending;

    synchronized boolean begin(long connectionEpoch, long now) {
        // An old Binder call must finish before even a new connection may send another.
        if (connectionEpoch <= 0L || pending || now < slowUntil) return false;
        if (epoch != connectionEpoch) {
            epoch = connectionEpoch;
            nextDue = now;
        }
        if (now < nextDue) return false;
        pending = true;
        return true;
    }

    synchronized boolean pending(long connectionEpoch) {
        return pending && connectionEpoch > 0L && epoch == connectionEpoch;
    }

    synchronized void finish(long now, long elapsedMs, boolean recognized) {
        if (elapsedMs >= SLOW_MS) slowUntil = now + SLOW_DELAY_MS;
        nextDue = now + (elapsedMs >= SLOW_MS ? SLOW_DELAY_MS :
                recognized ? NORMAL_DELAY_MS : UNDECODED_DELAY_MS);
        pending = false;
    }

    // Only expose an unambiguous single-byte 62 20 7E response. Accept the
    // expected physical reply header and optional single-frame PCI/padding.
    // Leave every other layout undecoded: its original text remains in the log.
    private static final Pattern[] POSITIVE = {
        Pattern.compile("^62207E([0-9A-F]{2})$"),
        Pattern.compile("^7E862207E([0-9A-F]{2})$"),
        Pattern.compile("^(?:7E8)?0462207E([0-9A-F]{2})(?:[0-9A-F]{2}){0,3}$")
    };

    static Integer decode(String[] response) {
        if (response == null) return null;
        Integer value = null;
        for (String line : response) {
            if (line == null) continue;
            String compact = line.toUpperCase(Locale.ROOT).replaceAll("\\s+", "");
            if (compact.startsWith("7E8:")) compact = "7E8" + compact.substring(4);
            for (Pattern p : POSITIVE) {
                Matcher m = p.matcher(compact);
                if (m.matches()) {
                    int candidate = Integer.parseInt(m.group(1), 16);
                    if (value != null && value != candidate) return null;
                    value = candidate;
                    break;
                }
            }
        }
        return value;
    }
}
