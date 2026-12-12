package com.skywatch.atak.usb;

import java.nio.ByteBuffer;

/**
 * The native RTL-SDR driver (librtlsdr and libusb, built into libskywatch_rtl.so).
 * Methods are static and not thread safe, except stop().
 */
final class RtlNative {

    /** Receives each block of unsigned 8-bit I/Q samples that the native code copied into the buffer. */
    interface Sink {
        void onSamples(int length);
    }

    private RtlNative() {
    }

    /** @param gainTenthsDb tuner gain in tenths of a dB, or -1 for automatic
     *  @return a handle, or 0 (see lastError) */
    static native long open(int fd, int sampleRate, long freqHz, int ppm, int gainTenthsDb, boolean agc);

    static native String info(long handle);

    /** Blocks, delivering samples to the sink on this thread, until stop() or a USB failure. */
    static native int readLoop(long handle, ByteBuffer buffer, Sink sink);

    /** Safe to call from another thread. */
    static native void stop(long handle);

    static native void close(long handle);

    static native String lastError();

    static native int bufferBytes();
}
