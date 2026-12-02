package in.unsigned.keyboard.translate;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Real JNI + real CTranslate2/SentencePiece + real IndicTrans2 packs. Expected outputs come
 * from CTranslate2's Python package on the same model (an independent build of the engine).
 * Arguments: en-indic.zip regions-file indic-en.zip regions-file (regions: name offset size).
 */
public final class NativeTranslatorSmoke {
    private static void equal(Object expected, Object actual) {
        if (!java.util.Objects.equals(expected, actual)) throw new AssertionError("expected=" + expected + " actual=" + actual);
    }

    interface Action { void run() throws Exception; }

    private static void refuses(Class<? extends Throwable> type, String message, Action action) {
        try { action.run(); } catch (Throwable e) {
            if (type.isInstance(e) && (message == null || String.valueOf(e.getMessage()).contains(message))) return;
            throw new AssertionError("expected " + type.getName() + " (" + message + ") got " + e, e);
        }
        throw new AssertionError("expected " + type.getName());
    }

    private static long open(String pack, String regionsFile) throws IOException {
        var lines = Files.readAllLines(Path.of(regionsFile));
        String[] names = new String[lines.size()];
        long[] offsets = new long[lines.size()], sizes = new long[lines.size()];
        for (int i = 0; i < lines.size(); i++) {
            String[] parts = lines.get(i).split(" ");
            names[i] = parts[0];
            offsets[i] = Long.parseLong(parts[1]);
            sizes[i] = Long.parseLong(parts[2]);
        }
        return NativeTranslator.open(pack, names, offsets, sizes, 4);
    }

    private static String translate(long handle, String text, String src, String tgt, int beam) throws IOException {
        byte[] out = NativeTranslator.translate(handle, text.getBytes(StandardCharsets.UTF_8), src, tgt, beam, 256);
        return out == null ? null : new String(out, StandardCharsets.UTF_8);
    }

    private static long rssKb() throws IOException {
        for (String line : Files.readAllLines(Path.of("/proc/self/status")))
            if (line.startsWith("VmHWM:")) return Long.parseLong(line.replaceAll("[^0-9]", ""));
        return -1;
    }

    public static void main(String[] args) throws Exception {
        long t0 = System.nanoTime();
        long enIndic = open(args[0], args[1]);
        System.out.println("LOAD_MS=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0));
        long t1 = System.nanoTime();
        equal("आज आप कैसे हैं ?", translate(enIndic, "How are you today ?", "eng_Latn", "hin_Deva", 1));
        System.out.println("SHORT_GREEDY_MS=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t1));
        equal("आज आप कैसे हैं ?", translate(enIndic, "How are you today ?", "eng_Latn", "hin_Deva", 4));
        // One output line per segment; blank segments stay blank without a model call.
        equal("मइ काइलै ৰातिपुৱा बजाৰलै याम ।", translate(enIndic, "I will go to the market tomorrow morning .", "eng_Latn", "asm_Beng", 1));
        equal("आज आप कैसे हैं ?\n\nआज आप कैसे हैं ?", translate(enIndic, "How are you today ?\n\nHow are you today ?", "eng_Latn", "hin_Deva", 1));

        // Busy: a second call while one runs is refused, not queued.
        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < 12; i++) longText.append("The committee will publish its detailed report on the new railway line next month .\n");
        var pool = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r); t.setDaemon(true); return t; });
        CountDownLatch started = new CountDownLatch(1);
        Future<String> running = pool.submit(() -> { started.countDown(); return translate(enIndic, longText.toString().trim(), "eng_Latn", "hin_Deva", 1); });
        started.await();
        Thread.sleep(300); // time is the behaviour here: the call must still be running
        refuses(IllegalStateException.class, "busy", () -> translate(enIndic, "Hello .", "eng_Latn", "hin_Deva", 1));
        // Cancel stops greedy decoding within a token and returns null.
        long cancelAt = System.nanoTime();
        NativeTranslator.cancel(enIndic);
        equal(null, running.get(30, TimeUnit.SECONDS));
        System.out.println("CANCEL_RETURN_MS=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelAt));
        equal(null, translate(enIndic, "Hello .", "eng_Latn", "hin_Deva", 1)); // cancel is permanent
        NativeTranslator.close(enIndic);
        refuses(IllegalStateException.class, "closed", () -> translate(enIndic, "Hello .", "eng_Latn", "hin_Deva", 1));
        NativeTranslator.close(enIndic); // closing twice is harmless

        long indicEn = open(args[2], args[3]);
        equal("I will go to the market tomorrow morning .", translate(indicEn, "मैं कल सुबह बाज़ार जाऊँगा ।", "hin_Deva", "eng_Latn", 4));
        equal("This book is mine .", translate(indicEn, "यह किताब मेरी है ।", "hin_Deva", "eng_Latn", 1));
        refuses(IllegalArgumentException.class, "invalid translation arguments",
            () -> NativeTranslator.translate(indicEn, new byte[0], "hin_Deva", "eng_Latn", 0, 256));
        refuses(IllegalArgumentException.class, "invalid translation arguments",
            () -> NativeTranslator.translate(indicEn, new byte[0], "hin_Deva", "eng_Latn", 1, 4096));
        NativeTranslator.close(indicEn);

        // Damaged or misplaced regions fail with IOException, never a crash.
        refuses(IOException.class, "failed to load",
            () -> NativeTranslator.open(args[0], new String[] {"model.bin", "config.json", "source.spm"},
                new long[] {0, 0, 0}, new long[] {1000, 10, 10}, 2));
        refuses(IOException.class, "failed to load",
            () -> NativeTranslator.open("/nonexistent.zip", new String[] {"model.bin"}, new long[] {0}, new long[] {1}, 2));
        refuses(IllegalArgumentException.class, "thread", () -> NativeTranslator.open(args[0], new String[0], new long[0], new long[0], 0));
        pool.shutdown();
        System.out.println("PEAK_RSS_KB=" + rssKb() + " PID=" + ManagementFactory.getRuntimeMXBean().getPid());
        System.out.println("NATIVE_TRANSLATOR_SMOKE=PASS");
    }
}
