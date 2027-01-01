package com.aatorque.tirelinc.test;

import java.util.Locale;

/** Protocol evidence only. Candidate fields are not validated measurements.
 * References: k3vmcd/tirelinc parser.py (MIT) and
 * tblank1024/rv tirelinc_monitor.py (Apache-2.0). Independently implemented
 * from their documented field offsets. No configuration or physical PID writes.
 */
final class PacketEvidence {
    private PacketEvidence() {}
    static int u8(byte[] bytes, int offset) { return bytes[offset] & 0xff; }
    static int u16(byte[] bytes, int offset) {
        return (u8(bytes, offset) << 8) | u8(bytes, offset + 1);
    }
    static String hex(byte[] bytes, int start, int length) {
        StringBuilder result = new StringBuilder(length * 3);
        for (int i = start; i < start + length; i++) {
            if (i != start) result.append(' ');
            result.append(String.format(Locale.US, "%02X", u8(bytes, i)));
        }
        return result.toString();
    }
    static String describe(byte[] bytes) {
        if (bytes == null) return "null packet";
        String raw = "len=" + bytes.length + " hex=" + hex(bytes, 0, bytes.length);
        if (bytes.length < 10) return raw + " | short/unknown";
        int type = u8(bytes, 0);
        if (type != 0 && type != 2) return raw + " | unknown packet type";
        String ids = " id[1..4]=" + hex(bytes, 1, 4) + " id[2..3]=" + hex(bytes, 2, 2);
        boolean full = bytes.length == 16 && u8(bytes, 1) == 14;
        if (type == 0) {
            return raw + " | DATA candidate" + ids + " tempF(byte7)=" + u8(bytes, 7)
                    + " psi(byte9)=" + u8(bytes, 9)
                    + " psi(BE8..9)=" + u16(bytes, 8) + " frame16=" + full;
        }
        if (!full) return raw + " | CONFIG candidate" + ids + " unexpected length/header";
        return raw + " | CONFIG candidate" + ids + " lowPSI=" + u8(bytes, 7)
                + " highPSI=" + u16(bytes, 8) + " maxF=" + u16(bytes, 10)
                + " deltaF=" + u16(bytes, 12) + " tireIndex=" + u16(bytes, 14);
    }
}
