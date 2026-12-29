package com.w2.pitch;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;

/**
 * 1.3.7, the fast mode's full-speed road. In the phone's fast (slow-motion) mode the camera sends
 * every frame only to a video recorder; the screen kind of picture gets about a quarter of them
 * (S25+: 120 asked, 30 arrived). So the camera's second picture goes to the phone's video encoder,
 * which squeezes every frame, and a video decoder at once opens each one again onto the graphics
 * part (GlReader), which hands it to the ball finder. Each frame keeps the camera's own time.
 * When the ball finder can't keep up, the oldest waiting frames are skipped and counted.
 */
final class CodecPipe {

    interface Fail {
        /** On this class's thread. */
        void onCodecFail(String why);
    }

    private static final String AVC = "video/avc";

    private HandlerThread thread;
    private Handler h;
    private MediaCodec enc, dec;
    private Surface encSurface, out;
    private Fail fail;
    private int w, hgt;
    private volatile boolean closed;

    private final ArrayDeque<byte[]> pkts = new ArrayDeque<byte[]>();
    private final ArrayDeque<Long> pktTs = new ArrayDeque<Long>();
    private final ArrayDeque<Integer> decIn = new ArrayDeque<Integer>();
    private final ArrayDeque<Integer> decOut = new ArrayDeque<Integer>();
    private boolean glBusy;
    private long renderAt;

    /** frames the encoder gave, frames skipped because the ball finder was still busy */
    volatile long encoded, skipped;
    /** 1.3.8: frames a second the encoder really got from the camera (by the frames' own times) */
    volatile float encFps;
    private long encWinStart, lastEncTs;
    private int encWin;

