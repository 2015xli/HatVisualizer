package com.example.hatviz;

import com.google.android.things.pio.I2cDevice;
import com.google.android.things.pio.PeripheralManager;

import java.io.IOException;
import java.text.Normalizer;
import java.util.Locale;

/** The 4-character HT16K33 display on the Rainbow HAT. */
class HatDisplay {
    // 14-segment patterns for ASCII 0x20 (space) to 0x5A (Z)
    private static final int[] FONT = {
            0x0000, 0x0006, 0x0220, 0x12CE, 0x12ED, 0x0C24, 0x235D, 0x0400,
            0x2400, 0x0900, 0x3FC0, 0x12C0, 0x0800, 0x00C0, 0x4000, 0x0C00,
            0x0C3F, 0x0006, 0x00DB, 0x008F, 0x00E6, 0x2069, 0x00FD, 0x0007,
            0x00FF, 0x00EF, 0x1200, 0x0A00, 0x2400, 0x00C8, 0x0900, 0x1083,
            0x02BB, 0x00F7, 0x128F, 0x0039, 0x120F, 0x00F9, 0x0071, 0x00BD,
            0x00F6, 0x1209, 0x001E, 0x2470, 0x0038, 0x0536, 0x2136, 0x003F,
            0x00F3, 0x203F, 0x20F3, 0x00ED, 0x1201, 0x003E, 0x0C30, 0x2836,
            0x2D00, 0x1500, 0x0C09};

    private final I2cDevice device;

    HatDisplay() throws IOException {
        device = PeripheralManager.getInstance().openI2cDevice("I2C1", 0x70);
        command(0x21);        // oscillator on
        command(0x81);        // display on, no blinking
        command(0xE0 | 2);    // brightness 0..15
    }

    private void command(int value) throws IOException {
        device.write(new byte[]{(byte) value}, 1);
    }

    /** Upper-case ASCII only; accents are removed, other characters become spaces. */
    static String clean(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .toUpperCase(Locale.US)
                .replaceAll("[^\\x20-\\x5A]", " ");
    }

    void show(String text, int dotAt) throws IOException {
        byte[] data = new byte[9];    // register 0, then 2 bytes per character
        for (int i = 0; i < 4; i++) {
            int c = i < text.length() ? text.charAt(i) : ' ';
            int bits = (c >= 0x20 && c <= 0x5A) ? FONT[c - 0x20] : 0;
            if (i == dotAt) bits |= 0x4000;
            data[1 + i * 2] = (byte) bits;
            data[2 + i * 2] = (byte) (bits >> 8);
        }
        device.write(data, data.length);
    }

    void close() {
        try {
            show("", -1);
            device.close();
        } catch (IOException ignored) { }
    }
}
