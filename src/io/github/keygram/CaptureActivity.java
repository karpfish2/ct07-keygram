package io.github.keygram;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.hardware.Camera;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;

/**
 * Камера: снимок для отправки (MODE_PHOTO) или запись «кружка» (MODE_NOTE).
 * Превью — SurfaceView под прозрачным оверлеем (как в KeyVPN); старый android.hardware.Camera.
 * Результат: EXTRA_PATH (+ для кружка EXTRA_DURATION, EXTRA_THUMB).
 */
public final class CaptureActivity extends Activity implements SurfaceHolder.Callback, Camera.PreviewCallback {
    static final String EXTRA_MODE = "mode", EXTRA_PATH = "path", EXTRA_DURATION = "duration", EXTRA_THUMB = "thumb",
            EXTRA_THUMB_SIZE = "thumb_size";
    static final int MODE_PHOTO = 0, MODE_NOTE = 1;
    static final int MAX_NOTE_MS = 60000;
    private static final int PW = 320, PH = 240;

    private int mode, camId = -1;
    private FrameLayout root;
    private SurfaceView surface;
    private Overlay overlay;
    private HandlerThread camThread;
    private Handler ch;
    private final Handler h = new Handler();
    private volatile Camera cam;
    private boolean hasSurface, front, busy, opened;
    private int orientation, downCode = -1;
    private NoteRecorder rec;
    private volatile boolean recording;
    private File noteFile, thumbFile;
    private ThemeColors t;
    private float d, sp;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!recording) return;
            overlay.invalidate();
            if (rec != null && rec.elapsedUs() / 1000 >= MAX_NOTE_MS) { finishNote(true); return; }
            h.postDelayed(this, 200);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        MouseMode.removeSelf(this);
        super.onCreate(b);
        mode = getIntent().getIntExtra(EXTRA_MODE, MODE_PHOTO);
        Prefs prefs = Tg.get(this).prefs;
        t = prefs.theme();
        d = getResources().getDisplayMetrics().density;
        sp = getResources().getDisplayMetrics().scaledDensity * Prefs.FONT[prefs.font];
        getWindow().setStatusBarColor(t.surface);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        root = new FrameLayout(this);
        surface = new SurfaceView(this);
        overlay = new Overlay(this);
        overlay.setFocusable(false);
        root.addView(surface, new FrameLayout.LayoutParams(1, 1));
        root.addView(overlay);
        setContentView(root);
        surface.getHolder().addCallback(this);
        front = mode == MODE_NOTE && Camera.getNumberOfCameras() > 1; // кружок — по умолчанию на себя
        camThread = new HandlerThread("cam");
        camThread.start();
        ch = new Handler(camThread.getLooper());
        File dir = sendDir(this);
        noteFile = new File(dir, "note" + System.currentTimeMillis() + ".mp4");
        thumbFile = new File(dir, "note" + System.currentTimeMillis() + ".jpg");
    }

    static File sendDir(Context c) {
        File dir = new File(c.getCacheDir(), "send");
        dir.mkdirs();
        return dir;
    }

    @Override
    protected void onResume() {
        super.onResume();
        String[] need = mode == MODE_NOTE ? new String[]{Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO}
                : new String[]{Manifest.permission.CAMERA};
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
                || (mode == MODE_NOTE && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)) {
            requestPermissions(need, 1);
            return;
        }
        open();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) open();
        else {
            overlay.hint = "Нет доступа к камере";
            overlay.invalidate();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (recording) finishNote(false); // звонок, красная кнопка — запись не отправляем
        close();
    }

    @Override
    protected void onDestroy() {
        camThread.quitSafely();
        super.onDestroy();
    }

    // ---------------- камера (всё в потоке cam) ----------------

    private void open() {
        if (opened) return;
        opened = true;
        final boolean f = front;
        ch.post(new Runnable() {
            @Override
            public void run() {
                openOnThread(f);
            }
        });
    }

    private void openOnThread(boolean wantFront) {
        int n = Camera.getNumberOfCameras(), id = 0;
        Camera.CameraInfo info = new Camera.CameraInfo();
        for (int k = 0; k < n; k++) {
            Camera.getCameraInfo(k, info);
            if ((info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) == wantFront) { id = k; break; }
        }
        Camera.getCameraInfo(id, info);
        final boolean isFront = info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT;
        Camera c;
        try {
            c = Camera.open(id);
        } catch (Exception e) {
            Log.e(Tg.TAG, "camera: " + e);
            h.post(new Runnable() {
                @Override
                public void run() {
                    opened = false;
                    overlay.hint = "Камера занята";
                    overlay.invalidate();
                }
            });
            return;
        }
        Camera.Parameters p = c.getParameters();
        int pw = PW, ph = PH;
        boolean ok = false;
        for (Camera.Size s : p.getSupportedPreviewSizes()) if (s.width == PW && s.height == PH) ok = true;
        if (!ok) { pw = p.getPreviewSize().width; ph = p.getPreviewSize().height; }
        p.setPreviewSize(pw, ph);
        List<String> fm = p.getSupportedFocusModes();
        String want = mode == MODE_NOTE ? Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO : Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE;
        if (fm != null && fm.contains(want)) p.setFocusMode(want);
        else if (fm != null && fm.contains(Camera.Parameters.FOCUS_MODE_AUTO)) p.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
        if (mode == MODE_NOTE) {
            for (int[] r : p.getSupportedPreviewFpsRange()) if (r[0] == 24000 && r[1] == 24000) p.setPreviewFpsRange(24000, 24000);
            p.setRecordingHint(true);
        } else {
            p.setPictureSize(640, 480);
            p.setJpegQuality(92);
            p.setRotation(info.orientation); // телефон всегда вертикально
        }
        try {
            c.setParameters(p);
        } catch (Exception e) {
            Log.e(Tg.TAG, "camera params: " + e);
        }
        // экран не повёрнут: фронтальную камеру ещё и зеркалит сама система
        int disp = isFront ? (360 - info.orientation % 360) % 360 : info.orientation % 360;
        c.setDisplayOrientation(disp);
        final int fpw = pw, fph = ph;
        if (mode == MODE_NOTE) {
            int size = pw * ph * 3 / 2;
            for (int k = 0; k < 3; k++) c.addCallbackBuffer(new byte[size]);
            c.setPreviewCallbackWithBuffer(this);
        }
        camW = pw;
        camH = ph;
        previewing = false;
        cam = c;
        camId = id;
        orientation = info.orientation;
        h.post(new Runnable() {
            @Override
            public void run() {
                front = isFront;
                previewW = fph; // после поворота на 90°: ширина экрана — короткая сторона
                previewH = fpw;
                layoutSurface();
                overlay.invalidate();
                ch.post(new Runnable() {
                    @Override
                    public void run() {
                        startPreview();
                    }
                });
            }
        });
    }

    private int previewW = PH, previewH = PW, camW = PW, camH = PH; // camW/camH — только из потока cam
    private boolean previewing;

    private void startPreview() {
        Camera c = cam;
        if (c == null || !hasSurface || previewing) return;
        try {
            c.setPreviewDisplay(surface.getHolder());
            c.startPreview();
            previewing = true;
        } catch (Exception e) {
            Log.e(Tg.TAG, "preview: " + e);
        }
    }

    private void close() {
        opened = false;
        ch.post(new Runnable() {
            @Override
            public void run() {
                Camera c = cam;
                cam = null;
                if (c == null) return;
                c.setPreviewCallbackWithBuffer(null);
                try { c.stopPreview(); } catch (Exception ignored) { }
                c.release();
            }
        });
    }

    @Override
    public void onPreviewFrame(byte[] data, Camera c) {
        long now = System.nanoTime();
        NoteRecorder r = rec;
        if (recording && r != null) {
            try {
                r.frame(data, camW, camH, now);
            } catch (Exception e) {
                Log.e(Tg.TAG, "frame: " + e);
            }
        }
        c.addCallbackBuffer(data);
    }

    /** Поверхность превью: кружок — квадрат в центре круга, снимок — весь кадр по ширине. */
    private void layoutSurface() {
        int w = root.getWidth(), hh = root.getHeight();
        if (w == 0) {
            root.post(new Runnable() {
                @Override
                public void run() {
                    layoutSurface();
                }
            });
            return;
        }
        FrameLayout.LayoutParams lp;
        if (mode == MODE_NOTE) {
            RectF circle = overlay.circle(w, hh);
            int side = Math.round(circle.width());
            int sh = Math.round(side * previewH / (float) previewW);
            lp = new FrameLayout.LayoutParams(side, sh, Gravity.TOP | Gravity.LEFT);
            lp.leftMargin = Math.round(circle.left);
            lp.topMargin = Math.round(circle.centerY() - sh / 2f);
        } else {
            float avail = hh - overlay.softH();
            float s = Math.min(w / (float) previewW, avail / previewH);
            int sw = Math.round(previewW * s), sh = Math.round(previewH * s);
            lp = new FrameLayout.LayoutParams(sw, sh, Gravity.TOP | Gravity.LEFT);
            lp.leftMargin = (w - sw) / 2;
            lp.topMargin = Math.round((avail - sh) / 2);
        }
        surface.setLayoutParams(lp);
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        hasSurface = true;
        ch.post(new Runnable() {
            @Override
            public void run() {
                startPreview();
            }
        });
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int w, int hh) {
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        hasSurface = false;
        ch.post(new Runnable() {
            @Override
            public void run() {
                Camera c = cam;
                if (c != null) try { c.stopPreview(); } catch (Exception ignored) { }
                previewing = false;
            }
        });
    }

    private void switchCamera() {
        if (busy || recording || Camera.getNumberOfCameras() < 2) return;
        front = !front;
        close();
        open();
    }

    // ---------------- действия ----------------

    private void shoot() {
        if (busy || cam == null) return;
        busy = true;
        overlay.hint = "Снимок…";
        overlay.invalidate();
        ch.post(new Runnable() {
            @Override
            public void run() {
                Camera c = cam;
                if (c == null) { done(null); return; }
                try {
                    c.takePicture(null, null, new Camera.PictureCallback() {
                        @Override
                        public void onPictureTaken(byte[] jpg, Camera cc) {
                            File f = new File(sendDir(CaptureActivity.this), "cam" + System.currentTimeMillis() + ".jpg");
                            try {
                                FileOutputStream o = new FileOutputStream(f);
                                o.write(jpg);
                                o.close();
                                done(f.getAbsolutePath());
                            } catch (Exception e) {
                                done(null);
                            }
                        }
                    });
                } catch (Exception e) {
                    Log.e(Tg.TAG, "takePicture: " + e);
                    done(null);
                }
            }
        });
    }

    private void done(final String path) {
        h.post(new Runnable() {
            @Override
            public void run() {
                busy = false;
                if (path == null) {
                    overlay.hint = "Не получилось";
                    overlay.invalidate();
                    return;
                }
                setResult(RESULT_OK, new Intent().putExtra(EXTRA_PATH, path));
                finish();
            }
        });
    }

    private void startNote() {
        if (busy || recording || cam == null) return;
        final boolean audio = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        final NoteRecorder r = new NoteRecorder(noteFile, thumbFile, orientation, front);
        busy = true;
        ch.post(new Runnable() {
            @Override
            public void run() {
                boolean ok = true;
                try {
                    r.start(audio);
                } catch (Exception e) {
                    Log.e(Tg.TAG, "note start: " + e);
                    r.cancel();
                    ok = false;
                }
                final boolean fok = ok;
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        busy = false;
                        if (!fok) { overlay.hint = "Запись не запустилась"; overlay.invalidate(); return; }
                        rec = r;
                        recording = true;
                        overlay.hint = audio ? "" : "Без звука: нет доступа к микрофону";
                        h.post(tick);
                    }
                });
            }
        });
    }

    /** Остановить запись; send — вернуть файл в чат, иначе удалить. */
    private void finishNote(final boolean send) {
        if (!recording) return;
        recording = false;
        busy = true;
        final NoteRecorder r = rec;
        rec = null;
        overlay.hint = send ? "Сохранение…" : "";
        overlay.invalidate();
        ch.post(new Runnable() {
            @Override
            public void run() {
                if (!send) {
                    r.cancel();
                    h.post(new Runnable() {
                        @Override
                        public void run() {
                            busy = false;
                            overlay.invalidate();
                        }
                    });
                    return;
                }
                final long ms = r.stop();
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        busy = false;
                        if (ms < 700) { // меньше секунды — случайное нажатие
                            noteFile.delete();
                            thumbFile.delete();
                            overlay.hint = ms < 0 ? "Не получилось записать" : "Слишком коротко";
                            overlay.invalidate();
                            return;
                        }
                        Intent i = new Intent().putExtra(EXTRA_PATH, noteFile.getAbsolutePath())
                                .putExtra(EXTRA_DURATION, (int) Math.max(1, Math.round(ms / 1000.0)));
                        if (thumbFile.exists()) i.putExtra(EXTRA_THUMB, thumbFile.getAbsolutePath()).putExtra(EXTRA_THUMB_SIZE, r.thumbW);
                        setResult(RESULT_OK, i);
                        finish();
                    }
                });
            }
        });
    }

    // ---------------- клавиши ----------------

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) return super.onKeyDown(code, e);
        if (e.getRepeatCount() == 0) downCode = code;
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
            case KeyEvent.KEYCODE_CAMERA:
                if (mode == MODE_PHOTO) shoot();
                else if (recording) finishNote(true);
                else startNote();
                break;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SOFT_LEFT:
                switchCamera();
                break;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SOFT_RIGHT:
                if (recording) finishNote(false);
                else if (!busy) { setResult(RESULT_CANCELED); finish(); }
                break;
        }
        overlay.invalidate();
        return true;
    }

    // ---------------- оверлей ----------------

    private final class Overlay extends View {
        String hint = "";
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path = new Path();
        final RectF r = new RectF();

        Overlay(Context c) {
            super(c);
        }

        float softH() {
            return Math.max(28 * d, 15 * sp * 1.9f);
        }

        RectF circle(int w, int hh) {
            float top = 15 * sp * 2.2f, bottom = hh - softH() - 8 * d;
            float side = Math.min(w - 12 * d, bottom - top);
            float cy = (top + bottom) / 2;
            return new RectF((w - side) / 2, cy - side / 2, (w + side) / 2, cy + side / 2);
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), hh = getHeight();
            float softH = softH();
            p.setStyle(Paint.Style.FILL);
            p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            if (mode == MODE_NOTE) {
                RectF cr = circle(w, hh);
                path.reset();
                path.setFillType(Path.FillType.EVEN_ODD);
                path.addRect(0, 0, w, hh, Path.Direction.CW);
                path.addCircle(cr.centerX(), cr.centerY(), cr.width() / 2, Path.Direction.CW);
                p.setColor(t.surface);
                c.drawPath(path, p);
                // кольцо: серое, при записи — красная дуга прошедшего времени
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(3 * d);
                r.set(cr);
                r.inset(-3 * d, -3 * d);
                p.setColor(t.surfaceContainerHighest);
                c.drawOval(r, p);
                NoteRecorder rr = rec;
                long ms = rr == null ? 0 : rr.elapsedUs() / 1000;
                if (recording) {
                    p.setColor(0xFFE53935);
                    c.drawArc(r, -90, 360f * Math.min(1f, ms / (float) MAX_NOTE_MS), false, p);
                }
                p.setStyle(Paint.Style.FILL);
                p.setTextSize(15 * sp);
                String title;
                if (recording) {
                    long s = ms / 1000;
                    title = "● " + s / 60 + ":" + (s % 60 < 10 ? "0" : "") + s % 60;
                    p.setColor(0xFFE53935);
                } else {
                    title = "Кружок";
                    p.setColor(t.onSurface);
                }
                if (!hint.isEmpty() && !recording) { title = hint; p.setColor(t.onSurface); }
                c.drawText(title, (w - p.measureText(title)) / 2, 15 * sp * 1.45f, p);
                if (recording && !hint.isEmpty()) {
                    p.setTextSize(12 * sp);
                    p.setColor(t.onSurfaceVariant);
                    c.drawText(hint, (w - p.measureText(hint)) / 2, cr.bottom + 6 * d - p.ascent(), p);
                }
            } else {
                // вокруг кадра — фон; кадр SurfaceView просвечивает в середине
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surface.getLayoutParams();
                p.setColor(0xFF000000);
                path.reset();
                path.setFillType(Path.FillType.EVEN_ODD);
                path.addRect(0, 0, w, hh, Path.Direction.CW);
                path.addRect(lp.leftMargin, lp.topMargin, lp.leftMargin + lp.width, lp.topMargin + lp.height, Path.Direction.CW);
                c.drawPath(path, p);
                if (!hint.isEmpty()) {
                    p.setTextSize(15 * sp);
                    float tw = p.measureText(hint);
                    float y = (hh - softH) / 2;
                    p.setColor(0x99000000);
                    r.set((w - tw) / 2 - 10 * d, y - 15 * sp, (w + tw) / 2 + 10 * d, y + 9 * sp);
                    c.drawRoundRect(r, 12 * d, 12 * d, p);
                    p.setColor(0xFFFFFFFF);
                    c.drawText(hint, (w - tw) / 2, y, p);
                }
            }
            String left = Camera.getNumberOfCameras() > 1 && !recording ? (front ? "Задняя" : "Фронт.") : "";
            String center = mode == MODE_PHOTO ? "Снять" : recording ? "Отправить" : "Запись";
            String right = recording ? "Удалить" : "Назад";
            if (busy) left = center = "";
            softBar(c, p, t, w, hh, softH, d, sp, left, center, right, mode == MODE_PHOTO);
        }
    }

    /** Бар софт-клавиш как в MainView. */
    static void softBar(Canvas c, Paint p, ThemeColors t, int w, int hh, float softH, float d, float sp,
                        String left, String center, String right, boolean black) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(black ? 0xFF000000 : t.surface);
        c.drawRect(0, hh - softH, w, hh, p);
        p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        p.setTextSize(15 * sp);
        float base = hh - softH / 2 - (p.ascent() + p.descent()) / 2;
        p.setColor(black ? 0xFFFFFFFF : t.onSurface);
        c.drawText(left, 8 * d, base, p);
        c.drawText(right, w - 8 * d - p.measureText(right), base, p);
        p.setColor(black ? 0xFFFFFFFF : t.primary);
        c.drawText(center, (w - p.measureText(center)) / 2, base, p);
    }
}