    /**
     * Sets up the encoder (and, once it says how it squeezes, the decoder drawing onto out).
     * Returns the surface for the camera, or null with why in failWhy[0].
     */
    Surface start(int width, int height, int fps, Surface decodeTo, Fail f, String[] failWhy) {
        w = width;
        hgt = height;
        out = decodeTo;
        fail = f;
        thread = new HandlerThread("w2-codec");
        thread.start();
        h = new Handler(thread.getLooper());
        try {
            enc = MediaCodec.createEncoderByType(AVC);
        } catch (Throwable e) {
            failWhy[0] = "영상 압축기 없음";
            release();
            return null;
        }
        enc.setCallback(new MediaCodec.Callback() {
            @Override
            public void onInputBufferAvailable(MediaCodec c, int i) {
            }

            @Override
            public void onOutputBufferAvailable(MediaCodec c, int i, MediaCodec.BufferInfo info) {
                encOut(c, i, info);
            }

            @Override
            public void onError(MediaCodec c, MediaCodec.CodecException e) {
                die("영상 압축기 오류");
            }

            @Override
            public void onOutputFormatChanged(MediaCodec c, MediaFormat fmt) {
                makeDecoder(fmt);
            }
        }, h);
        String err = null;
        // with the speed hints first; some encoders refuse those, then without
        for (int pass = 0; pass < 2 && enc != null; pass++) {
            MediaFormat fmt = MediaFormat.createVideoFormat(AVC, w, hgt);
            fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            fmt.setInteger(MediaFormat.KEY_BIT_RATE, Math.min(40_000_000, Math.max(8_000_000, (int) (w * (long) hgt * fps / 7))));
            fmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            if (pass == 0) {
                fmt.setInteger("operating-rate", fps);
                fmt.setInteger("priority", 0);
                fmt.setInteger("latency", 1);
            }
            try {
                enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                encSurface = enc.createInputSurface();
                enc.start();
                err = null;
                break;
            } catch (Throwable e) {
                err = "영상 압축기 준비 실패 (" + w + "×" + hgt + " " + fps + "fps)";
                try {
                    enc.reset();
                    enc.setCallback(null);
                } catch (Throwable ignored) {
                }
                if (pass == 0) {
                    // reset() drops the callback: set it again for the second try
                    try {
                        final MediaCodec e2 = enc;
                        e2.setCallback(new MediaCodec.Callback() {
                            @Override
                            public void onInputBufferAvailable(MediaCodec c, int i) {
                            }

                            @Override
                            public void onOutputBufferAvailable(MediaCodec c, int i, MediaCodec.BufferInfo info) {
                                encOut(c, i, info);
                            }

                            @Override
                            public void onError(MediaCodec c, MediaCodec.CodecException ex) {
                                die("영상 압축기 오류");
                            }

                            @Override
                            public void onOutputFormatChanged(MediaCodec c, MediaFormat fmt2) {
                                makeDecoder(fmt2);
                            }
                        }, h);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        if (err != null || encSurface == null) {
            failWhy[0] = err != null ? err : "영상 압축기 준비 실패";
            release();
            return null;
        }
        return encSurface;
    }

    /** encoder thread (this class's) */
    private void encOut(MediaCodec c, int i, MediaCodec.BufferInfo info) {
        if (closed) return;
        try {
            if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0) {
                ByteBuffer b = c.getOutputBuffer(i);
                byte[] data = new byte[info.size];
                b.position(info.offset);
                b.limit(info.offset + info.size);
                b.get(data);
                pkts.add(data);
                pktTs.add(info.presentationTimeUs);
                encoded++;
                long t = info.presentationTimeUs;
                if (t > lastEncTs) {
                    lastEncTs = t;
                    if (encWinStart == 0) {
                        encWinStart = t;
                        encWin = 0;
                    }
                    encWin++;
                    if (t - encWinStart >= 1_000_000L) {
                        encFps = encWin * 1e6f / (t - encWinStart);
                        encWinStart = t;
                        encWin = 0;
                    }
                }
            }
            c.releaseOutputBuffer(i, false);
        } catch (Throwable e) {
            die("영상 압축기 오류");
            return;
        }
        if (pkts.size() > 240) {
            die("영상 풀기가 못 따라감");
            return;
        }
        pump();
    }

    private void makeDecoder(MediaFormat encFmt) {
        if (closed || dec != null) return;
        try {
            dec = MediaCodec.createDecoderByType(AVC);
        } catch (Throwable e) {
            die("영상 풀기 없음");
            return;
        }
        dec.setCallback(new MediaCodec.Callback() {
            @Override
            public void onInputBufferAvailable(MediaCodec c, int i) {
                if (closed) return;
                decIn.add(i);
                pump();
            }

            @Override
            public void onOutputBufferAvailable(MediaCodec c, int i, MediaCodec.BufferInfo info) {
                if (closed) return;
                if (info.size <= 0 && (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
                decOut.add(i);
                renderNext();
            }

            @Override
            public void onError(MediaCodec c, MediaCodec.CodecException e) {
                die("영상 풀기 오류");
            }

            @Override
            public void onOutputFormatChanged(MediaCodec c, MediaFormat f) {
            }
        }, h);
        String err = "영상 풀기 준비 실패";
        for (int pass = 0; pass < 2; pass++) {
            MediaFormat f = MediaFormat.createVideoFormat(AVC, w, hgt);
            ByteBuffer c0 = encFmt.getByteBuffer("csd-0"), c1 = encFmt.getByteBuffer("csd-1");
            if (c0 != null) f.setByteBuffer("csd-0", c0);
            if (c1 != null) f.setByteBuffer("csd-1", c1);
            if (pass == 0) {
                f.setInteger("low-latency", 1);
                f.setInteger("priority", 0);
            }
            try {
                dec.configure(f, out, null, 0);
                dec.start();
                err = null;
                break;
            } catch (Throwable e) {
                try {
                    dec.release();
                } catch (Throwable ignored) {
                }
                dec = null;
                if (pass == 0) {
                    try {
                        dec = MediaCodec.createDecoderByType(AVC);
                        final MediaCodec d2 = dec;
                        d2.setCallback(new MediaCodec.Callback() {
                            @Override
                            public void onInputBufferAvailable(MediaCodec c, int i) {
                                if (closed) return;
                                decIn.add(i);
                                pump();
                            }

                            @Override
                            public void onOutputBufferAvailable(MediaCodec c, int i, MediaCodec.BufferInfo info) {
                                if (closed) return;
                                if (info.size <= 0 && (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
                                decOut.add(i);
                                renderNext();
                            }

                            @Override
                            public void onError(MediaCodec c, MediaCodec.CodecException ex) {
                                die("영상 풀기 오류");
                            }

                            @Override
                            public void onOutputFormatChanged(MediaCodec c, MediaFormat f2) {
                            }
                        }, h);
                    } catch (Throwable e2) {
                        break;
                    }
                }
            }
        }
        if (err != null) die(err);
    }

    /** packets waiting + free decoder inputs: feed them in order */
    private void pump() {
        if (closed || dec == null) return;
        try {
            while (!pkts.isEmpty() && !decIn.isEmpty()) {
                int i = decIn.poll();
                byte[] data = pkts.poll();
                long ts = pktTs.poll();
                ByteBuffer b = dec.getInputBuffer(i);
                b.clear();
                b.put(data);
                dec.queueInputBuffer(i, 0, data.length, ts, 0);
            }
        } catch (Throwable e) {
            die("영상 풀기 오류");
        }
    }

    /** One opened frame at a time onto the graphics part; the newest wins when the ball finder is behind. */
    private void renderNext() {
        if (closed || dec == null) return;
        // the graphics part never said it was done (a lost frame): don't wait forever
        if (glBusy && SystemClock.uptimeMillis() - renderAt > 120) glBusy = false;
        if (glBusy) return;
        try {
            while (decOut.size() > 2) {
                dec.releaseOutputBuffer(decOut.poll(), false);
                skipped++;
            }
            Integer i = decOut.poll();
            if (i == null) return;
            glBusy = true;
            renderAt = SystemClock.uptimeMillis();
            dec.releaseOutputBuffer(i, true);
        } catch (Throwable e) {
            die("영상 풀기 오류");
        }
    }

    /** The graphics part finished one frame (any thread). */
    void frameDone() {
        Handler hh = h;
        if (hh == null) return;
        hh.post(new Runnable() {
            @Override
            public void run() {
                glBusy = false;
                renderNext();
            }
        });
    }

    private void die(String why) {
        if (closed) return;
        Fail f = fail;
        release();
        if (f != null) f.onCodecFail(why);
    }

    void release() {
        if (closed) return;
        closed = true;
        final Handler hh = h;
        final HandlerThread t = thread;
        final MediaCodec e = enc, d = dec;
        final Surface s = encSurface;
        h = null;
        thread = null;
        enc = null;
        dec = null;
        encSurface = null;
        Runnable r = new Runnable() {
            @Override
            public void run() {
                try {
                    if (e != null) e.stop();
                } catch (Throwable ignored) {
                }
                try {
                    if (e != null) e.release();
                } catch (Throwable ignored) {
                }
                try {
                    if (d != null) d.stop();
                } catch (Throwable ignored) {
                }
                try {
                    if (d != null) d.release();
                } catch (Throwable ignored) {
                }
                try {
                    if (s != null) s.release();
                } catch (Throwable ignored) {
                }
                if (t != null) t.quitSafely();
            }
        };
        // on this class's own thread, after the callback now running (codecs may not stop inside one)
        if (hh != null) hh.post(r);
        else r.run();
    }
}
