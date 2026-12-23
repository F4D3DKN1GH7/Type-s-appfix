package app.foglamp.controller;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Bluetooth protocol of Type S smart fog lamps ("Series" family, packet header 0x45).
 * Pure Java so it can be unit-tested off-device.
 *
 * Every command is 20 bytes: header, sequence, command, payload..., checksum (byte 19 =
 * low byte of the sum of bytes 1..18). The first 16 bytes are then encrypted with TEA
 * (32 rounds, big-endian words, fixed key); the last 4 bytes are sent as-is.
 */
public final class Protocol {
    public static final UUID SERVICE = UUID.fromString("8d96a001-0106-64c2-0001-9acc4838521c");
    public static final UUID WRITE_CHAR = UUID.fromString("8d96b001-0106-64c2-0001-9acc4838521c");
    public static final UUID NOTIFY_CHAR = UUID.fromString("8d96b002-0106-64c2-0001-9acc4838521c");
    public static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    public static final int HEADER = 0x45;
    public static final int CMD_LIGHT = 0;
    public static final int CMD_PASSWORD = 1;
    public static final int CMD_SET_VOLTAGE = 3;
    public static final int CMD_GET_VOLTAGE = 7;

    /** Fog lamps take and report voltages 0.8 V (8 tenths) lower than shown to the user. */
    public static final int FOG_VOLT_SHIFT = 8;
    /** The official app caps fog lamps at 70% drive. */
    public static final double FOG_BRIGHTNESS_SCALE = 0.7;

    /** Low-voltage protection presets from the official app: recovery, L level, L wait (s), LL level, LL wait (s). */
    public static final String[] PRESET_NAMES = {"Off", "Low", "Mid", "High"};
    public static final int[][] PRESETS = {
            {124, 0, 1800, 0, 10},
            {123, 119, 1800, 112, 10},
            {124, 120, 1800, 113, 10},
            {125, 121, 1800, 114, 10},
    };

    /** Modes: Glow 1, Blink 2, Strobe 3, Fade 4, Prism 6 (+1..10), Cycle 7 (+1..10). */
    public static final int[] MODE_IDS = {1, 2, 3, 4, 6, 7};
    public static final String[] MODE_NAMES = {"Glow", "Blink", "Strobe", "Fade", "Prism", "Cycle"};

    private static final int[] KEY = keyWords("adf78er3haf88ad0");
    private static final int DELTA = 0x9E3779B9;

    private int seq = 0;

    public static final class LightState {
        public boolean on = true;
        public int mode = 1;
        public int sub = 1;
        public int color = 0;
        public int brightness = 100;
        public int speed = 50;

        public static boolean hasSub(int mode) {
            return mode == 6 || mode == 7;
        }
    }

    public static final class Voltage {
        public int current, recovery, lLevel, lTime, llLevel, llTime;

        public boolean disabled() {
            return lLevel == 0 && llLevel == 0;
        }

        /** Name of the matching preset, or "Custom". */
        public String presetName() {
            if (disabled()) return "Off";
            for (int i = 0; i < PRESETS.length; i++) {
                int[] p = PRESETS[i];
                if (p[0] == recovery && p[1] == lLevel && p[2] == lTime && p[3] == llLevel && p[4] == llTime) {
                    return PRESET_NAMES[i];
                }
            }
            return "Custom";
        }
    }

    // ---------- packets ----------

    public synchronized byte[] light(LightState s) {
        byte[] p = new byte[20];
        p[0] = (byte) HEADER;
        if (s.on) {
            p[1] = (byte) seq;
            p[2] = CMD_LIGHT;
            p[3] = (byte) ((s.mode << 4) + (LightState.hasSub(s.mode) ? s.sub : 0));
            p[4] = (byte) (int) (s.brightness * FOG_BRIGHTNESS_SCALE);
            p[5] = (byte) (100 - s.speed);
            p[6] = (byte) s.color;
            p[7] = 0;
        }
        return finish(p);
    }

    /**
     * EXPERIMENTAL: these packets are guesses, not taken from the official app, which only ever
     * sends color indexes 0-48. Each one is a steady-glow light command (never the voltage or
     * password commands) that asks for red the known way and for blue in a guessed place, so
     * blue lamps mean the guess is right and red lamps mean the extra bytes were ignored.
     */
    public static final String[] RGB_TEST_NAMES = {"RGB test 1", "RGB test 2", "RGB test 3"};
    private static final int[][] RGB_TESTS = {
            {0, 0, 255},          // red, green, blue in bytes 6-8
            {0, 0, 0, 255},       // index in byte 6, then red, green, blue in bytes 7-9
            {0, 1, 0, 0, 255},    // index in byte 6, a flag in byte 7, then red, green, blue in bytes 8-10
    };

    public synchronized byte[] rgbTest(int test, int brightness) {
        return experimental(brightness, RGB_TESTS[test]);
    }

    /** First color index the official app never sends. */
    public static final int FIRST_HIDDEN_COLOR = 49;

    /** EXPERIMENTAL: steady glow with any index 0-255, to see if the lamps know more than 49 colors. */
    public synchronized byte[] indexTest(int index, int brightness) {
        return experimental(brightness, new int[]{index});
    }

    private byte[] experimental(int brightness, int[] colorBytes) {
        byte[] p = new byte[20];
        p[0] = (byte) HEADER;
        p[1] = (byte) seq;
        p[2] = CMD_LIGHT;
        p[3] = 1 << 4;
        p[4] = (byte) (int) (brightness * FOG_BRIGHTNESS_SCALE);
        p[5] = 50;
        for (int i = 0; i < colorBytes.length; i++) p[6 + i] = (byte) colorBytes[i];
        return finish(p);
    }

