package io.github.keygram;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.util.Log;

import java.io.FileInputStream;

/** Просмотр кружка (в круге) или обычного видео: SurfaceView + MediaPlayer, OK — пауза, ←/→ — перемотка на 5 с. */
public final class PlayActivity extends Activity implements SurfaceHolder.Callback {
    static final String EXTRA_PATH = "path", EXTRA_ROUND = "round", EXTRA_TITLE = "title";

    private FrameLayout root;
    private SurfaceView surface;
    private Overlay overlay;
    private MediaPlayer mp;
    private FileInputStream in;
    private boolean round, prepared, ended, hasSurface;
    private int vw, vh, downCode = -1;
    private String title, error;
    private ThemeColors t;
    private float d, sp;
    private final Handler h = new Handler();
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            overlay.invalidate();
            if (mp != null && mp.isPlaying()) h.postDelayed(this, 250);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        MouseMode.removeSelf(this);
        super.onCreate(b);
        round = getIntent().getBooleanExtra(EXTRA_ROUND, false);
        title = getIntent().getStringExtra(EXTRA_TITLE);
        if (title == null) title = "";
        Prefs prefs = Tg.get(this).prefs;
        t = prefs.theme();
        d = getResources().getDisplayMetrics().density;
        sp = getResources().getDisplayMetrics().scaledDensity * Prefs.FONT[prefs.font];
        getWindow().setStatusBarColor(round ? t.surface : 0xFF000000);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        root = new FrameLayout(this);
        surface = new SurfaceView(this);
        overlay = new Overlay(this);
        overlay.setFocusable(false);
        root.addView(surface, new FrameLayout.LayoutParams(1, 1));
        root.addView(overlay);
        setContentView(root);
        surface.getHolder().addCallback(this);
        mp = new MediaPlayer();
        mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
        mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override
            public void onPrepared(MediaPlayer m) {
                prepared = true;
                vw = m.getVideoWidth();
                vh = m.getVideoHeight();
                layoutSurface();
                m.start();
                h.post(tick);
            }
        });
        mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            @Override
            public void onCompletion(MediaPlayer m) {
                ended = true;
                overlay.invalidate();
            }
        });
        mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(MediaPlayer m, int what, int extra) {
                Log.e(Tg.TAG, "play error " + what + "/" + extra);
                error = "Не удалось воспроизвести";
                overlay.invalidate();
                return true;
            }
        });
        try {
            // mediaserver не может открыть файлы из приватной папки приложения сам — отдаём ему дескриптор
            in = new FileInputStream(getIntent().getStringExtra(EXTRA_PATH));
            mp.setDataSource(in.getFD());
        } catch (Exception e) {
            Log.e(Tg.TAG, "play: " + e);
            error = "Файл недоступен";
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (mp != null && mp.isPlaying()) mp.pause();
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacks(tick);
        if (mp != null) mp.release();
        mp = null;
        try { if (in != null) in.close(); } catch (Exception ignored) { }
        super.onDestroy();
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        hasSurface = true;
        if (mp == null || error != null) return;
        mp.setDisplay(holder);
        if (!prepared) {
            try {
                mp.prepareAsync();
            } catch (Exception e) {
                error = "Не удалось воспроизвести";
                overlay.invalidate();
            }
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int f, int w, int hh) {
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        hasSurface = false;
        if (mp != null) mp.setDisplay(null);
    }

    private void layoutSurface() {
        int w = root.getWidth(), hh = root.getHeight();
        if (w == 0 || vw <= 0 || vh <= 0) return;
        RectF r = overlay.frame(w, hh);
        float s = Math.min(r.width() / vw, r.height() / vh);
        if (round) s = Math.max(r.width() / vw, r.height() / vh);
        int sw = Math.round(vw * s), sh = Math.round(vh * s);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(sw, sh, Gravity.TOP | Gravity.LEFT);
        lp.leftMargin = Math.round(r.centerX() - sw / 2f);
        lp.topMargin = Math.round(r.centerY() - sh / 2f);
        surface.setLayoutParams(lp);
        overlay.invalidate();
    }

    private void toggle() {
        if (mp == null || !prepared) return;
        if (mp.isPlaying()) mp.pause();
        else {
            if (ended) { mp.seekTo(0); ended = false; }
            mp.start();
            h.post(tick);
        }
    }

    private void seek(int deltaMs) {
        if (mp == null || !prepared) return;
        int pos = Math.max(0, Math.min(mp.getDuration() - 200, mp.getCurrentPosition() + deltaMs));
        mp.seekTo(pos);
        ended = false;
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) return super.onKeyDown(code, e);
        if (e.getRepeatCount() == 0) downCode = code;
        if (code == KeyEvent.KEYCODE_DPAD_LEFT) seek(-5000);
        else if (code == KeyEvent.KEYCODE_DPAD_RIGHT) seek(5000);
        overlay.invalidate();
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
                toggle();
                break;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SOFT_RIGHT:
                finish();
                break;
        }
        overlay.invalidate();
        return true;
    }

    private final class Overlay extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path = new Path();
        final RectF r = new RectF();

        Overlay(Context c) {
            super(c);
        }

        float softH() {
            return Math.max(28 * d, 15 * sp * 1.9f);
        }

        /** Где показывать видео: круг для кружка, иначе вся область над баром. */
        RectF frame(int w, int hh) {
            if (!round) return new RectF(0, 0, w, hh - softH());
            float top = 15 * sp * 2.2f, bottom = hh - softH() - 8 * d;
            float side = Math.min(w - 12 * d, bottom - top);
            float cy = (top + bottom) / 2;
            return new RectF((w - side) / 2, cy - side / 2, (w + side) / 2, cy + side / 2);
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), hh = getHeight();
            if (prepared && surface.getLayoutParams().width <= 1) layoutSurface();
            RectF fr = frame(w, hh);
            int bg = round ? t.surface : 0xFF000000, fg = round ? t.onSurface : 0xFFFFFFFF;
            p.setStyle(Paint.Style.FILL);
            p.setColor(bg);
            path.reset();
            path.setFillType(Path.FillType.EVEN_ODD);
            path.addRect(0, 0, w, hh, Path.Direction.CW);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surface.getLayoutParams();
            if (round) path.addCircle(fr.centerX(), fr.centerY(), fr.width() / 2, Path.Direction.CW);
            else if (prepared) path.addRect(lp.leftMargin, lp.topMargin, lp.leftMargin + lp.width, lp.topMargin + lp.height, Path.Direction.CW);
            c.drawPath(path, p);
            int dur = prepared && mp != null ? mp.getDuration() : 0, pos = prepared && mp != null ? mp.getCurrentPosition() : 0;
            if (ended) pos = dur;
            if (round) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(3 * d);
                r.set(fr);
                r.inset(-3 * d, -3 * d);
                p.setColor(t.surfaceContainerHighest);
                c.drawOval(r, p);
                if (dur > 0) {
                    p.setColor(t.primary);
                    c.drawArc(r, -90, 360f * Math.min(1f, pos / (float) dur), false, p);
                }
                p.setStyle(Paint.Style.FILL);
            } else if (dur > 0) {
                float y = hh - softH() - 3 * d;
                p.setColor(0x66FFFFFF);
                c.drawRect(0, y, w, y + 3 * d, p);
                p.setColor(t.primary);
                c.drawRect(0, y, w * Math.min(1f, pos / (float) dur), y + 3 * d, p);
            }
            p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            p.setTextSize(14 * sp);
            p.setColor(fg);
            String line = error != null ? error : !prepared ? "Загрузка…" : Fmt2.dur(pos) + " / " + Fmt2.dur(dur);
            if (round) c.drawText(line, (w - p.measureText(line)) / 2, 15 * sp * 1.45f, p);
            else if (error != null || !prepared) c.drawText(line, (w - p.measureText(line)) / 2, (hh - softH()) / 2, p);
            boolean playing = mp != null && prepared && mp.isPlaying();
            CaptureActivity.softBar(c, p, t, w, hh, softH(), d, sp, round ? "" : prepared && !playing ? Fmt2.dur(pos) : "",
                    prepared ? (playing ? "Пауза" : ended ? "Сначала" : "Играть") : "", "Назад", !round);
        }
    }

    static final class Fmt2 {
        static String dur(int ms) {
            int s = Math.max(0, ms / 1000);
            return s / 60 + ":" + (s % 60 < 10 ? "0" : "") + s % 60;
        }
    }
}
