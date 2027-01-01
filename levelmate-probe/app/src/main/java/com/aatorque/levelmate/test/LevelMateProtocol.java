package com.aatorque.levelmate.test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;

/** Protocol/scaling based on timsys512/home-assistant-levelmate and K5PTB's
 * read-only fork (MIT, see levelmate-probe/LICENSE). */
public final class LevelMateProtocol {
    private LevelMateProtocol() {}
    public static Integer signed16(byte[] raw) {
        return raw==null || raw.length!=2 ? null : (int)ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).getShort();
    }
    public static Float temperature(byte[] raw) {
        if (raw==null || raw.length!=4) return null;
        float value=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).getFloat();
        return Float.isFinite(value) ? value : null;
    }
    /** LF, RF, LR, RR corrections in inches, all relative to highest corner. */
    public static double[] corners(int sideRaw, int frontRaw) {
        double s=sideRaw*0.25, f=frontRaw*0.25;
        double left=Math.max(0,-s), right=Math.max(0,s);
        double front=Math.max(0,f), rear=Math.max(0,-f);
        return new double[]{left+front,right+front,left+rear,right+rear};
    }
    public static String hex(byte[] raw) {
        if (raw==null) return "(null)";
        StringBuilder out=new StringBuilder();
        for(byte value:raw) {
            if(out.length()>0) out.append(' ');
            out.append(String.format(Locale.US,"%02X",value & 255));
        }
        return out.toString();
    }
}
