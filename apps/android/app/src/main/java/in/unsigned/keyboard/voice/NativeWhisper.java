package in.unsigned.keyboard.voice;

import java.nio.charset.StandardCharsets;

/**
 * CPU-only whisper.cpp adapter. Audio is mono 16 kHz PCM normalized to [-1, 1].
 * Open/decode/close belong on a worker, never the Android UI thread. No microphone,
 * network, file download, editor or personal-data access exists in this layer.
 * Cancel is thread-safe and permanently cancels this instance. Close may race with
 * decode: native ownership is retained until the in-flight call has exited.
 * The caller must close every instance, including after errors/cancellation.
 */
public final class NativeWhisper implements AutoCloseable {
    static { System.loadLibrary("voice_whisper"); }
    private volatile long handle;

    private NativeWhisper(long handle) { this.handle = handle; }

    /** A plain whisper.cpp GGML file. */
    public static NativeWhisper open(String modelPath) {
        if (modelPath == null) throw new IllegalArgumentException("Missing model path");
        return open(modelPath, 0, new java.io.File(modelPath).length());
    }

    /**
     * The model bytes at [offset, offset + size) of a file, e.g. the STORED model.bin entry
     * of a speech pack ZIP whose hashes were verified first.
     */
    public static NativeWhisper open(String path, long offset, long size) {
        if (path == null) throw new IllegalArgumentException("Missing model path");
        return new NativeWhisper(nativeOpen(path.getBytes(StandardCharsets.UTF_8), offset, size));
    }

    /** One bounded segment, at most 30 seconds; explicit language, optional prompt. */
    public String decode(float[] samples, String language, String prompt, int threads) {
        long id = handle;
        if (id == 0) throw new IllegalStateException("Voice decoder is closed");
        if (samples == null || language == null || prompt == null) {
            throw new IllegalArgumentException("Missing audio, language or prompt");
        }
        return new String(nativeDecode(id, samples, language.getBytes(StandardCharsets.UTF_8),
            prompt.getBytes(StandardCharsets.UTF_8), threads), StandardCharsets.UTF_8);
    }

    public void cancel() {
        long id = handle;
        if (id != 0) nativeCancel(id);
    }

    @Override public synchronized void close() {
        long id = handle;
        handle = 0;
        if (id != 0) nativeClose(id);
    }

    private static native long nativeOpen(byte[] path, long offset, long size);
    private static native byte[] nativeDecode(long id, float[] samples, byte[] language, byte[] prompt, int threads);
    private static native void nativeCancel(long id);
    private static native void nativeClose(long id);
}
