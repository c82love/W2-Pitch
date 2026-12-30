package com.w2.pitch;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Locale;

/**
 * 1.2.3: the calls and sound effects, each of which can be swapped for the user's own sound.
 * <p>
 * A word plays the user's own file (recorded in the app or picked from the phone) when there is one,
 * otherwise the phone's voice (TTS) reads it. 1.4.0: mitt and bat sounds are real recordings from Kenney's
 * "Impact Sounds" (CC0, free for any use, listed in the help and README), in assets/sfx; the crowd is a
 * cheer the app's makers generated themselves (no recording from anywhere else). Any of them can be swapped.
 * <p>
 * The user's files are kept only inside the app on the phone (files/voice/), never in the repository
 * or the app package.
 */
final class Voice {
    static final String[] KEYS = {"playball", "strike", "ball", "foul", "so", "bb", "hbp",
            "swing", "hit", "double", "triple", "hr", "out", "ground", "fly", "liner",
            "change", "end"};
    static final String[] WORDS = {"플레이볼", "스트라이크", "볼", "파울", "삼진 아웃", "볼넷", "몸에 맞는 공",
            "헛스윙", "안타", "2루타", "3루타", "홈런", "아웃", "땅볼", "뜬공", "라이너",
            "쓰리 아웃 체인지", "경기 끝"};
    /** where each word starts a new group in the list: 투구 / 타격 / 경기 */
    static final int GROUP_BAT = 7, GROUP_GAME = 16;
    /** words the app does not call yet (kept in the list so the user can set them up) */
    static final String[] NOT_YET = {"hbp", "triple", "liner"};

    static final String FX_MITT = "fx_mitt", FX_BAT = "fx_bat", FX_CROWD = "fx_crowd";
    static final String[] FX_KEYS = {FX_MITT, FX_BAT, FX_CROWD};
    static final String[] FX_NAMES = {"미트 소리", "배트 맞는 소리", "관중 함성"};

    /** longest recording, and the biggest file taken from the phone */
    static final int MAX_REC_MS = 5000;
    static final long MAX_FILE = 4L * 1024 * 1024;
    /** 1.3.0: longest sound taken from the phone, and the most of any sound that is played */
    static final int MAX_PLAY_MS = 8000;

    private final Context ctx;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextToSpeech tts;
    private boolean ttsReady;
    private MediaPlayer wordPlayer, fxPlayer;
    private AudioTrack mitt, bat, crowd;
    private int gen;
    private MediaRecorder rec;
    private File recTmp;
    private String recKey;

