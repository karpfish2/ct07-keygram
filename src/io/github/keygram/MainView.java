package io.github.keygram;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.DisplayMetrics;
import android.view.View;

import org.drinkless.tdlib.TdApi;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

/**
 * Весь экран KeyGram — один View: вход, список чатов, чат (пузыри + поле ответа), просмотр фото;
 * поверх — панель-список, бар софт-клавиш, всплывашка. Состояние меняет MainActivity.
 */
final class MainView extends View {
    static final int LOGIN = 0, LIST = 1, CHAT = 2, PHOTO = 3, VPN = 4;
    static final int L_WAIT = 0, L_PHONE = 1, L_CODE = 2, L_PASSWORD = 3, L_NAME = 4, L_QR = 5, L_EMAIL = 6,
            L_EMAIL_CODE = 7, L_OTHER = 8;
    private static final int[] AVATAR = {0xFF4F6BED, 0xFF0B8043, 0xFFD93025, 0xFFE37400, 0xFF8E44AD, 0xFF00897B,
            0xFFC2185B, 0xFF5D4037};

    /** Выдвижная панель-список. */
    static final class Sheet {
        String title;
        String[] main = new String[0], value;
        boolean[] adjust;
        int[] ids;
        long[] keys;
        int sel, top, kind;

        int size() {
            return main.length;
        }
    }

    /** Сообщение, разложенное для отрисовки. */
    static final class Item {
        TdApi.Message m;
        boolean service, out, sticker, round;
        String sender, fwd, reply, replyName, label, meta;
        int senderColor;
        StaticLayout text;
        TdApi.File media;
        TdApi.Minithumbnail mini;
        float mw, mh, bw, bh;
    }

    final Tg tg;
    Images img;
    ThemeColors t;
    int screen = LOGIN;
    Sheet sheet;

    // вход
    int login = L_WAIT;
    String typed = "", loginInfo = "", loginHint = "";
    QrCode qr;

    // встроенный VPN-прокси (Xray SOCKS5, без TUN)
    boolean vpnOnboarding;
    int vpnState = Vpn.OFF, vpnPort;
    String vpnServer, vpnSummary, vpnError, vpnDelay;
    boolean vpnDelayBad;
    int vpnIndex, vpnCount;
    long vpnSince, vpnUp, vpnDown;

    // список
    boolean archive;
    List<TdApi.Chat> shown = Collections.emptyList();
    int sel;
    String query = "";

    // чат
    long chatId;
    String title = "", sub = "";
    List<TdApi.Message> msgs = Collections.emptyList();
    int tsel;                       // == msgs.size() — поле ответа
    String draft = "", replyLine;
    boolean inputOpen, loaded, canWrite = true;
    float inputTop;
    String inputLabel = "";
    boolean draftEmpty = true;

    // фото
    TdApi.File photoFile;
    Bitmap sendBmp; // экран подтверждения отправки фото
    String sendCaption = "";
    TdApi.Minithumbnail photoMini;
    String photoKey = "";
    float zoom = 1, panX, panY;

    final float d;
    float sp;
    private final float baseSp;
    private float fontScale = 1f;
    private String snack;
    private float listTop, scroll;

    // раскладка чата
    private final HashMap<Long, Item> items = new HashMap<>();
    private float[] itemTop = new float[0], itemH = new float[0], sepH = new float[0];
    private float total;
    private int layW = -1;
    private List<TdApi.Message> layFor;
    private boolean layDirty = true;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bmp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint body = new TextPaint(Paint.ANTI_ALIAS_FLAG); // только для StaticLayout
    private final TextPaint small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface light = Typeface.create("sans-serif-light", Typeface.NORMAL);
    private final Typeface regular = Typeface.create("sans-serif", Typeface.NORMAL);
    private final Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final RectF r = new RectF();
    private final Path p = new Path();
    private final Matrix mx = new Matrix();

    private final Runnable hideSnack = new Runnable() {
        @Override
        public void run() {
            snack = null;
            invalidate();
        }
    };

    MainView(Context c, Tg tg) {
        super(c);
        this.tg = tg;
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        d = dm.density;
        baseSp = dm.scaledDensity;
        sp = baseSp;
        body.setTypeface(regular);
        body.setTextSize(15 * sp);
        small.setTypeface(regular);
        small.setTextSize(13 * sp);
    }

    void setFontScale(float s) {
        fontScale = s;
        sp = baseSp * s;
        body.setTextSize(15 * sp);
        small.setTextSize(13 * sp);
        relayout();
    }

    void relayout() {
        items.clear();
        layDirty = true;
        invalidate();
    }

    /** Сообщение изменилось (содержимое, отправка) — разложить заново. */
    void dirty(long msgId) {
        items.remove(msgId);
        layDirty = true;
    }

    void showSnack(String s) {
        snack = s;
        removeCallbacks(hideSnack);
        postDelayed(hideSnack, 2600);
        invalidate();
    }

    void resetScroll() {
        listTop = 0;
        scroll = 0;
    }

    /** Новый список сообщений. keepSel — оставить выделенное сообщение (по id), иначе — поле ответа. */
    void setMsgs(List<TdApi.Message> list, boolean keepSel) {
        long selId = !keepSel || tsel >= msgs.size() ? 0 : msgs.get(tsel).id;
        boolean wasReply = tsel >= msgs.size();
        float oldTop = selId != 0 && tsel < itemTop.length ? itemTop[tsel] - scroll : 0;
        msgs = list;
        layDirty = true;
        int ns = list.size();
        if (selId != 0 && !wasReply) {
            for (int k = 0; k < list.size(); k++) if (list.get(k).id == selId) { ns = k; break; }
        }
        tsel = ns;
        if (selId != 0 && !wasReply && ns < list.size()) { // сохранить положение выделенного на экране
            ensureLayout(getWidth());
            if (ns < itemTop.length) scroll = itemTop[ns] - oldTop;
        }
    }

    TdApi.Message selMsg() {
        return tsel >= 0 && tsel < msgs.size() ? msgs.get(tsel) : null;
    }

    int pageRows() {
        return Math.max(1, (int) ((getHeight() - softH() - headH()) / rowH()));
    }

    TdApi.Chat chatAt(int row) {
        return row >= 0 && row < shown.size() ? shown.get(row) : null;
    }

    // ---------------- размеры и текст ----------------

    float softH() {
        return Math.max(28 * d, 15 * sp * 1.9f);
    }

    float headH() {
        return Math.max(30 * d, 15 * sp * 2.1f);
    }

    private float chatHeadH() {
        return sub.isEmpty() ? headH() : Math.max(34 * d, 17 * sp * 1.25f + 11 * sp * 1.35f + 6 * d);
    }

    float rowH() {
        return Math.max(40 * d, (16 + 13) * sp * 1.45f);
    }

    private float replyH() {
        return Math.max(34 * d, 15 * sp * 2.3f);
    }

    private float metaH() {
        return 11 * sp * 1.5f;
    }

    float counterH() {
        return 12 * sp * 1.6f;
    }

    private float mid(float cy) {
        return cy - (text.ascent() + text.descent()) / 2;
    }

    private void set(Typeface tf, float size, int color) {
        text.setTypeface(tf);
        text.setTextSize(size);
        text.setColor(color);
    }

