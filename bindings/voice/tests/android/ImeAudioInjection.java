package dev.unsigned.voiceinjection;

import android.app.Instrumentation;
import android.os.Bundle;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Disposable test APK only. Runs inside the debug IME's process (same debug signing key) and
 * sets VoiceInput.debugInjectedPcm, so tapping the mic key records this PCM instead of the
 * microphone. Permission, model verification, decoding and editor insertion stay real.
 * NOT live-microphone acceptance. Clears the injection and exits after `seconds`.
 */
public final class ImeAudioInjection extends Instrumentation {
    private Bundle arguments;

    @Override public void onCreate(Bundle args) { arguments = args; start(); }

    @Override public void onStart() {
        Bundle result = new Bundle();
        java.lang.reflect.Field field = null;
        try {
            byte[] bytes;
            try (InputStream in = getContext().getAssets().open(arguments.getString("asset", "speech.pcm"));
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[65536]; int n;
                while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                bytes = out.toByteArray();
            }
            ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            short[] pcm = new short[bytes.length / 2];
            for (int i = 0; i < pcm.length; i++) pcm[i] = buffer.getShort();
            field = Class.forName("in.unsigned.keyboard.voice.VoiceInput", true, getTargetContext().getClassLoader())
                .getField("debugInjectedPcm");
            field.set(null, pcm);
            result.putInt("injected_samples", pcm.length);
            sendStatus(1, result);
            long until = SystemClock.elapsedRealtime() + 1000L * Integer.parseInt(arguments.getString("seconds", "240"));
            while (SystemClock.elapsedRealtime() < until) SystemClock.sleep(500);
            field.set(null, null);
            result.putString("status", "injection window closed");
            finish(-1, result);
        } catch (Throwable failure) {
            try { if (field != null) field.set(null, null); } catch (Throwable ignored) { }
            result.putString("failure", failure.toString());
            finish(0, result);
        }
    }
}
