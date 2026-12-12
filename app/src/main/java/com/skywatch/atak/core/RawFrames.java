package com.skywatch.atak.core;

/** Stream decoders for Beast binary (port 30005) and AVR text (port 30002) frames. */
public final class RawFrames {

    private RawFrames() {
    }

    public static byte[] avr(String line) {
        String s = line.trim();
        if (s.length() < 2 || !s.endsWith(";"))
            return null;
        char c = s.charAt(0);
        s = s.substring(1, s.length() - 1);
        if (c == '@' && s.length() > 12)
            s = s.substring(12);    // leading 48-bit timestamp
        else if (c != '*')
            return null;
        if (s.length() != 14 && s.length() != 28)
            return null;
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int h = Character.digit(s.charAt(i * 2), 16), l = Character.digit(s.charAt(i * 2 + 1), 16);
            if (h < 0 || l < 0)
                return null;
            out[i] = (byte) ((h << 4) | l);
        }
        return out;
    }

    public static final class Beast {
        private final byte[] frame = new byte[32];
        private int len, want;
        private boolean escape;

        /** @return a Mode S message when one completes, otherwise null. */
        public byte[] push(byte value) {
            if (value == 0x1A) {
                if (!escape) {
                    escape = true;
                    return null;
                }
                escape = false;         // doubled 0x1A is a literal data byte
            } else if (escape) {
                escape = false;         // single 0x1A starts a new frame; this byte is its type
                len = 0;
                want = value == '2' ? 6 + 1 + 7 : value == '3' ? 6 + 1 + 14 : 0;
                return null;
            }
            if (want == 0)
                return null;
            frame[len++] = value;
            if (len < want)
                return null;
            byte[] out = new byte[want - 7];
            System.arraycopy(frame, 7, out, 0, out.length);
            want = 0;
            return out;
        }
    }
}
