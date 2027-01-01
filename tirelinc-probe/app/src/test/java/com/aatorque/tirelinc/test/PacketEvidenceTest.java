package com.aatorque.tirelinc.test;

import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public class PacketEvidenceTest {
    @Test public void allShortAndUnknownFramesAreSafe() {
        assertEquals("null packet", PacketEvidence.describe(null));
        for (int length = 0; length < 10; length++) {
            assertTrue(PacketEvidence.describe(new byte[length]).contains("short/unknown"));
        }
        byte[] unknown = new byte[16]; unknown[0] = 99;
        assertTrue(PacketEvidence.describe(unknown).contains("unknown packet type"));
    }
    @Test public void rawAndBothCandidateDecodingsArePreserved() {
        byte[] frame = {0, 14, (byte)0xFF, 0x47, 0x02, 0, 0, 92, 1, 10, 0, 0, 0, 0, 0, 1};
        String line = PacketEvidence.describe(frame);
        assertTrue(line.contains("id[1..4]=0E FF 47 02"));
        assertTrue(line.contains("id[2..3]=FF 47"));
        assertTrue(line.contains("tempF(byte7)=92"));
        assertTrue(line.contains("psi(byte9)=10"));
        assertTrue(line.contains("psi(BE8..9)=266"));
        assertTrue(line.contains("frame16=true"));
        assertTrue(PacketEvidence.describe(Arrays.copyOf(frame, 10)).contains("frame16=false"));
    }
    @Test public void configRequiresSixteenByteFrameAndExpectedHeader() {
        byte[] frame = {2, 14, 3, 4, 5, 0, 0, 50, 0, 85, 0, (byte)150, 0, 60, 0, 3};
        String line = PacketEvidence.describe(frame);
        assertTrue(line.contains("lowPSI=50 highPSI=85 maxF=150 deltaF=60 tireIndex=3"));
        assertTrue(PacketEvidence.describe(Arrays.copyOf(frame, 15)).contains("unexpected length/header"));
        frame[1]=0;
        assertTrue(PacketEvidence.describe(frame).contains("unexpected length/header"));
    }
}
