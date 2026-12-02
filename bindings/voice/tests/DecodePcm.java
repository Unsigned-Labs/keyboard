package in.unsigned.keyboard.voice;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

/** Evaluation utility: actual decoder output only, with no expected-text substitution. */
public final class DecodePcm {
    public static void main(String[] args) throws Exception {
        byte[] pcm = Files.readAllBytes(Path.of(args[1]));
        ByteBuffer bytes = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN);
        float[] audio = new float[pcm.length / 2];
        for (int i = 0; i < audio.length; i++) audio[i] = bytes.getShort() / 32768f;
        try (NativeWhisper engine = NativeWhisper.open(args[0])) {
            long start = System.nanoTime();
            String text = engine.decode(audio, args[2], "", 4);
            System.out.println("TRANSCRIPT=" + text.trim());
            System.out.println("AUDIO_SECONDS=" + audio.length / 16000.0);
            System.out.println("DECODE_MS=" + (System.nanoTime() - start) / 1_000_000);
        }
    }
}
