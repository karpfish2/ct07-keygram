package io.github.keygram;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaRecorder;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;

/**
 * Запись «кружка»: кадры превью камеры (NV21) → центральный квадрат, поворот (и зеркало для фронтальной,
 * как на экране) → H.264 S×S; микрофон → AAC; всё в MP4 через MediaMuxer.
 * Методы видео зовутся из потока камеры; звук пишет свой поток.
 */
final class NoteRecorder {
    static final int SIDE = 240;
    private static final int RATE = 44100;

    private final File out, thumb;
    private final int rot;
    private final boolean mirror;
    private MediaCodec venc, aenc;
    private MediaMuxer mux;
    private int vTrack = -1, aTrack = -1, colorFormat;
    private boolean muxStarted, audioWanted;
    private final ArrayList<Object[]> pending = new ArrayList<>();
    private final MediaCodec.BufferInfo vInfo = new MediaCodec.BufferInfo();
    private long t0 = -1;
    private volatile long lastVideoUs = -1;
    private volatile boolean audioRun;
    private Thread audioThread;
    private byte[] y, u, v;
    private boolean thumbDone;
    int thumbW, thumbH;

    NoteRecorder(File out, File thumb, int rotation, boolean mirror) {
        this.out = out;
        this.thumb = thumb;
        this.rot = rotation;
        this.mirror = mirror;
    }

    void start(boolean withAudio) throws Exception {
        y = new byte[SIDE * SIDE];
        u = new byte[SIDE * SIDE / 4];
        v = new byte[SIDE * SIDE / 4];
        mux = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        venc = createVideo();
        audioWanted = withAudio;
        if (withAudio) {
            try {
                startAudio();
            } catch (Exception e) {
                Log.e(Tg.TAG, "audio: " + e);
                audioWanted = false;
            }
        }
    }

