package app.foglamp.controller;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * Expected packets were produced by the official Type S app's own encryption and
 * packet-building routines, so these tests pin the protocol byte-for-byte.
 */
public class ProtocolTest {

    private static Protocol.LightState light(boolean on, int mode, int sub, int brightness, int speed, int color) {
        Protocol.LightState s = new Protocol.LightState();
        s.on = on; s.mode = mode; s.sub = sub; s.brightness = brightness; s.speed = speed; s.color = color;
        return s;
    }

    @Test
    public void lightAndPasswordPacketsMatchOfficialApp() {
        Protocol p = new Protocol();
        assertEquals("79 29 3f 03 eb 4c c2 a4 ee 63 e5 08 d6 0a 57 c6 00 00 00 01", Protocol.hex(p.password("")));
        assertEquals("06 97 76 d3 15 5c 1f 54 ee 63 e5 08 d6 0a 57 c6 00 00 00 89", Protocol.hex(p.light(light(true, 1, 1, 100, 50, 0))));
        assertEquals("a5 ee fe 98 a6 70 09 7d ee 63 e5 08 d6 0a 57 c6 00 00 00 cf", Protocol.hex(p.light(light(true, 6, 3, 55, 80, 48))));
        assertEquals("80 62 ee 3a 3a 32 b2 c0 ee 63 e5 08 d6 0a 57 c6 00 00 00 10", Protocol.hex(p.light(light(true, 7, 10, 1, 0, 47))));
        assertEquals("9e 5b d2 0d 07 ce 3a 42 ee 63 e5 08 d6 0a 57 c6 00 00 00 00", Protocol.hex(p.light(light(false, 1, 1, 100, 50, 0))));
        assertEquals("6c 5f 05 72 0e 97 4e 42 a7 45 99 dd c6 c9 06 33 00 00 00 ef", Protocol.hex(p.password("secret12")));
        assertEquals("45 06 00 20 35 5a 0d 00 00 00 00 00 00 00 00 00 00 00 00 c2",
                Protocol.hex(Protocol.decrypt(p.light(light(true, 2, 1, 77, 10, 13)))));
    }

    @Test
    public void voltagePacketsMatchOfficialApp() {
        Protocol p = new Protocol();
        assertEquals("ec ad 1d cb 21 ea cf 69 ee 63 e5 08 d6 0a 57 c6 00 00 00 07", Protocol.hex(p.getVoltage()));
        String[] expected = {
                "9e 87 cc 80 eb 9e 84 8d 50 ac f3 07 ea 90 97 27 00 00 00 98",
                "09 e2 bf 15 76 69 ef a5 60 06 1e df f5 f1 70 08 00 00 00 6f",
                "c2 b9 db cb 76 34 0a b6 44 31 cd ea 08 15 4e 8c 00 00 00 73",
                "14 87 58 06 1e 05 f5 f1 cc dc b2 c7 67 57 fd 6b 00 00 00 77",
        };
        for (int i = 0; i < 4; i++) assertEquals(expected[i], Protocol.hex(p.setVoltage(Protocol.PRESETS[i])));
    }

    @Test
    public void parsesVoltageReply() {
        byte[] d = new byte[20];
        byte[] body = {0x45, 1, 7, 118, 116, 112, 0x07, 0x08, 105, 0, 10};
        System.arraycopy(body, 0, d, 0, body.length);
        Protocol.Voltage v = Protocol.parseVoltage(d);
        assertEquals(126, v.current);
        assertEquals(124, v.recovery);
        assertEquals(120, v.lLevel);
        assertEquals(1800, v.lTime);
        assertEquals(113, v.llLevel);
        assertEquals(10, v.llTime);
        assertEquals("Mid", v.presetName());
    }

    @Test
    public void encryptDecryptRoundTrip() {
        byte[] d = new byte[20];
        for (int i = 0; i < 20; i++) d[i] = (byte) (i * 37);
        assertEquals(Protocol.hex(d), Protocol.hex(Protocol.decrypt(Protocol.encrypt(d))));
    }

    /** The experimental packets are guesses; this pins that they are only ever plain glow light commands. */
    @Test
    public void colorTestPacketsAreGlowCommandsWithinTheBrightnessCap() {
        Protocol p = new Protocol();
        assertEquals("45 00 00 10 46 32 00 00 ff 00 00 00 00 00 00 00 00 00 00 87",
                Protocol.hex(Protocol.decrypt(p.rgbTest(0, 100))));
        assertEquals("45 01 00 10 46 32 00 00 00 ff 00 00 00 00 00 00 00 00 00 88",
                Protocol.hex(Protocol.decrypt(p.rgbTest(1, 100))));
        assertEquals("45 02 00 10 46 32 00 01 00 00 ff 00 00 00 00 00 00 00 00 8a",
                Protocol.hex(Protocol.decrypt(p.rgbTest(2, 100))));
        assertEquals("45 03 00 10 46 32 ff 00 00 00 00 00 00 00 00 00 00 00 00 8a",
                Protocol.hex(Protocol.decrypt(p.indexTest(255, 100))));
    }

    /** For the 49 known colors the test packet is the same as the normal one. */
    @Test
    public void indexTestMatchesNormalPacketForKnownColors() {
        for (int c = 0; c < 49; c++) {
            assertEquals(Protocol.hex(new Protocol().light(light(true, 1, 1, 80, 50, c))),
                    Protocol.hex(new Protocol().indexTest(c, 80)));
        }
    }

    @Test
    public void palette() {
        assertEquals(0xff0000, Protocol.paletteRgb(0));
        assertEquals(0xffffff, Protocol.paletteRgb(48));
        assertEquals(0x00ff00, Protocol.paletteRgb(16));
    }
}
