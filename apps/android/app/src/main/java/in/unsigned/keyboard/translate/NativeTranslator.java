package in.unsigned.keyboard.translate;

/**
 * JNI boundary to CTranslate2 + SentencePiece (libtranslate_ct2.so). The caller verifies the
 * pack in Rust first and passes the region of every model file inside the pack ZIP; nothing is
 * extracted. All calls except {@link #cancel} and {@link #close} block: use a worker thread.
 * Text is UTF-8, one pre-processed segment per line.
 */
public final class NativeTranslator {
    static {
        System.loadLibrary("translate_ct2");
    }

    private NativeTranslator() {}

    /** Loads the model; returns a handle. Throws IOException for damaged models, OutOfMemoryError. */
    public static native long open(String packPath, String[] names, long[] offsets, long[] sizes, int threads)
            throws java.io.IOException;

    /**
     * Translates '\n'-separated segments, prefixed with the model's source/target tags. Returns
     * '\n'-separated output (one line per segment) or null once {@link #cancel} was called.
     * Greedy search (beam 1) stops within one token of a cancel; beam search between segments.
     */
    public static native byte[] translate(long handle, byte[] segments, String sourceTag, String targetTag,
                                          int beam, int maxTokens) throws java.io.IOException;

    /** Permanently cancels the handle's current and future translations. Thread-safe. */
    public static native void cancel(long handle);

    /** Frees the handle; a translation still running finishes against its own reference. */
    public static native void close(long handle);
}
