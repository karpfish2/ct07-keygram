package io.github.keygram;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.LruCache;

import org.drinkless.tdlib.TdApi;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;

/**
 * Картинки (аватары, фото, стикеры): TDLib скачивает файл, декодируем в одном фоновом потоке сразу в нужный размер.
 * Кеш маленький (по байтам), сбрасывается в onTrimMemory.
 */
final class Images implements Tg.Listener {
    interface Sink {
        void onImage();
    }

    private static final class Req {
        final String key;
        final int w, h;
        final boolean alpha;

        Req(String key, int w, int h, boolean alpha) {
            this.key = key;
            this.w = w;
            this.h = h;
            this.alpha = alpha;
        }
    }

    private final Tg tg;
    private final Sink sink;
    private final Handler bg;
    private final HandlerThread thread;
    private final HashSet<String> pending = new HashSet<>();
    private final HashMap<Integer, ArrayList<Req>> waiting = new HashMap<>();
    private final HashSet<String> failed = new HashSet<>();
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(3 * 1024 * 1024) {
        @Override
        protected int sizeOf(String k, Bitmap b) {
            return b.getByteCount();
        }
    };

    Images(Tg tg, Sink sink) {
        this.tg = tg;
        this.sink = sink;
        thread = new HandlerThread("img");
        thread.start();
        bg = new Handler(thread.getLooper());
        tg.addListener(this);
    }

    void close() {
        tg.removeListener(this);
        thread.quit();
        cache.evictAll();
    }

    void trim() {
        cache.evictAll();
    }

    /**
     * Картинка файла, вписанная в w×h (с сохранением пропорций), или null — тогда она грузится и придёт через Sink.
     * priority 1..32 — приоритет скачивания TDLib.
     */
    Bitmap get(TdApi.File f, int w, int h, boolean alpha, int priority) {
        if (f == null || w <= 0 || h <= 0) return null;
        final String key = f.id + "@" + w + "x" + h;
        Bitmap b = cache.get(key);
        if (b != null || pending.contains(key) || failed.contains(key)) return b;
        pending.add(key);
        Req r = new Req(key, w, h, alpha);
        if (f.local != null && f.local.isDownloadingCompleted) decode(f.local.path, r);
        else {
            ArrayList<Req> l = waiting.get(f.id);
            if (l == null) waiting.put(f.id, l = new ArrayList<>());
            l.add(r);
            if (f.local == null || f.local.canBeDownloaded || f.local.isDownloadingActive) {
                tg.send(new TdApi.DownloadFile(f.id, priority, 0, 0, false), new Tg.Cb() {
                    @Override
                    public void on(TdApi.Object o) {
                        if (o instanceof TdApi.File) onFile((TdApi.File) o);
                    }
                });
            } else { waiting.remove(f.id); pending.remove(key); failed.add(key); }
        }
        return null;
    }

    /** Размытая миниатюра (JPEG ~40 px из самого сообщения) — сразу, пока грузится настоящая. */
    Bitmap mini(TdApi.Minithumbnail m, String id) {
        if (m == null || m.data == null) return null;
        String key = "mini:" + id;
        Bitmap b = cache.get(key);
        if (b == null) {
            b = BitmapFactory.decodeByteArray(m.data, 0, m.data.length);
            if (b != null) cache.put(key, b);
        }
        return b;
    }

    @Override
    public void onUpdate(TdApi.Object u) {
        if (u instanceof TdApi.UpdateFile) onFile(((TdApi.UpdateFile) u).file);
    }

    private void onFile(TdApi.File f) {
        if (f.local == null || !f.local.isDownloadingCompleted) {
            if (f.local != null && !f.local.isDownloadingActive && !f.local.canBeDownloaded) {
                ArrayList<Req> l = waiting.remove(f.id);
                if (l != null) for (Req r : l) { pending.remove(r.key); failed.add(r.key); }
            }
            return;
        }
        ArrayList<Req> l = waiting.remove(f.id);
        if (l != null) for (Req r : l) decode(f.local.path, r);
    }

    private void decode(final String path, final Req r) {
        bg.post(new Runnable() {
            @Override
            public void run() {
                final Bitmap b = load(path, r.w, r.h, r.alpha);
                tg.h.post(new Runnable() {
                    @Override
                    public void run() {
                        pending.remove(r.key);
                        if (b == null) failed.add(r.key);
                        else {
                            cache.put(r.key, b);
                            sink.onImage();
                        }
                    }
                });
            }
        });
    }

    static Bitmap load(String path, int w, int h, boolean alpha) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, o);
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            float scale = Math.min((float) w / o.outWidth, (float) h / o.outHeight);
            int sample = 1;
            while (o.outWidth / (sample * 2) >= o.outWidth * scale && o.outHeight / (sample * 2) >= o.outHeight * scale) sample *= 2;
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample;
            o.inPreferredConfig = alpha ? Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565;
            Bitmap b = BitmapFactory.decodeFile(path, o);
            if (b == null) return null;
            int tw = Math.max(1, Math.round(o.outWidth * Math.min(1f, scale))), th = Math.max(1, Math.round(o.outHeight * Math.min(1f, scale)));
            if (b.getWidth() > tw * 1.1f || b.getHeight() > th * 1.1f) {
                Bitmap s = Bitmap.createScaledBitmap(b, tw, th, true);
                if (s != b) b.recycle();
                b = s;
            }
            return b;
        } catch (OutOfMemoryError e) {
            return null;
        }
    }
}
