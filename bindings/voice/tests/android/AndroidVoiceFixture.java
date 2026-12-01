package dev.unsigned.voicefixture;

import android.app.Instrumentation;
import android.os.Bundle;
import android.os.Debug;
import android.os.Looper;
import android.os.SystemClock;
import android.net.Uri;
import in.unsigned.keyboard.voice.NativeWhisper;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.CancellationException;

/** Standalone test APK only. Injects licensed PCM at the decoder boundary, NOT a mic test. */
public final class AndroidVoiceFixture extends Instrumentation {
    private Bundle arguments;
    @Override public void onCreate(Bundle args) { arguments = args; start(); }
    private File copy(String uri, String name) throws Exception {
        File out = new File(getTargetContext().getCacheDir(), name);
        try (InputStream in = getTargetContext().getContentResolver().openInputStream(Uri.parse(uri));
             FileOutputStream stream = new FileOutputStream(out)) {
            byte[] buffer = new byte[65536];
            int read;
            while ((read = in.read(buffer)) != -1) stream.write(buffer, 0, read);
        }
        return out;
    }
    private void equal(String expected, String actual) {
        if (!expected.equals(actual)) throw new AssertionError("expected=" + expected + "; actual=" + actual);
    }
    @Override public void onStart() {
        Bundle result = new Bundle();
        File model = null, pcm = null;
        try {
            if (Looper.myLooper() == Looper.getMainLooper()) throw new AssertionError("UI thread inference");
            getUiAutomation().adoptShellPermissionIdentity();
            model = copy(arguments.getString("model_uri"), "fixture-model.bin");
            pcm = copy(arguments.getString("pcm_uri"), "fixture.pcm");
            getUiAutomation().dropShellPermissionIdentity();
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream source = new java.io.FileInputStream(model)) {
                byte[] chunk = new byte[65536]; int size;
                while ((size = source.read(chunk)) != -1) digest.update(chunk, 0, size);
            }
            byte[] hash = digest.digest();
            StringBuilder hex = new StringBuilder();
            for (byte value : hash) hex.append(String.format(Locale.ROOT, "%02x", value & 255));
            equal(arguments.getString("model_sha256"), hex.toString());
            result.putString("model_sha256", hex.toString());
            byte[] bytes = Files.readAllBytes(pcm.toPath());
            ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            float[] audio = new float[bytes.length / 2];
            for (int i = 0; i < audio.length; i++) audio[i] = buffer.getShort() / 32768f;
            long started = SystemClock.elapsedRealtime(), cpu = Debug.threadCpuTimeNanos();
            String language = arguments.getString("language", "en");
            int threads = Integer.parseInt(arguments.getString("threads", "4"));
            String expected = arguments.getString("expect");
            try (NativeWhisper engine = NativeWhisper.open(model.toString())) {
                long decodedAt = SystemClock.elapsedRealtime();
                String text = engine.decode(audio, language, "", threads).trim();
                result.putString("transcript", text);
                result.putLong("decode_ms", SystemClock.elapsedRealtime() - decodedAt);
                result.putInt("threads", threads);
                if (expected != null) {
                    equal(expected, text.toLowerCase(Locale.ROOT).replaceAll("[^a-z ]", "").replaceAll(" +", " ").trim());
                }
                equal("", engine.decode(new float[480000], language, "", threads));
                equal("", engine.decode(java.util.Arrays.copyOf(audio, 1600), language, "", threads));
                result.putLong("pss_kib_loaded", Debug.getPss());
                engine.cancel();
                try { engine.decode(audio, language, "", threads); throw new AssertionError("cancel returned text"); }
                catch (CancellationException cancelled) { result.putString("cancel", "no transcript"); }
            }
            result.putLong("load_decode_close_ms", SystemClock.elapsedRealtime() - started);
            result.putLong("instrumentation_thread_cpu_ms", (Debug.threadCpuTimeNanos() - cpu) / 1_000_000);
            result.putString("status", "PASS: injected PCM; no live mic or IME UI acceptance");
            finish(-1, result);
        } catch (Throwable failure) {
            result.putString("failure", failure.toString()); finish(0, result);
        } finally {
            getUiAutomation().dropShellPermissionIdentity();
            if (model != null) model.delete();
            if (pcm != null) pcm.delete();
        }
    }
}
