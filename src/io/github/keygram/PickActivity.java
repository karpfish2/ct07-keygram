package io.github.keygram;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.MediaStore;
import android.util.LruCache;
import android.view.KeyEvent;
import android.view.View;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;

/**
 * Выбор фото для отправки: первая клетка — камера, дальше снимки из медиатеки (новые сверху), сетка 3×N.
 * Результат — EXTRA_PATH (файл как есть; уменьшает и поворачивает MainActivity).
 */
public final class PickActivity extends Activity {
    private static final int REQ_CAMERA = 1, COLS = 3;

    private final ArrayList<String> paths = new ArrayList<>();
    private final ArrayList<Long> ids = new ArrayList<>();
    private int sel, top, downCode = -1;
    private boolean loaded;
    private Grid grid;
    private ThemeColors t;
    private float d, sp;
    private HandlerThread worker;
    private Handler wh;
    private final Handler h = new Handler();
    private final LruCache<Long, Bitmap> cache = new LruCache<Long, Bitmap>(1536 * 1024) {
        @Override
        protected int sizeOf(Long k, Bitmap b) {
            return b.getByteCount();
        }
    };
    private final HashSet<Long> loading = new HashSet<>();

    @Override
    protected void onCreate(Bundle b) {
        MouseMode.removeSelf(this);
        super.onCreate(b);
        Prefs prefs = Tg.get(this).prefs;
        t = prefs.theme();
        d = getResources().getDisplayMetrics().density;
        sp = getResources().getDisplayMetrics().scaledDensity * Prefs.FONT[prefs.font];
        getWindow().setStatusBarColor(t.surface);
        getWindow().setNavigationBarColor(t.surface);
        getWindow().getDecorView().setSystemUiVisibility(prefs.dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        grid = new Grid(this);
        grid.setFocusable(false);
        setContentView(grid);
        worker = new HandlerThread("pick");
        worker.start();
        wh = new Handler(worker.getLooper());
        if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
        } else load();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) load();
        else { loaded = true; grid.invalidate(); }
    }

    @Override
    protected void onDestroy() {
        worker.quitSafely();
        cache.evictAll();
        super.onDestroy();
    }

    private void load() {
        wh.post(new Runnable() {
            @Override
            public void run() {
                final ArrayList<String> p = new ArrayList<>();
                final ArrayList<Long> id = new ArrayList<>();
                Cursor c = null;
                try {
                    c = getContentResolver().query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            new String[]{MediaStore.Images.Media._ID, MediaStore.Images.Media.DATA},
                            null, null, MediaStore.Images.Media.DATE_ADDED + " DESC, " + MediaStore.Images.Media._ID + " DESC");
                    while (c != null && c.moveToNext() && p.size() < 600) {
                        String path = c.getString(1);
                        if (path == null || !new File(path).isFile()) continue;
                        id.add(c.getLong(0));
                        p.add(path);
                    }
                } catch (Exception ignored) {
                } finally {
                    if (c != null) c.close();
                }
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        paths.addAll(p);
                        ids.addAll(id);
                        loaded = true;
                        grid.invalidate();
                    }
                });
            }
        });
    }

    private Bitmap thumb(final int k, final int side) {
        final long id = ids.get(k);
        Bitmap b = cache.get(id);
        if (b != null || loading.contains(id)) return b;
        loading.add(id);
        final String path = paths.get(k);
        wh.postAtFrontOfQueue(new Runnable() {
            @Override
            public void run() {
                Bitmap r = null;
                try {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inPreferredConfig = Bitmap.Config.RGB_565;
                    // миниатюра медиатеки 96×96 (квадрат) — быстро; если нет — из файла
                    r = MediaStore.Images.Thumbnails.getThumbnail(getContentResolver(), id, MediaStore.Images.Thumbnails.MICRO_KIND, o);
                    if (r == null) r = Images.load(path, side, side, false);
                    if (r != null) r = Photos.oriented(r, path);
                } catch (Exception | OutOfMemoryError ignored) {
                }
                final Bitmap fr = r;
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        loading.remove(id);
                        if (fr != null) cache.put(id, fr);
                        grid.invalidate();
                    }
                });
            }
        });
        return null;
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_CAMERA && res == RESULT_OK && data != null) {
            setResult(RESULT_OK, data);
            finish();
        }
    }

    private void choose() {
        if (sel == 0) {
            startActivityForResult(new Intent(this, CaptureActivity.class).putExtra(CaptureActivity.EXTRA_MODE, CaptureActivity.MODE_PHOTO), REQ_CAMERA);
            return;
        }
        if (sel - 1 >= paths.size()) return;
        setResult(RESULT_OK, new Intent().putExtra(CaptureActivity.EXTRA_PATH, paths.get(sel - 1)));
        finish();
    }

    // ---------------- клавиши ----------------

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) return super.onKeyDown(code, e);
        if (e.getRepeatCount() == 0) downCode = code;
        int n = paths.size() + 1;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: if (sel >= COLS) sel -= COLS; break;
            case KeyEvent.KEYCODE_DPAD_DOWN: sel = Math.min(n - 1, sel + COLS); break;
            case KeyEvent.KEYCODE_DPAD_LEFT: if (sel > 0) sel--; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: if (sel < n - 1) sel++; break;
            case KeyEvent.KEYCODE_STAR: sel = Math.max(0, sel - COLS * grid.rows()); break;
            case KeyEvent.KEYCODE_POUND: sel = Math.min(n - 1, sel + COLS * grid.rows()); break;
        }
        grid.invalidate();
        return true;
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) return super.onKeyUp(code, e);
        if (code != downCode) return true;
        downCode = -1;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_CALL:
                choose();
                break;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SOFT_RIGHT:
                setResult(RESULT_CANCELED);
                finish();
                break;
        }
        return true;
    }

    // ---------------- отрисовка ----------------

    private final class Grid extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        final RectF r = new RectF();
        final Path path = new Path();

        Grid(Context c) {
            super(c);
        }

        float softH() {
            return Math.max(28 * d, 15 * sp * 1.9f);
        }

        float headH() {
            return 15 * sp * 2f;
        }

        float cell() {
            return (getWidth() - 2 * d) / COLS;
        }

        int rows() {
            return Math.max(1, (int) ((getHeight() - headH() - softH()) / cell()));
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), hh = getHeight();
            c.drawColor(t.surface);
            float head = headH(), soft = softH(), cs = cell();
            float areaTop = head, areaH = hh - head - soft;
            int row = sel / COLS;
            float rowTop = row * cs;
            // прокрутка: выделенный ряд целиком в видимой части
            float scroll = top * cs;
            if (rowTop < scroll) top = row;
            else if (rowTop + cs > scroll + areaH) top = (int) Math.ceil((rowTop + cs - areaH) / cs);
            scroll = top * cs;
            int n = paths.size() + 1;
            c.save();
            c.clipRect(0, areaTop, w, areaTop + areaH);
            int first = top * COLS, last = Math.min(n, (top + (int) Math.ceil(areaH / cs) + 1) * COLS);
            for (int k = first; k < last; k++) {
                float x = d + (k % COLS) * cs, y = areaTop + (k / COLS) * cs - scroll;
                r.set(x + 1.5f * d, y + 1.5f * d, x + cs - 1.5f * d, y + cs - 1.5f * d);
                if (k == 0) {
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(t.primaryContainer);
                    c.drawRoundRect(r, 6 * d, 6 * d, p);
                    camIcon(c, r.centerX(), r.centerY() - 6 * sp, cs * 0.16f, t.onPrimaryContainer);
                    p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                    p.setTextSize(12 * sp);
                    String s = "Камера";
                    c.drawText(s, r.centerX() - p.measureText(s) / 2, r.bottom - 6 * d, p);
                } else {
                    Bitmap b = thumb(k - 1, Math.round(cs));
                    if (b != null) {
                        c.save();
                        path.reset();
                        path.addRoundRect(r, 6 * d, 6 * d, Path.Direction.CW);
                        c.clipPath(path);
                        // по центру квадратом
                        float s = Math.max(r.width() / b.getWidth(), r.height() / b.getHeight());
                        float bw = b.getWidth() * s, bh = b.getHeight() * s;
                        RectF dst = new RectF(r.centerX() - bw / 2, r.centerY() - bh / 2, r.centerX() + bw / 2, r.centerY() + bh / 2);
                        c.drawBitmap(b, null, dst, p);
                        c.restore();
                    } else {
                        p.setStyle(Paint.Style.FILL);
                        p.setColor(t.surfaceContainerHigh);
                        c.drawRoundRect(r, 6 * d, 6 * d, p);
                    }
                }
                if (k == sel) {
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(3 * d);
                    p.setColor(t.primary);
                    c.drawRoundRect(r, 6 * d, 6 * d, p);
                    p.setStyle(Paint.Style.FILL);
                }
            }
            c.restore();
            p.setStyle(Paint.Style.FILL);
            p.setColor(t.surface);
            c.drawRect(0, 0, w, head, p);
            p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            p.setTextSize(16 * sp);
            p.setColor(t.onSurface);
            String title = !loaded ? "Фото…" : paths.isEmpty() && checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED ? "Нет доступа к памяти" : "Отправить фото";
            c.drawText(title, 8 * d, head / 2 - (p.ascent() + p.descent()) / 2, p);
            if (loaded && !paths.isEmpty()) {
                p.setTextSize(12 * sp);
                p.setColor(t.onSurfaceVariant);
                String cnt = sel == 0 ? String.valueOf(paths.size()) : sel + " / " + paths.size();
                c.drawText(cnt, w - 8 * d - p.measureText(cnt), head / 2 - (p.ascent() + p.descent()) / 2, p);
            }
            CaptureActivity.softBar(c, p, t, w, hh, soft, d, sp, "", sel == 0 ? "Снять" : "Выбрать", "Назад", false);
        }

        private final RectF ir = new RectF();

        private void camIcon(Canvas c, float cx, float cy, float u, int color) {
            p.setColor(color);
            p.setStyle(Paint.Style.FILL);
            ir.set(cx - 1.6f * u, cy - u, cx + 1.6f * u, cy + 1.2f * u);
            c.drawRoundRect(ir, 0.3f * u, 0.3f * u, p);
            ir.set(cx - 0.6f * u, cy - 1.45f * u, cx + 0.6f * u, cy - 0.8f * u);
            c.drawRect(ir, p);
            p.setColor(t.primaryContainer);
            c.drawCircle(cx, cy + 0.1f * u, 0.7f * u, p);
            p.setColor(color);
            c.drawCircle(cx, cy + 0.1f * u, 0.45f * u, p);
        }
    }
}