    public synchronized byte[] password(String pw) {
        byte[] p = new byte[20];
        p[0] = (byte) HEADER;
        p[1] = (byte) seq;
        p[2] = CMD_PASSWORD;
        byte[] b = (pw == null ? "" : pw).getBytes(StandardCharsets.UTF_8);
        System.arraycopy(b, 0, p, 3, Math.min(b.length, 16));
        return finish(p);
    }

    public synchronized byte[] getVoltage() {
        byte[] p = new byte[20];
        p[0] = (byte) HEADER;
        p[1] = (byte) seq;
        p[2] = CMD_GET_VOLTAGE;
        return finish(p);
    }

    public synchronized byte[] setVoltage(int[] preset) {
        byte[] p = new byte[20];
        p[0] = (byte) HEADER;
        p[1] = (byte) seq;
        p[2] = CMD_SET_VOLTAGE;
        p[3] = 1 | 2 | 4;
        p[4] = (byte) shiftDown(preset[0]);
        p[5] = (byte) shiftDown(preset[1]);
        p[6] = (byte) (preset[2] >> 8);
        p[7] = (byte) preset[2];
        p[8] = (byte) shiftDown(preset[3]);
        p[9] = (byte) (preset[4] >> 8);
        p[10] = (byte) preset[4];
        return finish(p);
    }

    /** Parses a decrypted "get voltage" reply. */
    public static Voltage parseVoltage(byte[] d) {
        Voltage v = new Voltage();
        v.current = shiftUp(d[3] & 0xff);
        v.recovery = shiftUp(d[4] & 0xff);
        v.lLevel = shiftUp(d[5] & 0xff);
        v.lTime = ((d[6] & 0xff) << 8) | (d[7] & 0xff);
        v.llLevel = shiftUp(d[8] & 0xff);
        v.llTime = ((d[9] & 0xff) << 8) | (d[10] & 0xff);
        return v;
    }

    private static int shiftDown(int v) {
        return Math.max(v - FOG_VOLT_SHIFT, 0);
    }

    private static int shiftUp(int v) {
        return v == 0 ? 0 : v + FOG_VOLT_SHIFT;
    }

    private byte[] finish(byte[] p) {
        int sum = 0;
        for (int i = 1; i < 19; i++) sum += p[i] & 0xff;
        p[19] = (byte) sum;
        seq = (seq + 1) & 0xff;
        return encrypt(p);
    }

    // ---------- TEA ----------

    private static int[] keyWords(String k) {
        byte[] b = k.getBytes(StandardCharsets.US_ASCII);
        int[] w = new int[4];
        for (int i = 0; i < 4; i++) w[i] = readInt(b, i * 4);
        return w;
    }

    private static int readInt(byte[] b, int o) {
        return ((b[o] & 0xff) << 24) | ((b[o + 1] & 0xff) << 16) | ((b[o + 2] & 0xff) << 8) | (b[o + 3] & 0xff);
    }

    private static void writeInt(byte[] b, int o, int v) {
        b[o] = (byte) (v >>> 24);
        b[o + 1] = (byte) (v >>> 16);
        b[o + 2] = (byte) (v >>> 8);
        b[o + 3] = (byte) v;
    }

    public static byte[] encrypt(byte[] in) {
        byte[] out = in.clone();
        for (int o = 0; o + 8 <= out.length; o += 8) {
            int v0 = readInt(out, o), v1 = readInt(out, o + 4), sum = 0;
            for (int i = 0; i < 32; i++) {
                sum += DELTA;
                v0 += ((v1 << 4) + KEY[0]) ^ (v1 + sum) ^ ((v1 >>> 5) + KEY[1]);
                v1 += ((v0 << 4) + KEY[2]) ^ (v0 + sum) ^ ((v0 >>> 5) + KEY[3]);
            }
            writeInt(out, o, v0);
            writeInt(out, o + 4, v1);
        }
        return out;
    }

    public static byte[] decrypt(byte[] in) {
        byte[] out = in.clone();
        for (int o = 0; o + 8 <= out.length; o += 8) {
            int v0 = readInt(out, o), v1 = readInt(out, o + 4), sum = DELTA * 32;
            for (int i = 0; i < 32; i++) {
                v1 -= ((v0 << 4) + KEY[2]) ^ (v0 + sum) ^ ((v0 >>> 5) + KEY[3]);
                v0 -= ((v1 << 4) + KEY[0]) ^ (v1 + sum) ^ ((v1 >>> 5) + KEY[1]);
                sum -= DELTA;
            }
            writeInt(out, o, v0);
            writeInt(out, o + 4, v1);
        }
        return out;
    }

    // ---------- palette ----------

    /** The lamps' 49 colors: 12 hues x 4 saturation steps, and 48 = white. Returns 0xRRGGBB. */
    public static int paletteRgb(int i) {
        if (i == 48) return 0xffffff;
        float h = (i / 4) * 30f, s = (4 - (i % 4)) / 4f;
        float c = s, x = c * (1 - Math.abs((h / 60f) % 2 - 1)), m = 1 - c;
        float r, g, b;
        if (h < 60) { r = c; g = x; b = 0; }
        else if (h < 120) { r = x; g = c; b = 0; }
        else if (h < 180) { r = 0; g = c; b = x; }
        else if (h < 240) { r = 0; g = x; b = c; }
        else if (h < 300) { r = x; g = 0; b = c; }
        else { r = c; g = 0; b = x; }
        int R = Math.round((r + m) * 255), G = Math.round((g + m) * 255), B = Math.round((b + m) * 255);
        return (R << 16) | (G << 8) | B;
    }

    public static String hex(byte[] a) {
        StringBuilder sb = new StringBuilder();
        for (byte b : a) sb.append(String.format("%02x ", b));
        return sb.toString().trim();
    }
}