    Voice(Context c) {
        ctx = c.getApplicationContext();
        tts = new TextToSpeech(ctx, new TextToSpeech.OnInitListener() {
            @Override
            public void onInit(int status) {
                if (status != TextToSpeech.SUCCESS || tts == null) return;
                int r = tts.setLanguage(Locale.KOREAN);
                ttsReady = r >= TextToSpeech.LANG_AVAILABLE;
                if (ttsReady) {
                    tts.setSpeechRate(1.05f);
                    tts.setPitch(1.15f);
                    tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                        @Override
                        public void onStart(String id) {
                        }

                        @Override
                        public void onDone(String id) {
                            stepDone(id);
                        }

                        @Override
                        public void onError(String id) {
                            stepDone(id);
                        }
                    });
                }
            }
        });
    }

    static String word(String key) {
        for (int i = 0; i < KEYS.length; i++) if (KEYS[i].equals(key)) return WORDS[i];
        for (int i = 0; i < FX_KEYS.length; i++) if (FX_KEYS[i].equals(key)) return FX_NAMES[i];
        return key;
    }

    static boolean notYet(String key) {
        for (String k : NOT_YET) if (k.equals(key)) return true;
        return false;
    }

    File file(String key) {
        File d = new File(ctx.getFilesDir(), "voice");
        if (!d.exists()) d.mkdirs();
        return new File(d, key + ".snd");
    }

    boolean has(String key) {
        File f = file(key);
        return f.exists() && f.length() > 0;
    }

    /** 0 the app's own sound, 1 recorded here, 2 a file from the phone */
    int source(String key) {
        if (!has(key)) return 0;
        return new File(file(key).getPath() + ".rec").exists() ? 1 : 2;
    }

    void reset(String key) {
        file(key).delete();
        new File(file(key).getPath() + ".rec").delete();
    }

    // ---------------------------------------------------------------- words

    /**
     * Says the words in order. A key starting with '#' is plain text for the phone's voice.
     * When none of the words has the user's own sound, the phone's voice reads {@code fallback}
     * (the same line as before 1.2.3). Returns false when nothing could be said.
     */
    boolean say(String fallback, String... keys) {
        if (keys == null || keys.length == 0) return false;
        boolean own = false;
        for (String k : keys) if (k != null && !k.startsWith("#") && has(k)) own = true;
        stopWords();
        final int g = ++gen;
        if (!own) {
            if (!ttsReady) return false;
            StringBuilder sb = new StringBuilder();
            if (fallback != null) sb.append(fallback);
            else for (String k : keys) {
                if (k == null) continue;
                if (sb.length() > 0) sb.append(", ");
                sb.append(k.startsWith("#") ? k.substring(1) : word(k));
            }
            Bundle b = new Bundle();
            b.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f);
            tts.speak(sb.toString(), TextToSpeech.QUEUE_FLUSH, b, "w" + g + "_last");
            return true;
        }
        ArrayList<String> list = new ArrayList<String>();
        for (String k : keys) if (k != null) list.add(k);
        steps = list;
        step(g, 0);
        return true;
    }

    private ArrayList<String> steps;

    private void step(final int g, final int i) {
        if (g != gen || steps == null || i >= steps.size()) return;
        String k = steps.get(i);
        if (!k.startsWith("#") && has(k)) {
            try {
                releaseWordPlayer();
                MediaPlayer mp = new MediaPlayer();
                mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
                mp.setDataSource(file(k).getPath());
                mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                    @Override
                    public void onCompletion(MediaPlayer m) {
                        step(g, i + 1);
                    }
                });
                mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                    @Override
                    public boolean onError(MediaPlayer m, int what, int extra) {
                        step(g, i + 1);
                        return true;
                    }
                });
                mp.prepare();
                mp.start();
                wordPlayer = mp;
                final MediaPlayer started = mp;
                ui.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        // 1.3.0: a long file stops after 8 seconds and the next word goes on
                        if (g == gen && wordPlayer == started) {
                            releaseWordPlayer();
                            step(g, i + 1);
                        }
                    }
                }, MAX_PLAY_MS);
                return;
            } catch (Exception e) {
                // a broken file: the phone's voice says the word instead
            }
        }
        if (!ttsReady) {
            step(g, i + 1);
            return;
        }
        Bundle b = new Bundle();
        b.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f);
        tts.speak(k.startsWith("#") ? k.substring(1) : word(k), TextToSpeech.QUEUE_FLUSH, b, "w" + g + "_" + i);
    }

    private void stepDone(String id) {
        if (id == null || !id.startsWith("w")) return;
        int u = id.indexOf('_');
        if (u < 0) return;
        try {
            final int g = Integer.parseInt(id.substring(1, u));
            String rest = id.substring(u + 1);
            if ("last".equals(rest)) return;
            final int i = Integer.parseInt(rest);
            ui.post(new Runnable() {
                @Override
                public void run() {
                    step(g, i + 1);
                }
            });
        } catch (NumberFormatException ignored) {
        }
    }

    void stopWords() {
        gen++;
        steps = null;
        releaseWordPlayer();
        if (tts != null && ttsReady) tts.stop();
    }

    private void releaseWordPlayer() {
        if (wordPlayer != null) {
            try {
                wordPlayer.release();
            } catch (RuntimeException ignored) {
            }
            wordPlayer = null;
        }
    }

    // ---------------------------------------------------------------- sound effects

    /** Plays a sound effect: the user's file, or the app's own mitt / bat sound. False if it has none. */
    boolean fx(String key, float vol) {
        if (has(key)) {
            try {
                if (fxPlayer != null) fxPlayer.release();
                MediaPlayer mp = new MediaPlayer();
                mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
                mp.setDataSource(file(key).getPath());
                mp.prepare();
                mp.setVolume(vol, vol);
                mp.start();
                fxPlayer = mp;
                final MediaPlayer started = mp;
                ui.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (fxPlayer == started) {
                            try {
                                started.release();
                            } catch (RuntimeException ignored) {
                            }
                            fxPlayer = null;
                        }
                    }
                }, MAX_PLAY_MS);
                return true;
            } catch (Exception e) {
                // fall back to the app's own sound below
            }
        }
        if (FX_MITT.equals(key)) {
            if (mitt == null) mitt = asset("sfx/mitt.wav", false);
            return replay(mitt, vol);
        }
        if (FX_BAT.equals(key)) {
            if (bat == null) bat = asset("sfx/bat.wav", false);
            return replay(bat, vol);
        }
        if (FX_CROWD.equals(key)) {
            if (crowd == null) crowd = asset("sfx/crowd.wav", true);
            return replay(crowd, vol);
        }
        return false;
    }

    /** 1.4.0: the app's own sound from assets (16-bit PCM WAV); the old made-in-code sound if it can't be read. */
    private AudioTrack asset(String name, boolean isCrowd) {
        try {
            InputStream in = ctx.getAssets().open(name);
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int k;
            while ((k = in.read(b)) > 0) bo.write(b, 0, k);
            in.close();
            byte[] d = bo.toByteArray();
            int rate = RATE, pos = 12, dataAt = -1, dataLen = 0, ch = 1, bits = 16;
            while (pos + 8 <= d.length) {
                String id = new String(d, pos, 4, "US-ASCII");
                int len = (d[pos + 4] & 255) | (d[pos + 5] & 255) << 8 | (d[pos + 6] & 255) << 16 | (d[pos + 7] & 255) << 24;
                if ("fmt ".equals(id)) {
                    ch = (d[pos + 10] & 255) | (d[pos + 11] & 255) << 8;
                    rate = (d[pos + 12] & 255) | (d[pos + 13] & 255) << 8 | (d[pos + 14] & 255) << 16 | (d[pos + 15] & 255) << 24;
                    bits = (d[pos + 22] & 255) | (d[pos + 23] & 255) << 8;
                } else if ("data".equals(id)) {
                    dataAt = pos + 8;
                    dataLen = Math.min(len, d.length - dataAt);
                    break;
                }
                pos += 8 + len + (len & 1);
            }
            if (dataAt < 0 || bits != 16 || ch != 1) throw new java.io.IOException("not mono 16-bit");
            short[] pcm = new short[dataLen / 2];
            for (int i = 0; i < pcm.length; i++) pcm[i] = (short) ((d[dataAt + 2 * i] & 255) | d[dataAt + 2 * i + 1] << 8);
            return track(pcm, rate);
        } catch (Exception e) {
            if (isCrowd) return null;
            return track(name.contains("mitt") ? synthMitt() : synthBat(), RATE);
        }
    }

    /** 1.4.0: a sound effect at a share of full volume (the crowd is softer for a hit than a home run). */
    boolean fx(String key) {
        return fx(key, 1f);
    }

    private static final int RATE = 44100;

    private static AudioTrack track(short[] pcm, int rate) {
        try {
            AudioTrack t = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_GAME)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(pcm.length * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build();
            t.write(pcm, 0, pcm.length);
            return t;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean replay(AudioTrack t, float vol) {
        if (t == null) return false;
        try {
            t.stop();
            t.setVolume(Math.max(0f, Math.min(1f, vol)));
            t.reloadStaticData();
            t.play();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** a leather "pop": a low thump with a short burst of muffled noise */
    static short[] synthMitt() {
        int n = (int) (RATE * 0.16f);
        float[] s = new float[n];
        java.util.Random r = new java.util.Random(7);
        float lp = 0;
        for (int i = 0; i < n; i++) {
            float t = i / (float) RATE;
            float attack = Math.min(1f, t / 0.0015f);
            float noise = r.nextFloat() * 2f - 1f;
            lp += 0.35f * (noise - lp); // soften the noise
            float thump = (float) Math.sin(2 * Math.PI * (130 + 90 * Math.exp(-t / 0.01)) * t) * (float) Math.exp(-t / 0.035);
            float slap = lp * (float) Math.exp(-t / 0.012);
            float body = (float) Math.sin(2 * Math.PI * 420 * t) * (float) Math.exp(-t / 0.018) * 0.35f;
            s[i] = attack * (0.75f * thump + 0.9f * slap + body);
        }
        return toPcm(s, 0.9f);
    }

    /** a wooden "crack": a sharp click with a few ringing tones that die away fast */
    static short[] synthBat() {
        int n = (int) (RATE * 0.22f);
        float[] s = new float[n];
        java.util.Random r = new java.util.Random(11);
        float prev = 0;
        for (int i = 0; i < n; i++) {
            float t = i / (float) RATE;
            float noise = r.nextFloat() * 2f - 1f;
            float hp = noise - prev; // brighter noise
            prev = noise;
            float click = hp * (float) Math.exp(-t / 0.004);
            float ring = (float) (Math.sin(2 * Math.PI * 1180 * t) * 0.6 + Math.sin(2 * Math.PI * 1930 * t) * 0.45
                    + Math.sin(2 * Math.PI * 2870 * t) * 0.3) * (float) Math.exp(-t / 0.028);
            float knock = (float) Math.sin(2 * Math.PI * 240 * t) * (float) Math.exp(-t / 0.02) * 0.5f;
            s[i] = 1.1f * click + 0.55f * ring + knock;
        }
        return toPcm(s, 0.95f);
    }

    private static short[] toPcm(float[] s, float peak) {
        float max = 1e-6f;
        for (float v : s) max = Math.max(max, Math.abs(v));
        short[] o = new short[s.length];
        int fade = Math.min(s.length / 4, (int) (RATE * 0.01f));
        for (int i = 0; i < s.length; i++) {
            float v = s[i] / max * peak;
            int left = s.length - 1 - i;
            if (left < fade) v *= left / (float) fade;
            o[i] = (short) Math.round(v * 32000f);
        }
        return o;
    }

    // ---------------------------------------------------------------- the user's own sounds

    /** Copies a sound picked on the phone in as this word's sound. Null when it worked, else why not. */
    String importFrom(Uri uri, String key) {
        File tmp = new File(file(key).getPath() + ".tmp");
        try {
            InputStream in = ctx.getContentResolver().openInputStream(uri);
            if (in == null) return "파일을 열 수 없어요";
            FileOutputStream out = new FileOutputStream(tmp);
            byte[] buf = new byte[16384];
            long total = 0;
            int n;
            try {
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_FILE) {
                        out.close();
                        in.close();
                        tmp.delete();
                        return "4MB보다 작은 소리 파일만 넣을 수 있어요";
                    }
                    out.write(buf, 0, n);
                }
            } finally {
                out.close();
                in.close();
            }
            int ms = durationMs(tmp);
            if (ms <= 0) {
                tmp.delete();
                return "이 폰에서 재생할 수 없는 파일이에요 (mp3, m4a, wav, ogg를 써 주세요)";
            }
            if (ms > MAX_PLAY_MS) {
                tmp.delete();
                return "8초보다 짧은 소리 파일만 넣을 수 있어요 (이 파일은 " + Math.round(ms / 1000f) + "초)";
            }
            File f = file(key);
            f.delete();
            new File(f.getPath() + ".rec").delete();
            if (!tmp.renameTo(f)) return "파일을 저장하지 못했어요";
            return null;
        } catch (Exception e) {
            tmp.delete();
            return "파일을 넣지 못했어요";
        }
    }

    private static boolean playable(File f) {
        return durationMs(f) > 0;
    }

    /** length of a sound file in ms, 0 when the phone can't play it */
    private static int durationMs(File f) {
        MediaPlayer mp = new MediaPlayer();
        try {
            mp.setDataSource(f.getPath());
            mp.prepare();
            return Math.max(0, mp.getDuration());
        } catch (Exception e) {
            return 0;
        } finally {
            mp.release();
        }
    }

    boolean recording() {
        return rec != null;
    }

    String recordingKey() {
        return recKey;
    }

    /** Starts recording this word (at most 5 seconds); {@code done} runs when it stops by itself. */
    boolean startRecord(String key, final Runnable done) {
        stopRecord(false);
        stopWords();
        recTmp = new File(file(key).getPath() + ".rtmp");
        recKey = key;
        try {
            MediaRecorder m = new MediaRecorder();
            m.setAudioSource(MediaRecorder.AudioSource.MIC);
            m.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            m.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            m.setAudioSamplingRate(44100);
            m.setAudioEncodingBitRate(96000);
            m.setMaxDuration(MAX_REC_MS);
            m.setOutputFile(recTmp.getPath());
            m.setOnInfoListener(new MediaRecorder.OnInfoListener() {
                @Override
                public void onInfo(MediaRecorder mr, int what, int extra) {
                    if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) {
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                stopRecord(true);
                                if (done != null) done.run();
                            }
                        });
                    }
                }
            });
            m.prepare();
            m.start();
            rec = m;
            return true;
        } catch (Exception e) {
            rec = null;
            recKey = null;
            if (recTmp != null) recTmp.delete();
            return false;
        }
    }

    /** Stops recording; keeps it as the word's sound when {@code keep}. */
    boolean stopRecord(boolean keep) {
        if (rec == null) return false;
        boolean ok = false;
        try {
            rec.stop();
            ok = true;
        } catch (RuntimeException e) {
            // stopped too soon: nothing usable was recorded
        }
        try {
            rec.release();
        } catch (RuntimeException ignored) {
        }
        rec = null;
        String key = recKey;
        recKey = null;
        if (keep && ok && key != null && recTmp != null && recTmp.length() > 0 && playable(recTmp)) {
            File f = file(key);
            f.delete();
            if (recTmp.renameTo(f)) {
                try {
                    new File(f.getPath() + ".rec").createNewFile();
                } catch (Exception ignored) {
                }
                return true;
            }
        }
        if (recTmp != null) recTmp.delete();
        return false;
    }

    void release() {
        stopRecord(false);
        stopWords();
        if (fxPlayer != null) fxPlayer.release();
        fxPlayer = null;
        if (mitt != null) mitt.release();
        if (bat != null) bat.release();
        if (crowd != null) crowd.release();
        mitt = bat = crowd = null;
        if (tts != null) tts.shutdown();
        tts = null;
        ttsReady = false;
    }
}
