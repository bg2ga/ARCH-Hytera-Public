package cn.arch.dmr;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.ToneGenerator;
import android.os.PowerManager;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Local PTT, receive, and busy acknowledgement tones.
 *
 * <p>System tones keep the historic ToneGenerator behaviour. Optional AI Passport
 * tone-library entries are bundled as 48 kHz / 16-bit / mono PCM resources and
 * played on STREAM_SYSTEM so they cannot be muted by the voice/speaker TX gate.</p>
 */
final class PttTone {
    private static final String TAG = "ARCH-PTT-TONE";
    private static final int VOLUME = 80;
    private static final int TONE_MS = 90;
    private static final int BUSY_MS = 110;
    private static final int PCM_RATE = 48000;
    private static volatile int streamType = AudioManager.STREAM_SYSTEM;

    private static final String SYSTEM = "system";
    private static final String OFF = "off";

    // Exact same catalog for TX and RX. All 25 extracted, non-off tones are present.
    private static final String[] TONE_KEYS = {
            SYSTEM, OFF,
            "start_a", "start_b", "start_c", "start_ge_star", "start_ge_gstar400",
            "end_a", "end_b", "end_c",
            "end_motorola", "end_motorola4", "end_motorola3", "end_smartconnect",
            "end_harris", "end_harris_secure",
            "end_efjohnson", "end_efjohnson_conventional",
            "end_kenwood_nx", "end_kenwood_vp",
            "end_mototrbo", "end_mototrbo_secure",
            "end_dtr", "end_dtr600700", "end_dtr600700_secure",
            "end_dlr_curve", "end_baofeng_dm32uv"
    };
    private static final String[] TONE_LABELS = {
            "系统默认", "关闭",
            "A · 单滴（起音）", "B · 双滴（起音）", "C · 三连嘟（起音）", "GE STAR", "GE G-Star 400",
            "A · 单滴（尾音）", "B · 双滴（尾音）", "C · 三连嘟（尾音）",
            "摩托罗拉集群", "摩托罗拉集群 4 响", "摩托罗拉集群 3 响", "摩托罗拉 SmartConnect",
            "Harris 集群", "Harris 集群加密",
            "EF Johnson 集群", "EF Johnson 常规",
            "建伍 NX", "建伍 VP",
            "MOTOTRBO", "MOTOTRBO 加密",
            "摩托罗拉 DTR", "摩托罗拉 DTR 600／700", "DTR 600／700 加密",
            "摩托罗拉 DLR／Curve", "宝锋 DM-32UV"
    };

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "arch-ptt-tone");
        t.setDaemon(true);
        return t;
    });
    private static final ScheduledExecutorService CLEANER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "arch-ptt-tone-cleaner");
        t.setDaemon(true);
        return t;
    });
    private static final HashMap<Integer, byte[]> PCM_CACHE = new HashMap<>();
    private static volatile Context appContext;
    private static volatile AudioTrack activeTrack;

    private PttTone() {}

    static void setStreamType(int type) {
        if (type == AudioManager.STREAM_SYSTEM || type == AudioManager.STREAM_MUSIC) streamType = type;
    }

    static void init(Context context) {
        if (context != null) appContext = context.getApplicationContext();
    }

    static String[] toneKeys() { return TONE_KEYS.clone(); }
    static String[] toneLabels() { return TONE_LABELS.clone(); }

    static String toneLabel(String key) {
        for (int i = 0; i < TONE_KEYS.length; i++) if (TONE_KEYS[i].equals(key)) return TONE_LABELS[i];
        return TONE_LABELS[0];
    }

    /** PCM for the selected prompt, converted to the requested mono sample rate. */
    static short[] promptPcm(String key, int sampleRate) {
        String safe = key == null ? SYSTEM : key;
        if (OFF.equals(safe) || sampleRate <= 0) return new short[0];
        if (SYSTEM.equals(safe)) return generatedSystemPcm(sampleRate);
        int resId = resourceFor(safe);
        if (resId == 0) return new short[0];
        byte[] bytes = pcmFor(resId);
        if (bytes == null || bytes.length < 2) return new short[0];
        int count = bytes.length / 2;
        short[] src = new short[count];
        for (int i = 0; i < count; i++) {
            src[i] = (short) ((bytes[i * 2] & 0xff) | (bytes[i * 2 + 1] << 8));
        }
        if (sampleRate == PCM_RATE) return src;
        int outCount = Math.max(1, Math.round(count * (float) sampleRate / PCM_RATE));
        short[] out = new short[outCount];
        for (int i = 0; i < outCount; i++) {
            float srcPos = i * (float) PCM_RATE / sampleRate;
            int i0 = Math.min(count - 1, (int) srcPos);
            int i1 = Math.min(count - 1, i0 + 1);
            float frac = srcPos - i0;
            out[i] = (short) Math.round(src[i0] * (1f - frac) + src[i1] * frac);
        }
        return out;
    }

    private static short[] generatedSystemPcm(int rate) {
        int n = rate * TONE_MS / 1000;
        short[] pcm = new short[n];
        int fade = Math.max(1, rate / 200);
        for (int i = 0; i < n; i++) {
            double env = 1.0;
            if (i < fade) env = (double) i / fade;
            else if (i >= n - fade) env = (double) (n - 1 - i) / fade;
            pcm[i] = (short) Math.round(Math.sin(2.0 * Math.PI * 900.0 * i / rate)
                    * 6500.0 * Math.max(0.0, env));
        }
        return pcm;
    }

    static void txStart(String key) { play(key, ToneGenerator.TONE_PROP_ACK, 900.0, "tx-start", null); }
    static void txStop(String key) { play(key, ToneGenerator.TONE_PROP_BEEP, 700.0, "tx-end", null); }
    static void rxStart(String key) { play(key, ToneGenerator.TONE_PROP_ACK, 900.0, "rx-start", null); }
    static void rxStop(String key) { play(key, ToneGenerator.TONE_PROP_BEEP, 700.0, "rx-end", null); }
    static void preview(String key) { play(key, ToneGenerator.TONE_PROP_ACK, 900.0, "preview", null); }

    /** Play the selected transmit-start cue, then run the transmit action. */
    static void txStartThen(String key, Runnable after) {
        play(key, ToneGenerator.TONE_PROP_ACK, 900.0, "tx-start", after);
    }

    static void busy() {
        keepAwake();
        try {
            EXEC.execute(() -> {
                boolean played = playToneGenerator(ToneGenerator.TONE_PROP_NACK, BUSY_MS);
                if (played) {
                    try { Thread.sleep(BUSY_MS + 55L); } catch (InterruptedException ignored) {}
                    played = playToneGenerator(ToneGenerator.TONE_PROP_NACK, BUSY_MS);
                }
                if (!played) playFallbackPcm(420.0, BUSY_MS);
            });
        } catch (Throwable t) {
            Log.w(TAG, "busy tone queue failed", t);
        }
    }

    private static void play(String key, int systemType, double fallbackHz, String label, Runnable after) {
        keepAwake();
        String safe = key == null ? SYSTEM : key;
        if (OFF.equals(safe)) {
            runAfter(after);
            return;
        }
        if (SYSTEM.equals(safe)) {
            playSystemTone(systemType, TONE_MS, fallbackHz, label + "-system", after);
            return;
        }
        int resId = resourceFor(safe);
        if (resId == 0) {
            Log.w(TAG, "unknown tone key=" + safe + "; using system tone");
            playSystemTone(systemType, TONE_MS, fallbackHz, label + "-fallback", after);
            return;
        }
        playRawPcm(resId, label + "-" + safe, after);
    }

    private static void playSystemTone(final int type, final int durationMs, final double fallbackHz,
                                       final String label, final Runnable after) {
        try {
            EXEC.execute(() -> {
                boolean played = playToneGenerator(type, durationMs);
                if (!played) playFallbackPcm(fallbackHz, durationMs);
                Log.i(TAG, label + " completed played=" + played + " after=" + (after != null));
                runAfter(after);
            });
        } catch (Throwable t) {
            Log.w(TAG, "tone queue failed label=" + label, t);
            runAfter(after);
        }
    }

    private static void playRawPcm(final int resId, final String label, final Runnable after) {
        try {
            EXEC.execute(() -> {
                AudioTrack track = null;
                try {
                    byte[] pcm = pcmFor(resId);
                    if (pcm == null || pcm.length < 2) throw new IllegalStateException("empty PCM");
                    int min = AudioTrack.getMinBufferSize(PCM_RATE, AudioFormat.CHANNEL_OUT_MONO,
                            AudioFormat.ENCODING_PCM_16BIT);
                    int bytes = Math.max(Math.max(min, 0), pcm.length);
                    AudioAttributes attrs = new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .setLegacyStreamType(streamType)
                            .build();
                    AudioFormat format = new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(PCM_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build();
                    track = new AudioTrack(attrs, format, bytes, AudioTrack.MODE_STATIC,
                            AudioManager.AUDIO_SESSION_ID_GENERATE);
                    int written = track.write(pcm, 0, pcm.length);
                    if (written <= 0) throw new IllegalStateException("AudioTrack.write=" + written);
                    AudioTrack previous = activeTrack;
                    activeTrack = track;
                    releaseTrack(previous);
                    track.play();
                    final AudioTrack playing = track;
                    long durationMs = Math.max(1L, (pcm.length / 2L) * 1000L / PCM_RATE);
                    Log.i(TAG, label + " PCM stream=SYSTEM bytes=" + pcm.length
                            + " durationMs=" + durationMs + " after=" + (after != null));
                    CLEANER.schedule(() -> {
                        if (activeTrack == playing) activeTrack = null;
                        releaseTrack(playing);
                        runAfter(after);
                    }, durationMs + 15L, TimeUnit.MILLISECONDS);
                } catch (Throwable t) {
                    Log.w(TAG, label + " PCM failed; using system fallback", t);
                    releaseTrack(track);
                    boolean played = playToneGenerator(ToneGenerator.TONE_PROP_ACK, TONE_MS);
                    if (!played) playFallbackPcm(900.0, TONE_MS);
                    runAfter(after);
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "tone queue failed label=" + label, t);
            runAfter(after);
        }
    }

    private static byte[] pcmFor(int resId) {
        synchronized (PCM_CACHE) {
            byte[] cached = PCM_CACHE.get(resId);
            if (cached != null) return cached;
        }
        Context ctx = appContext;
        if (ctx == null) return null;
        try (InputStream in = ctx.getResources().openRawResource(resId);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            byte[] pcm = out.toByteArray();
            synchronized (PCM_CACHE) { PCM_CACHE.put(resId, pcm); }
            return pcm;
        } catch (Throwable t) {
            Log.w(TAG, "read tone resource failed id=" + resId, t);
            return null;
        }
    }

    private static int resourceFor(String key) {
        switch (key) {
            case "start_a": return R.raw.arch_tone_start_a;
            case "start_b": return R.raw.arch_tone_start_b;
            case "start_c": return R.raw.arch_tone_start_c;
            case "start_ge_star": return R.raw.arch_tone_start_ge_star;
            case "start_ge_gstar400": return R.raw.arch_tone_start_ge_gstar400;
            case "end_a": return R.raw.arch_tone_end_a;
            case "end_b": return R.raw.arch_tone_end_b;
            case "end_c": return R.raw.arch_tone_end_c;
            case "end_motorola": return R.raw.arch_tone_end_motorola;
            case "end_motorola4": return R.raw.arch_tone_end_motorola4;
            case "end_motorola3": return R.raw.arch_tone_end_motorola3;
            case "end_smartconnect": return R.raw.arch_tone_end_smartconnect;
            case "end_harris": return R.raw.arch_tone_end_harris;
            case "end_harris_secure": return R.raw.arch_tone_end_harris_secure;
            case "end_efjohnson": return R.raw.arch_tone_end_efjohnson;
            case "end_efjohnson_conventional": return R.raw.arch_tone_end_efjohnson_conventional;
            case "end_kenwood_nx": return R.raw.arch_tone_end_kenwood_nx;
            case "end_kenwood_vp": return R.raw.arch_tone_end_kenwood_vp;
            case "end_mototrbo": return R.raw.arch_tone_end_mototrbo;
            case "end_mototrbo_secure": return R.raw.arch_tone_end_mototrbo_secure;
            case "end_dtr": return R.raw.arch_tone_end_dtr;
            case "end_dtr600700": return R.raw.arch_tone_end_dtr600700;
            case "end_dtr600700_secure": return R.raw.arch_tone_end_dtr600700_secure;
            case "end_dlr_curve": return R.raw.arch_tone_end_dlr_curve;
            case "end_baofeng_dm32uv": return R.raw.arch_tone_end_baofeng_dm32uv;
            default: return 0;
        }
    }

    private static boolean playToneGenerator(int type, int durationMs) {
        ToneGenerator tone = null;
        boolean started = false;
        try {
            tone = new ToneGenerator(streamType, VOLUME);
            started = tone.startTone(type, durationMs);
            Log.i(TAG, "ToneGenerator stream=SYSTEM type=" + type
                    + " durationMs=" + durationMs + " started=" + started);
            if (started) {
                try { Thread.sleep(durationMs + 10L); } catch (InterruptedException ignored) {}
            }
        } catch (Throwable t) {
            Log.w(TAG, "ToneGenerator failed", t);
        } finally {
            if (tone != null) {
                try { tone.stopTone(); } catch (Throwable ignored) {}
                try { tone.release(); } catch (Throwable ignored) {}
            }
        }
        return started;
    }

    private static void runAfter(Runnable after) {
        if (after == null) return;
        try { after.run(); } catch (Throwable t) { Log.w(TAG, "after-tone action failed", t); }
    }

    private static void keepAwake() {
        try {
            Context ctx = appContext;
            if (ctx == null) return;
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm == null) return;
            PowerManager.WakeLock wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ARCH:PttTone");
            wake.setReferenceCounted(false);
            wake.acquire(2500L);
        } catch (Throwable ignored) {}
    }
    private static void releaseTrack(AudioTrack track) {
        if (track == null) return;
        try { track.stop(); } catch (Throwable ignored) {}
        try { track.flush(); } catch (Throwable ignored) {}
        try { track.release(); } catch (Throwable ignored) {}
    }

    /** Fallback for vendor builds that report a failed ToneGenerator start. */
    private static void playFallbackPcm(double hz, int durationMs) {
        AudioTrack track = null;
        try {
            final int rate = 16000;
            int samples = Math.max(1, rate * durationMs / 1000);
            short[] pcm = new short[samples];
            int fade = Math.max(1, rate / 200);
            for (int i = 0; i < samples; i++) {
                double envelope = 1.0;
                if (i < fade) envelope = (double) i / fade;
                else if (i >= samples - fade) envelope = (double) (samples - 1 - i) / fade;
                pcm[i] = (short) Math.round(Math.sin(2.0 * Math.PI * hz * i / rate)
                        * 8500.0 * Math.max(0.0, envelope));
            }
            int min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            int bytes = Math.max(min, samples * 2);
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .setLegacyStreamType(streamType)
                    .build();
            AudioFormat format = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build();
            track = new AudioTrack(attrs, format, bytes, AudioTrack.MODE_STATIC,
                    AudioManager.AUDIO_SESSION_ID_GENERATE);
            int written = track.write(pcm, 0, pcm.length);
            if (written <= 0) throw new IllegalStateException("AudioTrack.write=" + written);
            track.play();
            Log.i(TAG, "fallback AudioTrack stream=SYSTEM hz=" + hz
                    + " durationMs=" + durationMs + " written=" + written);
            try { Thread.sleep(durationMs + 15L); } catch (InterruptedException ignored) {}
        } catch (Throwable t) {
            Log.w(TAG, "fallback AudioTrack failed", t);
        } finally {
            releaseTrack(track);
        }
    }
}