    private MediaCodec createVideo() throws Exception {
        MediaCodec c;
        try {
            c = MediaCodec.createByCodecName("OMX.google.h264.encoder"); // программный: предсказуемая раскладка кадра
        } catch (Exception e) {
            c = MediaCodec.createEncoderByType("video/avc");
        }
        int[] formats = c.getCodecInfo().getCapabilitiesForType("video/avc").colorFormats;
        colorFormat = 0;
        for (int f : formats) if (f == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible) colorFormat = f;
        if (colorFormat == 0) for (int f : formats) if (f == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) colorFormat = f;
        if (colorFormat == 0) for (int f : formats) if (f == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar) colorFormat = f;
        if (colorFormat == 0) colorFormat = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar;
        MediaFormat f = MediaFormat.createVideoFormat("video/avc", SIDE, SIDE);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat);
        f.setInteger(MediaFormat.KEY_BIT_RATE, 500000);
        f.setInteger(MediaFormat.KEY_FRAME_RATE, 24);
        f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        c.start();
        Log.e(Tg.TAG, "note: " + c.getName() + " color " + colorFormat);
        return c;
    }

    private void startAudio() throws Exception {
        int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        final AudioRecord rec = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 8192) * 2);
        if (rec.getState() != AudioRecord.STATE_INITIALIZED) { rec.release(); throw new Exception("AudioRecord"); }
        MediaFormat f = MediaFormat.createAudioFormat("audio/mp4a-latm", RATE, 1);
        f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        f.setInteger(MediaFormat.KEY_BIT_RATE, 64000);
        f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 8192);
        aenc = MediaCodec.createEncoderByType("audio/mp4a-latm");
        aenc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        aenc.start();
        rec.startRecording();
        audioRun = true;
        audioThread = new Thread(new Runnable() {
            @Override
            public void run() {
                audioLoop(rec);
            }
        }, "note-audio");
        audioThread.start();
    }

    private void audioLoop(AudioRecord rec) {
        byte[] buf = new byte[4096];
        long samples = 0, startUs = Long.MIN_VALUE, lastPts = 0;
        try {
            while (true) {
                boolean stop = !audioRun;
                int n = 0;
                if (!stop) {
                    n = rec.read(buf, 0, buf.length);
                    if (n < 0) n = 0;
                }
                long base = t0Us();
                if (!stop && (base < 0 || n == 0)) { // видео ещё не началось — звук до первого кадра не нужен
                    drainAudio(false);
                    continue;
                }
                if (!stop && startUs == Long.MIN_VALUE) startUs = System.nanoTime() / 1000 - (n / 2) * 1000000L / RATE - base;
                long pts = stop ? lastPts + 1 : startUs + samples * 1000000L / RATE;
                lastPts = pts;
                samples += n / 2;
                int i;
                while ((i = aenc.dequeueInputBuffer(10000)) < 0) drainAudio(false);
                ByteBuffer in = aenc.getInputBuffer(i);
                in.clear();
                in.put(buf, 0, n);
                aenc.queueInputBuffer(i, 0, n, Math.max(0, pts), stop ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                if (stop) {
                    while (!drainAudio(true)) { }
                    break;
                }
                drainAudio(false);
            }
        } catch (Exception e) {
            Log.e(Tg.TAG, "audio loop: " + e);
        } finally {
            try { rec.stop(); } catch (Exception ignored) { }
            rec.release();
        }
    }

    private final MediaCodec.BufferInfo aInfo = new MediaCodec.BufferInfo();

    /** Забрать готовое из AAC-кодера; true — дошли до конца потока. */
    private boolean drainAudio(boolean wait) {
        while (true) {
            int o = aenc.dequeueOutputBuffer(aInfo, wait ? 10000 : 0);
            if (o == MediaCodec.INFO_TRY_AGAIN_LATER) return false;
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized (this) {
                    aTrack = mux.addTrack(aenc.getOutputFormat());
                    maybeStart();
                }
            } else if (o >= 0) {
                boolean end = (aInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                if ((aInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && aInfo.size > 0) {
                    write(aTrack, aenc.getOutputBuffer(o), aInfo);
                }
                aenc.releaseOutputBuffer(o, false);
                if (end) return true;
            }
        }
    }

    private synchronized long t0Us() {
        return t0 < 0 ? -1 : t0 / 1000;
    }

    /** Кадр NV21 w×h из потока камеры. */
    void frame(byte[] nv21, int w, int h, long nanos) {
        if (venc == null) return;
        synchronized (this) {
            if (t0 < 0) t0 = nanos;
        }
        long pts = (nanos - t0) / 1000;
        if (pts <= lastVideoUs) return;
        lastVideoUs = pts;
        if (!thumbDone) { thumbDone = true; makeThumb(nv21, w, h); }
        Yuv.squareI420(nv21, w, h, rot, mirror, y, u, v, SIDE);
        int i = venc.dequeueInputBuffer(5000);
        if (i >= 0) {
            fill(i);
            venc.queueInputBuffer(i, 0, SIDE * SIDE * 3 / 2, pts, 0);
        }
        drainVideo(false);
    }

    long elapsedUs() {
        return Math.max(0, lastVideoUs);
    }

    private void fill(int index) {
        Image img = null;
        try {
            img = venc.getInputImage(index);
        } catch (Exception ignored) {
        }
        if (img != null) {
            Image.Plane[] pl = img.getPlanes();
            putPlane(pl[0], y, SIDE);
            putPlane(pl[1], u, SIDE / 2);
            putPlane(pl[2], v, SIDE / 2);
            return;
        }
        ByteBuffer b = venc.getInputBuffer(index);
        b.clear();
        b.put(y);
        if (colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar) {
            for (int k = 0; k < u.length; k++) { b.put(u[k]); b.put(v[k]); }
        } else {
            b.put(u);
            b.put(v);
        }
    }

    private static void putPlane(Image.Plane p, byte[] data, int side) {
        ByteBuffer b = p.getBuffer();
        int ps = p.getPixelStride(), rs = p.getRowStride();
        if (ps == 1) {
            for (int r = 0; r < side; r++) {
                b.position(r * rs);
                b.put(data, r * side, side);
            }
        } else {
            for (int r = 0; r < side; r++) {
                int o = r * rs;
                for (int c = 0; c < side; c++) b.put(o + c * ps, data[r * side + c]);
            }
        }
    }

    private void drainVideo(boolean eos) {
        while (true) {
            int o = venc.dequeueOutputBuffer(vInfo, eos ? 10000 : 0);
            if (o == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!eos) return;
                continue;
            }
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized (this) {
                    vTrack = mux.addTrack(venc.getOutputFormat());
                    maybeStart();
                }
            } else if (o >= 0) {
                boolean end = (vInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                if ((vInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && vInfo.size > 0) {
                    write(vTrack, venc.getOutputBuffer(o), vInfo);
                }
                venc.releaseOutputBuffer(o, false);
                if (end) return;
            }
        }
    }

    private void maybeStart() {
        if (muxStarted || vTrack < 0 || (audioWanted && aTrack < 0)) return;
        mux.start();
        muxStarted = true;
        for (Object[] s : pending) {
            MediaCodec.BufferInfo bi = (MediaCodec.BufferInfo) s[2];
            mux.writeSampleData((Integer) s[0], ByteBuffer.wrap((byte[]) s[1]), bi);
        }
        pending.clear();
    }

    private long lastAudioUs = -1;

    private synchronized void write(int track, ByteBuffer buf, MediaCodec.BufferInfo info) {
        if (info.presentationTimeUs < 0) return;
        if (track == aTrack) {
            if (info.presentationTimeUs <= lastAudioUs) return;
            lastAudioUs = info.presentationTimeUs;
        }
        buf.position(info.offset);
        buf.limit(info.offset + info.size);
        if (muxStarted) {
            mux.writeSampleData(track, buf, info);
            return;
        }
        byte[] copy = new byte[info.size];
        buf.get(copy);
        MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
        bi.set(0, info.size, info.presentationTimeUs, info.flags);
        pending.add(new Object[]{track, copy, bi});
    }

    /**
     * Остановить и дописать файл (из потока камеры). Возвращает длительность в мс или -1, если файла нет.
     */
    long stop() {
        long dur = -1;
        try {
            if (venc != null) {
                int i = venc.dequeueInputBuffer(20000);
                if (i >= 0) venc.queueInputBuffer(i, 0, 0, lastVideoUs + 1, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                drainVideo(true);
            }
        } catch (Exception e) {
            Log.e(Tg.TAG, "note stop video: " + e);
        }
        audioRun = false;
        if (audioThread != null) {
            try { audioThread.join(3000); } catch (InterruptedException ignored) { }
        }
        release();
        try {
            synchronized (this) {
                if (muxStarted) {
                    mux.stop();
                    dur = lastVideoUs / 1000;
                }
            }
        } catch (Exception e) {
            Log.e(Tg.TAG, "note mux: " + e);
            dur = -1;
        }
        try { mux.release(); } catch (Exception ignored) { }
        mux = null;
        return dur;
    }

    /** Бросить запись без файла. */
    void cancel() {
        audioRun = false;
        if (audioThread != null) {
            try { audioThread.join(3000); } catch (InterruptedException ignored) { }
        }
        release();
        try { if (mux != null) mux.release(); } catch (Exception ignored) { }
        mux = null;
        out.delete();
        thumb.delete();
    }

    private void release() {
        if (venc != null) {
            try { venc.stop(); } catch (Exception ignored) { }
            venc.release();
            venc = null;
        }
        if (aenc != null) {
            try { aenc.stop(); } catch (Exception ignored) { }
            aenc.release();
            aenc = null;
        }
    }

    /** Обложка — первый кадр тем же квадратом, что и видео. */
    private void makeThumb(byte[] nv21, int w, int h) {
        try {
            int s = Math.min(w, h);
            int x0 = ((w - s) / 2) & ~1, y0 = ((h - s) / 2) & ~1;
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            new YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(new Rect(x0, y0, x0 + s, y0 + s), 85, bo);
            byte[] jpg = bo.toByteArray();
            Bitmap b = BitmapFactory.decodeByteArray(jpg, 0, jpg.length);
            Matrix m = new Matrix();
            m.postRotate(rot);
            if (mirror) m.postScale(-1, 1);
            float k = SIDE / (float) s;
            m.postScale(k, k);
            Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
            FileOutputStream fo = new FileOutputStream(thumb);
            r.compress(Bitmap.CompressFormat.JPEG, 80, fo);
            fo.close();
            thumbW = r.getWidth();
            thumbH = r.getHeight();
            b.recycle();
            r.recycle();
        } catch (Exception e) {
            Log.e(Tg.TAG, "thumb: " + e);
            thumb.delete();
        }
    }
}
