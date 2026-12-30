package dev.tinyasr.app;

import com.k2fsa.sherpa.onnx.FastClusteringConfig;
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization;
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig;
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationSegment;
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig;
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig;
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** Purely local speaker identification, run AFTER the original WAV is closed. */
final class OfflineDiarizer {
    static final class Turn {
        final long fromMs, toMs;
        final int speaker;
        final float confidence;
        Turn(long fromMs, long toMs, int speaker, float confidence) {
            this.fromMs = fromMs; this.toMs = toMs;
            this.speaker = speaker; this.confidence = confidence;
        }
    }

    private OfflineDiarizer() {}

    private static File copyAsset(Context context, String asset, File output) throws IOException {
        if (output.isFile() && output.length() > 1024) return output;
        File temporary = new File(output.getParentFile(), output.getName() + ".partial");
        try (InputStream source = context.getAssets().open(asset);
             FileOutputStream dest = new FileOutputStream(temporary)) {
            byte[] buf = new byte[65536];
            int read;
            while ((read = source.read(buf)) != -1) dest.write(buf, 0, read);
            dest.getFD().sync();
        }
        if (!temporary.renameTo(output)) throw new IOException("Cannot install speaker model");
        return output;
    }

    static List<Turn> analyze(Context context, File wav, int expectedSpeakers) throws Exception {
        File models = new File(context.getFilesDir(), "diarization-models");
        if (!models.exists() && !models.mkdirs()) throw new IOException("Cannot prepare speaker models");
        File segmentation = copyAsset(context, "diarization/segmentation.onnx", new File(models, "segmentation.onnx"));
        File embedding = copyAsset(context, "diarization/embedding.onnx", new File(models, "embedding.onnx"));
        float[] pcm = readPcm16(wav);
        OfflineSpeakerSegmentationPyannoteModelConfig pyannote =
                new OfflineSpeakerSegmentationPyannoteModelConfig(segmentation.getAbsolutePath(), 0.1f);
        OfflineSpeakerSegmentationModelConfig seg =
                new OfflineSpeakerSegmentationModelConfig(pyannote, 2, false, "cpu");
        SpeakerEmbeddingExtractorConfig emb =
                new SpeakerEmbeddingExtractorConfig(embedding.getAbsolutePath(), 2, false, "cpu");
        FastClusteringConfig clustering =
                new FastClusteringConfig(expectedSpeakers > 0 ? expectedSpeakers : -1, 0.5f, true);
        OfflineSpeakerDiarizationConfig config =
                new OfflineSpeakerDiarizationConfig(seg, emb, clustering, 0.2f, 0.5f);
        OfflineSpeakerDiarization engine = new OfflineSpeakerDiarization(null, config);
        try {
            if (engine.sampleRate() != 16000) throw new IOException("Unexpected diarization sample rate");
            OfflineSpeakerDiarizationSegment[] result = engine.process(pcm);
            ArrayList<Turn> turns = new ArrayList<>();
            for (OfflineSpeakerDiarizationSegment t : result) {
                if (t.getEnd() <= t.getStart() || t.getSpeaker() < 0) continue;
                turns.add(new Turn(Math.round(t.getStart() * 1000f),
                        Math.round(t.getEnd() * 1000f), t.getSpeaker(), t.getConfidence()));
            }
            return turns;
        } finally { engine.release(); }
    }

    /**
     * Input is MeetingScribe's own 44-byte PCM16 mono 16-kHz WAV, not an arbitrary imported WAV.
     * A bounded array avoids unbounded OOM for exceptionally long recordings.
     */
    private static float[] readPcm16(File wav) throws IOException {
        long dataSize = wav.length() - 44;
        if (dataSize <= 0 || (dataSize & 1L) != 0 || dataSize > 16000L * 2 * 60 * 30)
            throw new IOException("Speaker analysis supports recordings up to 30 minutes");
        int count = (int) (dataSize / 2);
        float[] out = new float[count];
        try (FileInputStream in = new FileInputStream(wav)) {
            byte[] header = new byte[44];
            int got = 0;
            while (got < 44) {
                int n = in.read(header, got, 44 - got);
                if (n < 0) throw new IOException("Short WAV header");
                got += n;
            }
            if (header[0] != 'R' || header[1] != 'I' || header[2] != 'F' || header[3] != 'F'
                    || header[8] != 'W' || header[9] != 'A' || header[10] != 'V'
                    || header[11] != 'E' || header[22] != 1 || header[23] != 0
                    || header[24] != (byte) 0x80 || header[25] != 0x3e
                    || header[26] != 0 || header[27] != 0
                    || header[34] != 16 || header[35] != 0)
                throw new IOException("Unsupported WAV format");
            byte[] buffer = new byte[32768];
            int index = 0;
            while (index < count) {
                int toRead = Math.min(buffer.length, (count - index) * 2);
                int filled = 0;
                while (filled < toRead) {
                    int n = in.read(buffer, filled, toRead - filled);
                    if (n < 0) throw new IOException("Truncated WAV");
                    filled += n;
                }
                for (int p = 0; p < filled; p += 2) {
                    int sample = (short) ((buffer[p] & 0xff) | (buffer[p + 1] << 8));
                    out[index++] = sample / 32768f;
                }
            }
        }
        return out;
    }
}
