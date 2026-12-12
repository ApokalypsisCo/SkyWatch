package com.skywatch.atak.core;

/** Finds Mode S frames in unsigned 8-bit I/Q samples taken at 2.0 MS/s on 1090 MHz. */
public final class Demodulator {

    public interface Sink {
        /** @return true if the frame was accepted, so the scanner can skip past it. */
        boolean frame(byte[] message);
    }

    private static final int FRAME = 16 + 224;      // preamble plus long message, in samples
    private final int[] mag = new int[65536];
    private final int[] buf = new int[1 << 18];
    private int fill;

    public Demodulator() {
        for (int i = 0; i < 256; i++)
            for (int q = 0; q < 256; q++)
                mag[(i << 8) | q] = (int) Math.round(Math.hypot(i - 127.4, q - 127.4) * 360);
    }

    /** @param iq interleaved I,Q bytes; len must be even. */
    public void process(byte[] iq, int len, Sink sink) {
        int off = 0;
        while (off + 1 < len) {
            int n = Math.min((len - off) / 2, buf.length - fill);
            for (int k = 0; k < n; k++, off += 2)
                buf[fill++] = mag[((iq[off] & 0xFF) << 8) | (iq[off + 1] & 0xFF)];
            scan(sink);
        }
    }

    private void scan(Sink sink) {
        int i = 0;
        for (; i <= fill - FRAME; i++) {
            // pulses at 0, 1.0, 3.5 and 4.5 microseconds
            if (!(buf[i] > buf[i + 1] && buf[i + 1] < buf[i + 2] && buf[i + 2] > buf[i + 3]
                    && buf[i + 3] < buf[i] && buf[i + 4] < buf[i] && buf[i + 5] < buf[i]
                    && buf[i + 6] < buf[i] && buf[i + 7] > buf[i + 8] && buf[i + 8] < buf[i + 9]
                    && buf[i + 9] > buf[i + 6]))
                continue;
            int high = (buf[i] + buf[i + 2] + buf[i + 7] + buf[i + 9]) / 4;
            int quiet = (buf[i + 4] + buf[i + 5] + buf[i + 11] + buf[i + 12] + buf[i + 13] + buf[i + 14]) / 6;
            if (high < quiet * 2)
                continue;
            byte[] msg = slice(i + 16, 0);
            boolean ok = msg != null && sink.frame(msg);
            if (!ok) {
                // retry with the sampling-phase correction for energy leaking into the next sample
                msg = slice(i + 16, 1);
                ok = msg != null && sink.frame(msg);
            }
            if (ok)
                i += 15 + msg.length * 16;
        }
        int keep = Math.max(0, fill - i);
        if (keep > 0)
            System.arraycopy(buf, fill - keep, buf, 0, keep);
        fill = keep;
    }

    private byte[] slice(int start, int correct) {
        int df = 0;
        byte[] out = null;
        int total = 112;
        int prev = 0;
        for (int b = 0; b < total; b++) {
            int a = buf[start + b * 2], c = buf[start + b * 2 + 1];
            if (correct == 1 && b > 0)
                a = prev == 1 ? a : a * 4 / 5;
            int bit = a > c ? 1 : 0;
            prev = bit;
            if (b < 5) {
                df = (df << 1) | bit;
                if (b == 4) {
                    if (!(df == 0 || df == 4 || df == 5 || df == 11 || df == 16 || df == 17 || df == 18
                            || df == 20 || df == 21))
                        return null;
                    total = df >= 16 ? 112 : 56;
                    out = new byte[total / 8];
                    for (int k = 0; k < 5; k++)
                        out[0] |= ((df >> (4 - k)) & 1) << (7 - k);
                }
            } else if (bit == 1) {
                out[b >> 3] |= 1 << (7 - (b & 7));
            }
        }
        return out;
    }
}
