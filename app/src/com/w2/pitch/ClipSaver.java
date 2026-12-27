package com.w2.pitch;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import java.io.File;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Writes a clip as an MP4 video into the phone's gallery (Movies/W2-Pitch),
 * at its real speed, so it can be sent along to improve the ball finding.
 */
final class ClipSaver {

    /** Background thread. Returns the file name, or throws with a reason. */
    static String save(Context ctx, Clips.Clip c) throws Exception {
        String name = "W2-Pitch_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date())
                + (c.manual ? "_manual" : (c.strike ? "_S" : "_B")) + ".mp4";
        ContentResolver cr = ctx.getContentResolver();
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
            v.put("relative_path", Environment.DIRECTORY_MOVIES + "/W2-Pitch");
            v.put("is_pending", 1);
            Uri uri = cr.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new Exception("갤러리에 파일을 만들지 못했어요");
            try {
                ParcelFileDescriptor pfd = cr.openFileDescriptor(uri, "rw");
                if (pfd == null) throw new Exception("파일을 열지 못했어요");
                try {
                    // MediaMuxer(FileDescriptor, int) exists from Android 8 (API 26)
                    MediaMuxer mux = (MediaMuxer) MediaMuxer.class
                            .getConstructor(java.io.FileDescriptor.class, int.class)
                            .newInstance(pfd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                    encode(c, mux);
                } finally {
                    pfd.close();
                }
                ContentValues done = new ContentValues();
                done.put("is_pending", 0);
                cr.update(uri, done, null, null);
            } catch (Exception e) {
                cr.delete(uri, null, null);
                throw e;
            }
        } else {
            @SuppressWarnings("deprecation")
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "W2-Pitch");
            if (!dir.exists() && !dir.mkdirs()) throw new Exception("폴더를 만들지 못했어요");
            File f = new File(dir, name);
            try {
                encode(c, new MediaMuxer(f.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4));
            } catch (Exception e) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                throw e;
            }
            MediaScannerConnection.scanFile(ctx, new String[]{f.getAbsolutePath()}, new String[]{"video/mp4"}, null);
        }
        return name;
    }

    private static void encode(Clips.Clip c, MediaMuxer mux) throws Exception {
        float secs = Math.max(0.1f, c.seconds());
        int fps = Math.max(10, Math.min(60, Math.round((c.n - 1) / secs)));
        MediaFormat f = MediaFormat.createVideoFormat("video/avc", c.w, c.h);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        f.setInteger(MediaFormat.KEY_BIT_RATE, Math.max(1_000_000, c.w * c.h * fps / 6));
        f.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        MediaCodec enc = MediaCodec.createEncoderByType("video/avc");
        int track = -1;
        boolean muxing = false;
        try {
            enc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            enc.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int in = 0;
            boolean inDone = false, outDone = false;
            long t0 = c.ts[0];
            long deadline = System.currentTimeMillis() + 30000;
            while (!outDone) {
                if (System.currentTimeMillis() > deadline) throw new Exception("영상 만들기가 너무 오래 걸려요");
                if (!inDone) {
                    int ix = enc.dequeueInputBuffer(10000);
                    if (ix >= 0) {
                        if (in >= c.n) {
                            enc.queueInputBuffer(ix, 0, 0, (c.ts[c.n - 1] - t0) / 1000 + 1000, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone = true;
                        } else {
                            Image img = enc.getInputImage(ix);
                            if (img == null) throw new Exception("이 폰의 영상 만들기 방식을 쓸 수 없어요");
                            fill(img, c, in);
                            enc.queueInputBuffer(ix, 0, c.w * c.h * 3 / 2, (c.ts[in] - t0) / 1000, 0);
                            in++;
                        }
                    }
                }
                int ox = enc.dequeueOutputBuffer(info, 10000);
                if (ox == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = mux.addTrack(enc.getOutputFormat());
                    mux.start();
                    muxing = true;
                } else if (ox >= 0) {
                    ByteBuffer ob = enc.getOutputBuffer(ox);
                    boolean config = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                    if (ob != null && info.size > 0 && muxing && !config) {
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        mux.writeSampleData(track, ob, info);
                    }
                    enc.releaseOutputBuffer(ox, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true;
                }
            }
        } finally {
            try {
                enc.stop();
            } catch (Exception ignored) {
            }
            enc.release();
            try {
                if (muxing) mux.stop();
            } catch (Exception ignored) {
            }
            mux.release();
        }
    }

    private static void fill(Image img, Clips.Clip c, int i) {
        Image.Plane[] p = img.getPlanes();
        byte[] y = c.y[i], uv = c.uv[i];
        ByteBuffer by = p[0].getBuffer();
        int rs = p[0].getRowStride(), ps = p[0].getPixelStride();
        for (int r = 0; r < c.h; r++) {
            int o = r * c.w;
            if (ps == 1) {
                by.position(r * rs);
                by.put(y, o, c.w);
            } else {
                for (int x = 0; x < c.w; x++) by.put(r * rs + x * ps, y[o + x]);
            }
        }
        ByteBuffer bu = p[1].getBuffer(), bv = p[2].getBuffer();
        int urs = p[1].getRowStride(), ups = p[1].getPixelStride();
        int vrs = p[2].getRowStride(), vps = p[2].getPixelStride();
        int hw = c.w / 2, hh = c.h / 2;
        for (int r = 0; r < hh; r++) {
            int o = r * hw * 2;
            for (int x = 0; x < hw; x++) {
                bu.put(r * urs + x * ups, uv[o + x * 2]);
                bv.put(r * vrs + x * vps, uv[o + x * 2 + 1]);
            }
        }
    }
}
