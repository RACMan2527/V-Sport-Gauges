package com.aatorque.levelmate.test;
import static org.junit.Assert.*;
import org.junit.Test;

public class LevelMateProtocolTest {
    @Test public void signedLittleEndianScaling() {
        assertEquals(Integer.valueOf(6),LevelMateProtocol.signed16(new byte[]{6,0}));
        assertEquals(Integer.valueOf(-2),LevelMateProtocol.signed16(new byte[]{(byte)254,(byte)255}));
        assertEquals(Integer.valueOf(32767),LevelMateProtocol.signed16(new byte[]{(byte)255,127}));
        assertEquals(Integer.valueOf(-32768),LevelMateProtocol.signed16(new byte[]{0,(byte)128}));
        assertNull(LevelMateProtocol.signed16(new byte[]{1}));
        assertNull(LevelMateProtocol.signed16(new byte[]{1,2,3}));
        assertNull(LevelMateProtocol.signed16(null));
    }
    @Test public void allQuadrantsAndZero() {
        assertArrayEquals(new double[]{0,1.5,0.5,2},LevelMateProtocol.corners(6,-2),0);
        assertArrayEquals(new double[]{1.5,0,2,0.5},LevelMateProtocol.corners(-6,-2),0);
        assertArrayEquals(new double[]{0.5,2,0,1.5},LevelMateProtocol.corners(6,2),0);
        assertArrayEquals(new double[]{2,0.5,1.5,0},LevelMateProtocol.corners(-6,2),0);
        assertArrayEquals(new double[]{0,0,0,0},LevelMateProtocol.corners(0,0),0);
        assertArrayEquals(new double[]{0,0,1,1},LevelMateProtocol.corners(0,-4),0);
        assertArrayEquals(new double[]{0,1,0,1},LevelMateProtocol.corners(4,0),0);
    }
    @Test public void temperatureAndInvalidPackets() {
        assertEquals(25.0f,LevelMateProtocol.temperature(new byte[]{0,0,(byte)200,65}),0);
        assertNull(LevelMateProtocol.temperature(new byte[]{0,0,0}));
        assertNull(LevelMateProtocol.temperature(new byte[]{0,0,(byte)128,127}));
        assertNull(LevelMateProtocol.temperature(new byte[]{0,0,(byte)192,127}));
        assertEquals("00 FF 10",LevelMateProtocol.hex(new byte[]{0,(byte)255,16}));
    }
}