    private void center(Canvas c, String s, float cx, float base) {
        c.drawText(s, cx - text.measureText(s) / 2, base, text);
    }

    private String fit(String s, float max) {
        return fit(text, s, max);
    }

    static String fit(TextPaint text, String s, float max) {
        if (s == null) return "";
        if (max <= 0) return "";
        if (text.measureText(s) <= max) return s;
        int lo = 0, hi = s.length();
        while (lo < hi) { // двоичный поиск: строки бывают длинными (превью сообщений)
            int m = (lo + hi + 1) / 2;
            if (text.measureText(s, 0, m) + text.measureText("…") <= max) lo = m;
            else hi = m - 1;
        }
        return s.substring(0, lo) + "…";
    }

    static String initial(String name) {
        if (name == null) return "#";
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (Character.isLetterOrDigit(ch)) return String.valueOf(Character.toUpperCase(ch));
        }
        return "#";
    }

    static int avatarColor(long id) {
        return AVATAR[(int) (((id % AVATAR.length) + AVATAR.length) % AVATAR.length)];
    }

    private void drawAvatar(Canvas c, TdApi.Chat ch, float cx, float cy, float rad) {
        Bitmap b = null;
        int px = Math.round(rad * 2);
        if (ch != null && ch.photo != null && img != null) {
            b = img.get(ch.photo.small, px, px, false, 1);
            if (b == null && ch.photo.minithumbnail != null) b = img.mini(ch.photo.minithumbnail, "c" + ch.id);
        }
        if (b != null) {
            BitmapShader sh = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            float s = rad * 2 / Math.min(b.getWidth(), b.getHeight());
            mx.setScale(s, s);
            mx.postTranslate(cx - b.getWidth() * s / 2, cy - b.getHeight() * s / 2);
            sh.setLocalMatrix(mx);
            bmp.setShader(sh);
            c.drawCircle(cx, cy, rad, bmp);
            bmp.setShader(null);
            return;
        }
        long id = ch == null ? 0 : ch.id;
        boolean saved = ch != null && tg.isSaved(ch);
        fill.setColor(saved ? t.primary : avatarColor(id));
        c.drawCircle(cx, cy, rad, fill);
        if (saved) { // закладка «Избранное»
            fill.setColor(t.onPrimary);
            p.reset();
            float w = rad * 0.42f, h = rad * 0.55f;
            p.moveTo(cx - w, cy - h);
            p.lineTo(cx + w, cy - h);
            p.lineTo(cx + w, cy + h);
            p.lineTo(cx, cy + h * 0.45f);
            p.lineTo(cx - w, cy + h);
            p.close();
            c.drawPath(p, fill);
            return;
        }
        set(medium, rad * 1.05f, 0xFFFFFFFF);
        center(c, initial(ch == null ? null : ch.title), cx, mid(cy));
    }

    // ---------------- отрисовка ----------------

    @Override
    protected void onDraw(Canvas c) {
        if (t == null) return;
        int w = getWidth(), h = getHeight();
        if (screen == PHOTO) {
            drawPhoto(c, w, h);
        } else {
            c.drawColor(t.surface);
            float bottom = h - softH();
            switch (screen) {
                case LOGIN: drawLogin(c, w, bottom); break;
                case VPN: drawVpn(c, w, bottom); break;
                case LIST: drawList(c, w, bottom); break;
                default: drawChat(c, w);
            }
        }
        if (sheet != null) {
            fill.setColor(t.scrim);
            c.drawRect(0, 0, w, h, fill);
            drawSheet(c, w, h, softH(), sheet);
        }
        drawSoftBar(c, w, h);
        if (snack != null) drawSnack(c, w, h);
    }

    private void drawHeader(Canvas c, int w, String s, int color) {
        set(medium, 17 * sp, color);
        c.drawText(fit(s, w - 24 * d), 12 * d, mid(headH() / 2), text);
    }

    // ---------------- вход ----------------

    private void drawLogin(Canvas c, int w, float bottom) {
        float pad = 14 * d;
        if (login == L_QR && qr != null) {
            set(medium, 15 * sp, t.onSurface);
            c.drawText(fit("Вход по QR-коду", w - 2 * pad), pad, mid(headH() / 2), text);
            float avail = Math.min(w - 2 * pad, bottom - headH() - 64 * d * fontScale);
            int n = qr.size + 4;
            float cell = (float) Math.floor(avail / n);
            if (cell < 1) cell = avail / n;
            float side = cell * n, x0 = (w - side) / 2, y0 = headH();
            fill.setColor(0xFFFFFFFF);
            c.drawRect(x0, y0, x0 + side, y0 + side, fill);
            fill.setColor(0xFF000000);
            for (int y = 0; y < qr.size; y++) {
                for (int x = 0; x < qr.size; x++) {
                    if (qr.get(x, y)) c.drawRect(x0 + (x + 2) * cell, y0 + (y + 2) * cell, x0 + (x + 3) * cell, y0 + (y + 3) * cell, fill);
                }
            }
            drawWrapped(c, "Telegram на другом телефоне: Настройки → Устройства → Подключить устройство", pad, y0 + side + 6 * d, w - 2 * pad, t.onSurfaceVariant);
            return;
        }
        set(medium, 20 * sp, t.onSurface);
        float y = headH() * 0.4f;
        c.drawText(fit(tg.testDc() ? "KeyGram · тест-сервер" : "Вход в Telegram", w - 2 * pad), pad, y - text.ascent(), text);
        y += text.getFontSpacing() * 1.15f;
        String netLine = Vpn.ENABLED && vpnState == Vpn.ON ? "VPN: " + (vpnServer == null || vpnServer.isEmpty() ? "вкл" : vpnServer)
                : Vpn.ENABLED && vpnState == Vpn.CONNECTING ? "VPN: подключение…"
                : tg.connText();
        if (netLine != null && !netLine.isEmpty()) {
            set(regular, 13 * sp, t.primary);
            c.drawText(fit(netLine, w - 2 * pad), pad, y - text.ascent(), text);
            y += text.getFontSpacing() * 1.15f;
        } else {
            y += 4 * d;
        }
        String head, hint = loginHint;
        boolean field = false;
        String fieldText = "";
        switch (login) {
            case L_PHONE: head = "Номер телефона"; field = true; fieldText = "+" + typed; break;
            case L_CODE: head = "Код подтверждения"; field = true; fieldText = typed; break;
            case L_EMAIL_CODE: head = "Код из письма"; field = true; fieldText = typed; break;
            case L_PASSWORD: head = "Облачный пароль"; break;
            case L_NAME: head = "Новый аккаунт: ваше имя"; break;
            case L_EMAIL: head = "Нужен адрес почты"; break;
            case L_OTHER: head = "Вход здесь невозможен"; break;
            default: head = "Подключение…";
        }
        set(regular, 15 * sp, t.onSurfaceVariant);
        c.drawText(fit(head, w - 2 * pad), pad, y - text.ascent(), text);
        y += text.getFontSpacing() * 1.2f;
        if (!loginInfo.isEmpty()) y = drawWrapped(c, loginInfo, pad, y, w - 2 * pad, t.onSurface) + 4 * d;
        if (field) {
            float fh = 22 * sp * 1.6f;
            r.set(pad, y, w - pad, y + fh);
            fill.setColor(t.surfaceContainerHighest);
            c.drawRoundRect(r, 12 * d, 12 * d, fill);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(2 * d);
            stroke.setColor(t.primary);
            c.drawRoundRect(r, 12 * d, 12 * d, stroke);
            set(light, 22 * sp, t.onSurface);
            String s = fieldText;
            float maxW = w - 2 * pad - 20 * d;
            while (s.length() > 1 && text.measureText(s) > maxW) s = s.substring(1);
            c.drawText(s, pad + 10 * d, mid(r.centerY()), text);
            float cx = pad + 10 * d + text.measureText(s) + 2 * d;
            fill.setColor(t.primary);
            c.drawRect(cx, r.top + fh * 0.22f, cx + 1.5f * d, r.bottom - fh * 0.22f, fill);
            y += fh + 8 * d;
        }
        if (hint != null && !hint.isEmpty()) drawWrapped(c, hint, pad, y, w - 2 * pad, t.onSurfaceVariant);
    }

    /** Текст с переносами (13 sp); возвращает низ. */
    private float drawWrapped(Canvas c, String s, float x, float y, float w, int color) {
        small.setColor(color);
        StaticLayout l = new StaticLayout(s, small, (int) Math.max(1, w), Layout.Alignment.ALIGN_NORMAL, 1f, 0f, false);
        c.save();
        c.translate(x, y);
        l.draw(c);
        c.restore();
        return y + l.getHeight();
    }

    // ---------------- встроенный VPN-прокси (Xray SOCKS5) ----------------

    private void drawVpn(Canvas c, int w, float bottom) {
        String hTitle = vpnOnboarding ? "VPN перед входом" : "VPN · прокси";
        float hh = headH();
        if (vpnCount > 0) {
            String right = (vpnIndex + 1) + "/" + vpnCount;
            set(regular, 13 * sp, t.onSurfaceVariant);
            float rw = text.measureText(right);
            c.drawText(right, w - 12 * d - rw, mid(hh / 2), text);
            set(medium, 17 * sp, t.onSurface);
            c.drawText(fit(hTitle, w - 28 * d - rw), 12 * d, mid(hh / 2), text);
        } else {
            drawHeader(c, w, hTitle, t.onSurface);
        }

        float top = hh;
        float avail = bottom - top;

        // кнопка питания
        float rad = Math.min(w * 0.19f, avail * 0.16f);
        float cx = w / 2f, cy = top + rad + 8 * d;
        boolean on = vpnState == Vpn.ON, busy = vpnState == Vpn.CONNECTING;
        fill.setColor(on ? t.primary : busy ? t.secondaryContainer : t.surfaceContainerHigh);
        c.drawCircle(cx, cy, rad, fill);
        if (busy) { // бегущая дуга
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setColor(t.primary);
            stroke.setStrokeWidth(3 * d);
            float a = (SystemClock.uptimeMillis() % 1200) * 360f / 1200f;
            r.set(cx - rad + 2 * d, cy - rad + 2 * d, cx + rad - 2 * d, cy + rad - 2 * d);
            c.drawArc(r, a, 90, false, stroke);
            postInvalidateDelayed(50);
        }
        int glyph = on ? t.onPrimary : busy ? t.onSecondaryContainer : t.onSurfaceVariant;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setColor(glyph);
        stroke.setStrokeWidth(Math.max(2 * d, rad * 0.11f));
        float gr = rad * 0.42f;
        r.set(cx - gr, cy - gr, cx + gr, cy + gr);
        c.drawArc(r, -60, 300, false, stroke);
        c.drawLine(cx, cy - gr * 1.25f, cx, cy - gr * 0.15f, stroke);

        float y = cy + rad + 20 * d * fontScale;
        String st = on ? "Прокси включён" : busy ? "Подключение…" : "Прокси отключён";
        set(medium, 18 * sp, on ? t.primary : t.onSurface);
        center(c, st, cx, y);

        if (vpnCount == 0) {
            y += 24 * sp;
            set(regular, 14 * sp, t.onSurfaceVariant);
            center(c, "Нет VPN-конфигов", cx, y);
            y += 20 * sp;
            center(c, fit("OK или зелёная — скан QR", w - 16 * d), cx, y);
            if (vpnOnboarding) {
                y += 19 * sp;
                center(c, fit("Правая — войти без VPN", w - 16 * d), cx, y);
            }
            return;
        }

        // карточка сервера
        float cardTop = y + 8 * d;
        float cardH = 15 * sp * 3.0f;
        r.set(10 * d, cardTop, w - 10 * d, cardTop + cardH);
        fill.setColor(t.surfaceContainer);
        c.drawRoundRect(r, 14 * d, 14 * d, fill);
        float inner = w - 20 * d - 36 * d;
        set(medium, 16 * sp, t.onSurface);
        center(c, fit(vpnServer == null ? "" : vpnServer, inner), cx, cardTop + cardH * 0.42f);
        set(regular, 13 * sp, t.onSurfaceVariant);
        center(c, fit(vpnSummary == null ? "" : vpnSummary, inner), cx, cardTop + cardH * 0.80f);
        if (vpnCount > 1) {
            set(medium, 18 * sp, t.primary);
            c.drawText("‹", 16 * d, mid(cardTop + cardH / 2), text);
            c.drawText("›", w - 16 * d - text.measureText("›"), mid(cardTop + cardH / 2), text);
        }

        y = cardTop + cardH + 19 * sp;
        if (on) {
            set(regular, 13 * sp, t.onSurface);
            String line = Vpn.duration(SystemClock.elapsedRealtime() - vpnSince)
                    + "   ↑ " + Vpn.bytes(vpnUp) + "   ↓ " + Vpn.bytes(vpnDown);
            center(c, fit(line, w - 12 * d), cx, y);
            y += 18 * sp;
            String dline = vpnDelay != null ? vpnDelay : (vpnPort > 0 ? "SOCKS5 127.0.0.1:" + vpnPort : null);
            if (dline != null) {
                set(regular, 13 * sp, vpnDelayBad ? t.error : t.onSurfaceVariant);
                center(c, fit(dline, w - 12 * d), cx, y);
            }
        } else if (vpnError != null && !busy) {
            set(regular, 13 * sp, t.error);
            String e = vpnError;
            for (int line = 0; line < 3 && !e.isEmpty() && y < bottom - 4 * d; line++) {
                int n = text.breakText(e, true, w - 20 * d, null);
                String part = line == 2 && n < e.length() ? fit(e, w - 20 * d) : e.substring(0, n);
                center(c, part, cx, y);
                e = e.substring(Math.min(n, e.length())).trim();
                y += 16 * sp;
            }
        } else if (!busy) {
            set(regular, 13 * sp, t.onSurfaceVariant);
            center(c, fit("Зелёная — добавить по QR", w - 16 * d), cx, y);
        }
    }

    // ---------------- список чатов ----------------

    private void drawList(Canvas c, int w, float bottom) {
        String conn = tg.connText();
        if (!query.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < query.length(); i++) {
                if (i > 0) sb.append(' ');
                sb.append(T9.letters(query.charAt(i)));
            }
            drawHeader(c, w, "Поиск: " + sb, t.primary);
        } else if (conn != null) drawHeader(c, w, conn, t.primary);
        else drawHeader(c, w, archive ? "Архив" : "Чаты", t.onSurface);
        float y0 = headH();
        int n = shown.size();
        if (n == 0) {
            set(regular, 15 * sp, t.onSurfaceVariant);
            center(c, !query.isEmpty() ? "Ничего не найдено" : loaded ? "Чатов нет" : "Загрузка…", w / 2f, mid((y0 + bottom) / 2));
            return;
        }
        float rh = rowH(), view = bottom - y0;
        if (sel >= n) sel = n - 1;
        if (sel < 0) sel = 0;
        listTop = scrollTo(listTop, sel * rh, rh, view);
        c.save();
        c.clipRect(0, y0, w, bottom);
        float y = y0 - listTop;
        for (int i = 0; i < n; i++, y += rh) {
            if (y + rh < y0 || y > bottom) continue;
            boolean s = i == sel && sheet == null;
            if (s) {
                fill.setColor(t.primaryContainer);
                r.set(6 * d, y + 1.5f * d, w - 6 * d, y + rh - 1.5f * d);
                c.drawRoundRect(r, 14 * d, 14 * d, fill);
            }
            int fg = s ? t.onPrimaryContainer : t.onSurface, fgv = s ? t.onPrimaryContainer : t.onSurfaceVariant;
            float ar = Math.min(rh * 0.34f, 15 * d), ax = 14 * d + ar, cy = y + rh / 2, tx = ax + ar + 10 * d;
            TdApi.Chat ch = shown.get(i);
            drawAvatar(c, ch, ax, cy, ar);
            boolean unread = ch.unreadCount > 0 || ch.isMarkedAsUnread;
            boolean muted = tg.muted(ch);
            String when = ch.lastMessage != null ? Fmt.when(ch.lastMessage.date * 1000L) : "";
            set(regular, 13 * sp, unread && !s && !muted ? t.primary : fgv);
            float ww = text.measureText(when);
            c.drawText(when, w - 14 * d - ww, cy - 1.5f * d, text);
            float right = w - 14 * d - ww - 8 * d;
            set(unread ? medium : regular, 16 * sp, fg);
            c.drawText(fit(tg.chatTitle(ch.id), right - tx), tx, cy - 1.5f * d, text);
            set(regular, 13 * sp, fgv);
            float base2 = cy + 1.5f * d - text.ascent();
            float bcy = base2 + (text.ascent() + text.descent()) / 2;
            float sx = tx, sRight = w - 14 * d;
            if (unread) {
                set(medium, 11 * sp, t.onPrimary);
                String num = ch.unreadCount == 0 ? "" : ch.unreadCount > 999 ? "999+" : String.valueOf(ch.unreadCount);
                float bw = Math.max(16 * d, text.measureText(num) + 9 * d), bh = 15 * d;
                r.set(sRight - bw, bcy - bh / 2, sRight, bcy + bh / 2);
                int bg = muted ? t.outline : s ? t.onPrimaryContainer : t.primary;
                fill.setColor(bg);
                c.drawRoundRect(r, bh / 2, bh / 2, fill);
                text.setColor(s && !muted ? t.primaryContainer : t.onPrimary);
                center(c, num, r.centerX(), mid(bcy));
                sRight -= bw + 5 * d;
            }
            if (ch.unreadMentionCount > 0) {
                float bh = 15 * d;
                r.set(sRight - bh, bcy - bh / 2, sRight, bcy + bh / 2);
                fill.setColor(s ? t.onPrimaryContainer : t.primary);
                c.drawOval(r, fill);
                set(medium, 11 * sp, s ? t.primaryContainer : t.onPrimary);
                center(c, "@", r.centerX(), mid(bcy));
                sRight -= bh + 5 * d;
            }
            String prefix = null;
            int prefixColor = s ? fg : t.primary;
            String snip;
            TdApi.Message lm = ch.lastMessage;
            String dtext = draftText(ch);
            if (dtext != null) { prefix = "Черновик: "; prefixColor = s ? fg : t.error; snip = dtext; }
            else if (lm == null) snip = "";
            else {
                snip = Content.preview(tg, lm);
                if (Content.service(tg, lm) == null) {
                    if (lm.isOutgoing && !Tg.isChannel(ch) && !tg.isSaved(ch)) prefix = "Вы: ";
                    else if (Tg.isGroup(ch)) prefix = tg.senderName(lm.senderId) + ": ";
                }
            }
            if (prefix != null) {
                set(regular, 13 * sp, prefixColor);
                prefix = fit(prefix, (sRight - sx) * 0.5f);
                c.drawText(prefix, sx, base2, text);
                sx += text.measureText(prefix);
            }
            set(regular, 13 * sp, unread ? fg : fgv);
            c.drawText(fit(snip, sRight - sx), sx, base2, text);
        }
        c.restore();
        drawScrollbar(c, w, y0, view, n * rh, listTop);
    }

    static String draftText(TdApi.Chat ch) {
        if (ch.draftMessage == null || !(ch.draftMessage.content instanceof TdApi.DraftMessageContentText)) return null;
        TdApi.FormattedText ft = ((TdApi.DraftMessageContentText) ch.draftMessage.content).text;
        if (ft == null || ft.text == null || ft.text.trim().isEmpty()) return null;
        return ft.text.replace('\n', ' ');
    }

    private static float scrollTo(float top, float selTop, float selH, float view) {
        if (selTop - top < 0) top = selTop;
        if (selTop + selH - top > view) top = selTop + selH - view;
        return Math.max(0, top);
    }

    private void drawScrollbar(Canvas c, int w, float y0, float view, float totalH, float top) {
        if (totalH <= view) return;
        float th = Math.max(12 * d, view * view / totalH), ty = y0 + (view - th) * Math.min(1, top / (totalH - view));
        fill.setColor(t.outlineVariant);
        r.set(w - 3.5f * d, ty, w - 1 * d, ty + th);
        c.drawRoundRect(r, 1.5f * d, 1.5f * d, fill);
    }

    // ---------------- чат: раскладка ----------------

    private float bubbleMax(int w) {
        return w * 0.82f - 20 * d;
    }

    private Item item(TdApi.Message m, int w) {
        Item it = items.get(m.id);
        if (it != null && it.m == m) return it;
        it = build(m, w);
        items.put(m.id, it);
        return it;
    }

    private Item build(TdApi.Message m, int w) {
        Item it = new Item();
        it.m = m;
        it.out = m.isOutgoing;
        TdApi.Chat ch = tg.chats.get(m.chatId);
        if (ch != null && tg.isSaved(ch)) it.out = true;
        if (ch != null && Tg.isChannel(ch)) it.out = false;
        float max = bubbleMax(w), padH = 10 * d;
        String svc = Content.service(tg, m);
        if (svc != null) {
            it.service = true;
            small.setColor(0);
            it.text = new StaticLayout(svc, small, (int) (w * 0.8f), Layout.Alignment.ALIGN_CENTER, 1f, 0f, false);
            it.bw = w * 0.8f;
            it.bh = it.text.getHeight() + 8 * d;
            return it;
        }
        if (ch != null && Tg.isGroup(ch) && !m.isOutgoing) {
            it.sender = tg.senderName(m.senderId);
            long sid = m.senderId instanceof TdApi.MessageSenderUser ? ((TdApi.MessageSenderUser) m.senderId).userId
                    : m.senderId instanceof TdApi.MessageSenderChat ? ((TdApi.MessageSenderChat) m.senderId).chatId : 0;
            it.senderColor = avatarColor(sid);
        }
        String f = Content.forwardFrom(tg, m.forwardInfo);
        if (f != null) it.fwd = "Переслано от " + f;
        if (m.replyTo instanceof TdApi.MessageReplyToMessage) {
            TdApi.MessageReplyToMessage rt = (TdApi.MessageReplyToMessage) m.replyTo;
            TdApi.Message orig = null;
            for (TdApi.Message x : msgs) if (x.id == rt.messageId) { orig = x; break; }
            String name = rt.origin != null ? originName(rt.origin) : orig != null ? tg.senderName(orig.senderId) : "";
            String txt = rt.quote != null && rt.quote.text != null ? rt.quote.text.text
                    : rt.content != null ? previewOf(rt.content) : orig != null ? Content.preview(tg, orig) : "Сообщение";
            it.replyName = name == null || name.isEmpty() ? "Ответ" : name;
            it.reply = txt == null ? "" : txt.replace('\n', ' ');
        }
        TdApi.MessageContent c = m.content;
        String caption = Content.text(c);
        switch (c.getConstructor()) {
            case TdApi.MessagePhoto.CONSTRUCTOR: {
                TdApi.Photo ph = ((TdApi.MessagePhoto) c).photo;
                TdApi.PhotoSize ps = Content.size(ph, Math.round(Math.min(max, 160 * d)));
                if (ps != null) {
                    it.media = ps.photo;
                    it.mini = ph.minithumbnail;
                    fitMedia(it, ps.width, ps.height, Math.min(max, 160 * d), 170 * d);
                }
                break;
            }
            case TdApi.MessageSticker.CONSTRUCTOR: {
                TdApi.Sticker st = ((TdApi.MessageSticker) c).sticker;
                TdApi.File sf = Content.stickerFile(st);
                if (sf != null) {
                    it.sticker = true;
                    it.media = sf;
                    fitMedia(it, Math.max(1, st.width), Math.max(1, st.height), 100 * d, 100 * d);
                } else it.label = Content.label(tg, c);
                break;
            }
            case TdApi.MessageVideo.CONSTRUCTOR: {
                TdApi.Video v = ((TdApi.MessageVideo) c).video;
                if (v.thumbnail != null && v.thumbnail.format instanceof TdApi.ThumbnailFormatJpeg) {
                    it.media = v.thumbnail.file;
                    it.mini = v.minithumbnail;
                    fitMedia(it, Math.max(1, v.width), Math.max(1, v.height), Math.min(max, 160 * d), 140 * d);
                }
                it.label = Content.label(tg, c);
                break;
            }
            case TdApi.MessageVideoNote.CONSTRUCTOR: {
                TdApi.VideoNote vn = ((TdApi.MessageVideoNote) c).videoNote;
                it.sticker = true; // без пузыря
                it.round = true;
                if (vn.thumbnail != null && vn.thumbnail.format instanceof TdApi.ThumbnailFormatJpeg) it.media = vn.thumbnail.file;
                it.mini = vn.minithumbnail;
                if (it.media == null && it.mini == null) it.round = false;
                else fitMedia(it, 1, 1, 110 * d, 110 * d);
                it.label = "▶ " + Content.dur(vn.duration);
                if (!it.round) { it.sticker = false; it.label = Content.label(tg, c); }
                break;
            }
            case TdApi.MessageText.CONSTRUCTOR:
                break;
            default:
                it.label = Content.label(tg, c);
        }
        if (caption.isEmpty() && it.label == null && it.media == null) caption = " ";
        float cw = 0;
        if (!caption.isEmpty()) {
            it.text = new StaticLayout(caption, body, (int) max, Layout.Alignment.ALIGN_NORMAL, 1f, 0f, false);
            for (int li = 0; li < it.text.getLineCount(); li++) cw = Math.max(cw, it.text.getLineWidth(li));
        }
        set(medium, 13 * sp, 0);
        if (it.sender != null) cw = Math.max(cw, Math.min(max, text.measureText(it.sender)));
        if (it.label != null) cw = Math.max(cw, Math.min(max, text.measureText(it.label)));
        set(regular, 12 * sp, 0);
        if (it.fwd != null) cw = Math.max(cw, Math.min(max, text.measureText(it.fwd)));
        if (it.reply != null) cw = Math.max(cw, Math.min(max, Math.max(text.measureText(it.reply), text.measureText(it.replyName)) + 8 * d));
        if (it.media != null) cw = Math.max(cw, it.mw);
        it.meta = meta(m);
        set(regular, 11 * sp, 0);
        float tick = m.isOutgoing ? 16 * d : 0;
        cw = Math.max(cw, text.measureText(it.meta) + tick);
        float h = 7 * d;
        if (it.sender != null) h += 13 * sp * 1.35f;
        if (it.fwd != null) h += 12 * sp * 1.35f;
        if (it.reply != null) h += 12 * sp * 2.7f + 4 * d;
        if (it.media != null) h += it.mh + 4 * d;
        if (it.label != null) h += 13 * sp * 1.4f;
        if (it.text != null) h += it.text.getHeight();
        h += metaH() + 7 * d;
        it.bw = (it.sticker ? Math.max(it.mw, cw) : cw + 2 * padH);
        it.bh = h;
        return it;
    }

    private String originName(TdApi.MessageOrigin o) {
        TdApi.MessageForwardInfo f = new TdApi.MessageForwardInfo();
        f.origin = o;
        return Content.forwardFrom(tg, f);
    }

    private String previewOf(TdApi.MessageContent c) {
        String l = Content.label(tg, c), t = Content.text(c);
        if (l == null) return t;
        return t.isEmpty() ? l : l + ", " + t;
    }

    private void fitMedia(Item it, int pw, int ph, float maxW, float maxH) {
        float s = Math.min(maxW / pw, maxH / ph);
        it.mw = Math.max(24 * d, pw * s);
        it.mh = Math.max(24 * d, ph * s);
    }

    private String meta(TdApi.Message m) {
        String s = Fmt.hm(m.date * 1000L);
        if (m.editDate > 0) s = "изм. " + s;
        if (m.sendingState instanceof TdApi.MessageSendingStateFailed) s = "Не отправлено · " + s;
        return s;
    }

    private void ensureLayout(int w) {
        if (w <= 0) return;
        if (!layDirty && layW == w && layFor == msgs) return;
        if (layW != w) items.clear();
        layW = w;
        layFor = msgs;
        layDirty = false;
        int n = msgs.size();
        itemTop = new float[n + 1];
        itemH = new float[n + 1];
        sepH = new float[n + 1];
        float y = 4 * d, sep = 12 * sp * 1.9f, gap = 5 * d;
        HashMap<Long, Item> keep = new HashMap<>();
        for (int k = 0; k < n; k++) {
            TdApi.Message m = msgs.get(k);
            boolean newDay = k == 0 || !Fmt.sameDay(msgs.get(k - 1).date * 1000L, m.date * 1000L);
            Item it = item(m, w);
            keep.put(m.id, it);
            itemTop[k] = y;
            sepH[k] = newDay ? sep : 0;
            itemH[k] = sepH[k] + it.bh + gap;
            y += itemH[k];
        }
        items.clear();
        items.putAll(keep);
        itemTop[n] = y;
        itemH[n] = replyH() + 8 * d;
        total = y + itemH[n];
    }

    private float threadTop() {
        return chatHeadH();
    }

    private float threadBottom() {
        float b = getHeight() - softH();
        if (inputOpen && inputTop > 0) b = inputTop - counterH();
        return b;
    }

    private float contentTotal() {
        return inputOpen ? itemTop[itemTop.length - 1] : total;
    }

    private void clampScroll() {
        float view = threadBottom() - threadTop();
        float max = Math.max(0, contentTotal() - view);
        if (inputOpen || tsel >= msgs.size()) scroll = max;
        if (scroll > max) scroll = max;
        if (scroll < 0) scroll = 0;
    }

    /** ↑/↓: длинное сообщение сначала прокручивается, потом выделение переходит дальше. */
    void threadMove(int dir) {
        ensureLayout(getWidth());
        if (itemTop.length == 0) return;
        float view = threadBottom() - threadTop();
        int n = msgs.size();
        if (tsel > n) tsel = n;
        float top = itemTop[tsel] + sepH[tsel], bot = itemTop[tsel] + itemH[tsel];
        if (dir < 0) {
            if (tsel < n && top < scroll - 1) { scroll = Math.max(top, scroll - view * 0.7f); return; }
            if (tsel > 0) tsel--;
        } else {
            if (tsel < n && bot > scroll + view + 1) { scroll = Math.min(bot - view, scroll + view * 0.7f); return; }
            if (tsel < n) tsel++;
        }
        reveal(dir, view);
    }

    void threadEdge(boolean end) {
        ensureLayout(getWidth());
        tsel = end ? msgs.size() : 0;
        scroll = 0;
        if (end) clampScroll();
    }

    /** Показать выделенное сообщение (после загрузки чата — первое непрочитанное). */
    void revealSel() {
        ensureLayout(getWidth());
        if (tsel >= msgs.size() || tsel >= itemTop.length) { clampScroll(); return; }
        scroll = Math.max(0, itemTop[tsel] - 6 * d);
    }

    private void reveal(int dir, float view) {
        if (tsel >= msgs.size()) { clampScroll(); return; }
        float top = itemTop[tsel], bot = itemTop[tsel] + itemH[tsel];
        if (bot - top > view) scroll = dir > 0 ? top : bot - view;
        else if (top < scroll) scroll = top;
        else if (bot > scroll + view) scroll = bot - view;
    }

    // ---------------- чат: отрисовка ----------------

    private void drawChat(Canvas c, int w) {
        float hh = chatHeadH();
        String conn = tg.connText();
        set(medium, 17 * sp, t.onSurface);
        if (sub.isEmpty() && conn == null) c.drawText(fit(title, w - 24 * d), 12 * d, mid(hh / 2), text);
        else {
            float b1 = 3 * d - text.ascent();
            c.drawText(fit(title, w - 24 * d), 12 * d, b1, text);
            set(regular, 11 * sp, conn != null ? t.primary : t.onSurfaceVariant);
            c.drawText(fit(conn != null ? conn : sub, w - 24 * d), 12 * d, b1 + text.getFontSpacing() * 1.25f + 2 * d, text);
        }
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(Math.max(1, d * 0.75f));
        stroke.setColor(t.outlineVariant);
        c.drawLine(0, hh - 0.5f * d, w, hh - 0.5f * d, stroke);
        ensureLayout(w);
        clampScroll();
        float y0 = threadTop(), bottom = threadBottom();
        float shift = Math.max(0, bottom - y0 - contentTotal());
        int n = msgs.size();
        c.save();
        c.clipRect(0, y0, w, bottom);
        if (n == 0) {
            set(regular, 14 * sp, t.onSurfaceVariant);
            center(c, loaded ? "Сообщений нет" : "Загрузка…", w / 2f, mid(y0 + shift / 2));
        }
        for (int k = 0; k < n; k++) {
            float top = y0 + shift + itemTop[k] - scroll;
            if (top > bottom || top + itemH[k] < y0) continue;
            TdApi.Message m = msgs.get(k);
            if (sepH[k] > 0) {
                set(medium, 12 * sp, t.onSurfaceVariant);
                center(c, Fmt.day(m.date * 1000L), w / 2f, mid(top + sepH[k] / 2));
                top += sepH[k];
            }
            drawItem(c, item(m, w), w, top, k == tsel && !inputOpen && sheet == null);
        }
        if (!inputOpen) {
            float top = y0 + shift + itemTop[n] - scroll + 4 * d, rh = replyH();
            r.set(8 * d, top, w - 8 * d, top + rh);
            boolean s = tsel >= n && sheet == null;
            fill.setColor(t.surfaceContainerHighest);
            c.drawRoundRect(r, rh / 2, rh / 2, fill);
            if (s) {
                stroke.setStyle(Paint.Style.STROKE);
                stroke.setStrokeWidth(2 * d);
                stroke.setColor(t.primary);
                c.drawRoundRect(r, rh / 2, rh / 2, stroke);
            }
            boolean empty = draft == null || draft.isEmpty();
            set(regular, 15 * sp, empty ? t.onSurfaceVariant : t.onSurface);
            String s1 = !canWrite ? "Писать нельзя" : empty ? (replyLine != null ? "Ответить…" : "Написать сообщение") : draft.replace('\n', ' ');
            c.drawText(fit(s1, w - 40 * d), 20 * d, mid(r.centerY()), text);
        }
        c.restore();
        if (inputOpen && inputTop > 0) {
            set(regular, 12 * sp, replyLine != null ? t.primary : t.onSurfaceVariant);
            String lab = replyLine != null ? "↩ " + replyLine : inputLabel;
            c.drawText(fit(lab, w - 24 * d), 12 * d, mid(inputTop - counterH() / 2), text);
        } else {
            drawScrollbar(c, w, y0, bottom - y0, total, scroll);
        }
    }

    private void drawItem(Canvas c, Item it, int w, float top, boolean selected) {
        float padH = 10 * d;
        if (it.service) {
            float tw = 0;
            for (int li = 0; li < it.text.getLineCount(); li++) tw = Math.max(tw, it.text.getLineWidth(li));
            r.set((w - tw) / 2 - 8 * d, top, (w + tw) / 2 + 8 * d, top + it.bh);
            fill.setColor(t.surfaceContainerHigh);
            c.drawRoundRect(r, 10 * d, 10 * d, fill);
            if (selected) outline(c, 10 * d);
            small.setColor(t.onSurfaceVariant);
            c.save();
            c.translate((w - it.bw) / 2, top + 4 * d);
            it.text.draw(c);
            c.restore();
            return;
        }
        float x = it.out ? w - 8 * d - it.bw : 8 * d;
        r.set(x, top, x + it.bw, top + it.bh);
        int bg = it.out ? t.primaryContainer : t.surfaceContainerHigh, fg = it.out ? t.onPrimaryContainer : t.onSurface;
        if (!it.sticker) {
            fill.setColor(bg);
            c.drawRoundRect(r, 14 * d, 14 * d, fill);
        }
        if (selected && !it.round) outline(c, 14 * d);
        float cx = it.sticker ? x : x + padH, cw = it.bw - (it.sticker ? 0 : 2 * padH);
        float y = top + 7 * d;
        if (it.sender != null) {
            set(medium, 13 * sp, t.dark ? lighten(it.senderColor) : it.senderColor);
            c.drawText(fit(it.sender, cw), cx, y - text.ascent(), text);
            y += 13 * sp * 1.35f;
        }
        if (it.fwd != null) {
            set(regular, 12 * sp, it.out ? ThemeColors.withAlpha(fg, 0xC0) : t.primary);
            c.drawText(fit(it.fwd, cw), cx, y - text.ascent(), text);
            y += 12 * sp * 1.35f;
        }
        if (it.reply != null) {
            float rh = 12 * sp * 2.7f;
            fill.setColor(it.out ? t.onPrimaryContainer : t.primary);
            c.drawRect(cx, y + 2 * d, cx + 2 * d, y + rh - 2 * d, fill);
            set(medium, 12 * sp, it.out ? t.onPrimaryContainer : t.primary);
            float lh = 12 * sp * 1.3f;
            c.drawText(fit(it.replyName, cw - 8 * d), cx + 7 * d, y + 2 * d - text.ascent(), text);
            set(regular, 12 * sp, ThemeColors.withAlpha(fg, 0xC0));
            c.drawText(fit(it.reply, cw - 8 * d), cx + 7 * d, y + 2 * d + lh - text.ascent(), text);
            y += rh + 4 * d;
        }
        if (it.media != null) {
            Bitmap b = img == null || it.media == null ? null : img.get(it.media, Math.round(it.mw), Math.round(it.mh), it.sticker && !it.round, 8);
            if (b == null && it.mini != null && img != null) b = img.mini(it.mini, String.valueOf(it.m.id));
            r.set(cx, y, cx + it.mw, y + it.mh);
            if (it.round) {
                if (b != null) {
                    c.save();
                    p.reset();
                    p.addCircle(r.centerX(), r.centerY(), r.width() / 2, Path.Direction.CW);
                    c.clipPath(p);
                    c.drawBitmap(b, null, r, bmp);
                    c.restore();
                } else {
                    fill.setColor(t.surfaceContainerHighest);
                    c.drawOval(r, fill);
                }
                if (selected) {
                    stroke.setStyle(Paint.Style.STROKE);
                    stroke.setStrokeWidth(2 * d);
                    stroke.setColor(t.primary);
                    c.drawOval(r, stroke);
                }
            } else if (b != null) {
                c.save();
                p.reset();
                p.addRoundRect(r, 8 * d, 8 * d, Path.Direction.CW);
                if (!it.sticker) c.clipPath(p);
                c.drawBitmap(b, null, r, bmp);
                c.restore();
            } else if (!it.sticker) {
                fill.setColor(t.surfaceContainerHighest);
                c.drawRoundRect(r, 8 * d, 8 * d, fill);
            } else {
                set(regular, 13 * sp, t.onSurfaceVariant);
                center(c, Content.label(tg, it.m.content), r.centerX(), mid(r.centerY()));
            }
            y += it.mh + 4 * d;
        }
        if (it.label != null) {
            set(medium, 13 * sp, it.out ? t.onPrimaryContainer : t.primary);
            c.drawText(fit(it.label, cw), cx, y - text.ascent(), text);
            y += 13 * sp * 1.4f;
        }
        if (it.text != null) {
            body.setColor(fg);
            c.save();
            c.translate(cx, y);
            it.text.draw(c);
            c.restore();
        }
        TdApi.Message m = it.m;
        boolean failed = m.sendingState instanceof TdApi.MessageSendingStateFailed;
        int mc = failed ? t.error : it.sticker ? t.onSurfaceVariant : ThemeColors.withAlpha(fg, 0xB0);
        set(failed ? medium : regular, 11 * sp, mc);
        float tickW = m.isOutgoing && !failed ? 16 * d : 0;
        float mw = text.measureText(it.meta) + tickW;
        float right = it.sticker ? x + it.bw : x + it.bw - padH;
        float my = top + it.bh - 7 * d - metaH() / 2;
        c.drawText(it.meta, right - mw, mid(my), text);
        if (tickW > 0) drawTicks(c, m, right - tickW * 0.45f, my, mc);
    }

    private static int lighten(int c) {
        int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
        r = r + (255 - r) / 2;
        g = g + (255 - g) / 2;
        b = b + (255 - b) / 2;
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private void outline(Canvas c, float rad) {
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(2 * d);
        stroke.setColor(t.primary);
        c.drawRoundRect(r, rad, rad, stroke);
    }

    /** Галочки: одна — отправлено, две — прочитано, часики — отправляется. */
    private void drawTicks(Canvas c, TdApi.Message m, float cx, float cy, int color) {
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(1.4f * d);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        stroke.setColor(color);
        float u = d * 0.9f;
        if (m.sendingState instanceof TdApi.MessageSendingStatePending) {
            c.drawCircle(cx, cy, 4.5f * u, stroke);
            c.drawLine(cx, cy, cx, cy - 3 * u, stroke);
            c.drawLine(cx, cy, cx + 2.2f * u, cy, stroke);
            return;
        }
        TdApi.Chat ch = tg.chats.get(m.chatId);
        boolean two = ch != null && (m.id <= ch.lastReadOutboxMessageId || tg.isSaved(ch));
        p.reset();
        float x = two ? cx - 2.5f * u : cx;
        p.moveTo(x - 4 * u, cy);
        p.lineTo(x - 1.3f * u, cy + 2.8f * u);
        p.lineTo(x + 4 * u, cy - 3 * u);
        if (two) {
            p.moveTo(x + 1.7f * u, cy + 2.8f * u);
            p.lineTo(x + 9 * u, cy - 3 * u);
        }
        c.drawPath(p, stroke);
    }

    // ---------------- фото ----------------

    private void drawPhoto(Canvas c, int w, int h) {
        c.drawColor(0xFF000000);
        float bottom = h - softH();
        Bitmap b = sendBmp != null ? sendBmp : img == null || photoFile == null ? null : img.get(photoFile, w * 2, Math.round(bottom * 2), false, 32);
        boolean full = b != null;
        if (b == null && photoMini != null && img != null) b = img.mini(photoMini, photoKey);
        if (b != null) {
            float s = Math.min(w / (float) b.getWidth(), bottom / (float) b.getHeight()) * zoom;
            float bw = b.getWidth() * s, bh = b.getHeight() * s;
            float maxX = Math.max(0, (bw - w) / 2), maxY = Math.max(0, (bh - bottom) / 2);
            panX = Math.max(-maxX, Math.min(maxX, panX));
            panY = Math.max(-maxY, Math.min(maxY, panY));
            float x = (w - bw) / 2 + panX, y = (bottom - bh) / 2 + panY;
            r.set(x, y, x + bw, y + bh);
            c.save();
            c.clipRect(0, 0, w, bottom);
            c.drawBitmap(b, null, r, bmp);
            c.restore();
        }
        if (!full) {
            set(regular, 14 * sp, 0xFFFFFFFF);
            center(c, "Загрузка…", w / 2f, mid(bottom / 2));
        }
        if (sendBmp != null && !inputOpen && sheet == null) {
            String cap = sendCaption.isEmpty() ? "Без подписи" : sendCaption;
            set(regular, 13 * sp, sendCaption.isEmpty() ? 0xB0FFFFFF : 0xFFFFFFFF);
            float lh = 13 * sp * 1.9f;
            fill.setColor(0x99000000);
            c.drawRect(0, bottom - lh, w, bottom, fill);
            c.drawText(fit(cap, w - 16 * d), 8 * d, mid(bottom - lh / 2), text);
        }
    }

    // ---------------- бар, панель, всплывашка ----------------

    private void drawSoftBar(Canvas c, int w, int h) {
        float softH = softH(), top = h - softH;
        boolean raised = sheet != null || inputOpen;
        fill.setColor(screen == PHOTO && sheet == null ? 0xFF000000 : raised ? t.surfaceContainerHigh : t.surface);
        c.drawRect(0, top, w, h, fill);
        String left, center, right;
        if (sheet != null) {
            left = ""; center = sheet.size() > 0 ? "Выбрать" : ""; right = "Назад";
        } else if (inputOpen) {
            left = "Скрыть"; center = inputLabel.isEmpty() ? "Отправить" : "Готово"; right = draftEmpty ? "Закрыть" : "Стереть";
        } else if (screen == LOGIN) {
            left = "Меню";
            switch (login) {
                case L_PHONE: case L_CODE: case L_EMAIL_CODE: center = "Далее"; right = typed.isEmpty() ? (login == L_PHONE ? "Выход" : "Назад") : "Стереть"; break;
                case L_PASSWORD: case L_NAME: case L_EMAIL: center = "Ввести"; right = "Назад"; break;
                default: center = ""; right = login == L_QR ? "Назад" : "Выход";
            }
        } else if (screen == VPN) {
            left = "Меню";
            if (vpnCount == 0) {
                center = "Скан QR";
                right = vpnOnboarding ? "Без VPN" : "Назад";
            } else if (vpnOnboarding) {
                center = vpnState == Vpn.OFF ? "Включить" : "К входу";
                right = vpnState == Vpn.OFF ? "Без VPN" : "Выкл";
            } else {
                center = vpnState == Vpn.OFF ? "Включить" : "Выключить";
                right = "Назад";
            }
        } else if (screen == LIST) {
            left = "Меню";
            center = shown.isEmpty() ? "" : "Открыть";
            right = !query.isEmpty() ? "Стереть" : archive ? "Назад" : "Выход";
        } else if (screen == CHAT) {
            left = "Меню"; center = tsel >= msgs.size() ? "Написать" : "Действия"; right = "Назад";
        } else {
            if (sendBmp != null) { left = "Подпись"; center = "Отправить"; right = "Отмена"; }
            else { left = ""; center = zoom > 1 ? "Уменьшить" : "Увеличить"; right = "Назад"; }
        }
        int fg = screen == PHOTO && sheet == null ? 0xFFFFFFFF : t.onSurface;
        set(medium, 15 * sp, fg);
        float base = mid(top + softH / 2);
        c.drawText(left, 10 * d, base, text);
        c.drawText(right, w - 10 * d - text.measureText(right), base, text);
        text.setColor(screen == PHOTO && sheet == null ? 0xFFFFFFFF : t.primary);
        c.drawText(center, (w - text.measureText(center)) / 2, base, text);
    }

    private void drawSheet(Canvas c, int w, int h, float softH, Sheet s) {
        float rowH = 34 * sp / baseSp * d;
        float titleH = 40 * d * fontScale;
        float bottom = h - softH;
        float maxList = h * 0.82f - softH - titleH;
        int visible = Math.max(1, (int) (maxList / rowH));
        int rows = Math.min(visible, Math.max(1, s.size()));
        if (s.sel < s.top) s.top = s.sel;
        if (s.sel >= s.top + visible) s.top = s.sel - visible + 1;
        float top = bottom - titleH - rows * rowH - 8 * d;
        float rad = 24 * d;
        fill.setColor(t.surfaceContainerHigh);
        r.set(0, top, w, bottom + rad);
        c.drawRoundRect(r, rad, rad, fill);
        set(medium, 17 * sp, t.onSurface);
        float tb = top + titleH / 2 - (text.ascent() + text.descent()) / 2 + 2 * d;
        c.drawText(fit(s.title, w - 70 * d), 20 * d, tb, text);
        if (s.size() > visible) {
            set(regular, 13 * sp, t.onSurfaceVariant);
            String pos = (s.sel + 1) + "/" + s.size();
            c.drawText(pos, w - 20 * d - text.measureText(pos), tb, text);
        }
        if (s.size() == 0) {
            set(regular, 15 * sp, t.onSurfaceVariant);
            c.drawText("Пусто", 20 * d, top + titleH + rowH / 2 - (text.ascent() + text.descent()) / 2, text);
        }
        float y = top + titleH;
        for (int k = s.top; k < Math.min(s.size(), s.top + visible); k++, y += rowH) {
            boolean sel = k == s.sel;
            if (sel) {
                fill.setColor(t.primaryContainer);
                r.set(8 * d, y + 2 * d, w - 8 * d, y + rowH - 2 * d);
                c.drawRoundRect(r, (rowH - 4 * d) / 2, (rowH - 4 * d) / 2, fill);
            }
            float left = 20 * d, right = w - 20 * d;
            String val = s.value != null ? s.value[k] : null;
            if (val != null) {
                if (sel && s.adjust != null && s.adjust[k]) val = "‹ " + val + " ›";
                set(regular, 15 * sp, sel ? t.onPrimaryContainer : t.onSurfaceVariant);
                float vw = Math.min(text.measureText(val), (right - left) * 0.55f);
                float cy = y + rowH / 2 - (text.ascent() + text.descent()) / 2;
                c.drawText(fit(val, vw + 1), right - vw, cy, text);
                right -= vw + 8 * d;
            }
            set(sel ? medium : regular, 16 * sp, sel ? t.onPrimaryContainer : t.onSurface);
            float cy = y + rowH / 2 - (text.ascent() + text.descent()) / 2;
            c.drawText(fit(s.main[k], right - left), left, cy, text);
        }
    }

    private void drawSnack(Canvas c, int w, int h) {
        set(regular, 14 * sp, t.surface);
        String s = fit(snack, w - 48 * d);
        float tw = text.measureText(s);
        float ch = 14 * sp * 2.2f;
        float bottom = (inputOpen && inputTop > 0 ? inputTop - counterH() : h - softH()) - 8 * d;
        r.set((w - tw) / 2 - 16 * d, bottom - ch, (w + tw) / 2 + 16 * d, bottom);
        fill.setColor(t.onSurface);
        c.drawRoundRect(r, ch / 2, ch / 2, fill);
        c.drawText(s, (w - tw) / 2, mid(r.centerY()), text);
    }

    /** Сообщения, которые сейчас видны на экране (для viewMessages). */
    long[] visibleIds() {
        ArrayList<Long> out = new ArrayList<>();
        for (TdApi.Message m : msgs) out.add(m.id);
        int from = Math.max(0, out.size() - 100);
        long[] a = new long[out.size() - from];
        for (int k = from; k < out.size(); k++) a[k - from] = out.get(k);
        return a;
    }
}
