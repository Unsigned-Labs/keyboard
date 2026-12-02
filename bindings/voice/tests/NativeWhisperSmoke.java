package in.unsigned.keyboard.voice;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Real JNI + real model. Run with the separately licensed upstream JFK PCM fixture. */
public final class NativeWhisperSmoke {
    private static void equal(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError("expected=" + expected + " actual=" + actual);
    }
    private static void refuses(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); } catch (Throwable e) {
            if (type.isInstance(e)) return;
            throw new AssertionError("expected " + type + " got " + e, e);
        }
        throw new AssertionError("expected " + type.getName());
    }
    public static void main(String[] args) throws Exception {
        // Boundary accepts already normalized 16 kHz mono floats, not a WAV decoder.
        byte[] pcm = Files.readAllBytes(Path.of(args[1]));
        ByteBuffer bytes = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN);
        float[] speech = new float[pcm.length / 2];
        for (int i = 0; i < speech.length; i++) speech[i] = bytes.getShort() / 32768f;
        try (NativeWhisper engine = NativeWhisper.open(args[0])) {
            long start = System.nanoTime();
            String text = engine.decode(speech, "en", "", 4).trim();
            System.out.println("TRANSCRIPT=" + text);
            System.out.println("DECODE_MS=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
            equal("and so my fellow americans ask not what your country can do for you ask what you can do for your country",
                text.toLowerCase(Locale.ROOT).replaceAll("[^a-z ]", "").replaceAll(" +", " ").trim());
            equal("", engine.decode(new float[16000 * 30], "en", "", 4));
            equal("", engine.decode(Arrays.copyOf(speech, 1600), "en", "", 4));
            refuses(IllegalArgumentException.class, () -> engine.decode(new float[480001], "en", "", 4));
            refuses(IllegalArgumentException.class, () -> engine.decode(new float[]{Float.NaN}, "en", "", 4));
            refuses(IllegalArgumentException.class, () -> engine.decode(speech, "not-a-language", "", 4));
            refuses(IllegalArgumentException.class, () -> engine.decode(speech, "en", "", 0));
            engine.cancel();
            refuses(CancellationException.class, () -> engine.decode(speech, "en", "", 4));
        }
        NativeWhisper closed = NativeWhisper.open(args[0]);
        closed.close(); closed.close(); closed.cancel();
        refuses(IllegalStateException.class, () -> closed.decode(speech, "en", "", 4));
        Path bad = Files.createTempFile("bad-ggml", ".bin");
        try {
            Files.writeString(bad, "not a GGML model");
            refuses(IllegalArgumentException.class, () -> NativeWhisper.open(bad.toString()));
        } finally { Files.delete(bad); }
        // A model region inside a larger file (the STORED model.bin of a speech pack ZIP).
        Path embedded = Files.createTempFile("embedded-ggml", ".zip");
        try {
            byte[] model = Files.readAllBytes(Path.of(args[0]));
            byte[] prefix = new byte[1031];
            Arrays.fill(prefix, (byte) 0x5a);
            try (var out = Files.newOutputStream(embedded)) { out.write(prefix); out.write(model); out.write(prefix); }
            try (NativeWhisper engine = NativeWhisper.open(embedded.toString(), prefix.length, model.length)) {
                equal("and so my fellow americans ask not what your country can do for you ask what you can do for your country",
                    engine.decode(speech, "en", "", 4).trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z ]", "").replaceAll(" +", " "));
            }
            refuses(IllegalArgumentException.class, () -> NativeWhisper.open(embedded.toString(), 0, model.length));
            refuses(IllegalArgumentException.class, () -> NativeWhisper.open(embedded.toString(), prefix.length, model.length + 2L * prefix.length));
            refuses(IllegalArgumentException.class, () -> NativeWhisper.open(embedded.toString(), prefix.length, model.length / 2));
        } finally { Files.delete(embedded); }
        // Close/cancel on a different thread must not free a running decoder's context.
        var worker = Executors.newSingleThreadExecutor();
        try {
            for (int i = 0; i < 3; i++) {
                NativeWhisper engine = NativeWhisper.open(args[0]);
                CountDownLatch entered = new CountDownLatch(1);
                AtomicReference<Thread> decoderThread = new AtomicReference<>();
                var result = worker.submit(() -> {
                    decoderThread.set(Thread.currentThread());
                    entered.countDown();
                    try { return engine.decode(speech, "en", "", 4); }
                    catch (CancellationException expected) { return "cancelled"; }
                });
                if (!entered.await(10, TimeUnit.SECONDS)) throw new AssertionError("worker not entered");
                // Observe the real native call + CPU use, not an arbitrary sleep or a production test hook.
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                boolean inNative = false;
                var bean = ManagementFactory.getThreadMXBean();
                while (System.nanoTime() < deadline && !result.isDone()) {
                    Thread thread = decoderThread.get();
                    inNative = Arrays.stream(thread.getStackTrace()).anyMatch(frame ->
                        frame.isNativeMethod() && frame.getMethodName().equals("nativeDecode"))
                        && bean.getThreadCpuTime(thread.getId()) > TimeUnit.MILLISECONDS.toNanos(50);
                    if (inNative) break;
                    Thread.yield();
                }
                if (!inNative) throw new AssertionError("did not observe in-flight native inference");
                refuses(IllegalStateException.class, () -> engine.decode(speech, "en", "", 4));
                long cancelledAt = System.nanoTime();
                engine.cancel(); engine.close();
                equal("cancelled", result.get(20, TimeUnit.SECONDS));
                System.out.println("CANCEL_MS=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelledAt));
            }
        } finally { worker.shutdownNow(); }
        System.out.println("NATIVE_SMOKE_PASS");
    }
}
