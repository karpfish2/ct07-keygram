package io.github.keygram;

import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.os.IBinder;

import org.drinkless.tdlib.TdApi;

import java.util.ArrayList;
import java.util.List;

/**
 * Связка встроенного Xray-прокси (процесс :xray, локальный SOCKS5) с TDLib.
 * При включении сервера поднимает Xray на 127.0.0.1:<port> и автоматически включает этот SOCKS5 в TDLib.
 * TUN и VpnService не используются вообще.
 */
final class VpnManager {
    static final String XRAY_COMMENT = "keygram-xray";

    interface Listener {
        void onVpnState();
    }

    private final Tg tg;
    final VpnStore store;
    private final ArrayList<Listener> listeners = new ArrayList<>();

    int state = XrayService.OFF;
    int port;
    String name = "", error;
    long since, up, down;
    long delayMs = Long.MIN_VALUE;

    private int reqSeq, appliedSeq, appliedPort;
    private boolean bound;

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName cn, IBinder service) {
        }

        @Override
        public void onServiceDisconnected(ComponentName cn) {
            if (state != XrayService.OFF) {
                state = XrayService.OFF;
                port = 0;
                delayMs = Long.MIN_VALUE;
                appliedPort = 0;
                notifyListeners();
            }
        }
    };

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            int s = i.getIntExtra("state", XrayService.OFF);
            int p = i.getIntExtra("port", 0);
            int rseq = i.getIntExtra("seq", 0);
            state = s;
            port = p;
            String n = i.getStringExtra("name");
            if (n != null) name = n;
            error = shortError(i.getStringExtra("error"));
            since = i.getLongExtra("since", 0);
            up = i.getLongExtra("up", 0);
            down = i.getLongExtra("down", 0);
            delayMs = i.getLongExtra("delay", Long.MIN_VALUE);

            if (s == XrayService.ON && p > 0) {
                boolean switched = appliedSeq != 0 && rseq != appliedSeq;
                if (rseq != appliedSeq || p != appliedPort) {
                    appliedSeq = rseq;
                    appliedPort = p;
                    applyTdProxy(true, p, switched);
                }
            } else if (s == XrayService.OFF) {
                unbind();
                appliedPort = 0;
                if (error != null) {
                    store.setEnabled(false);
                    applyTdProxy(false, 0, false);
                }
            }
            notifyListeners();
        }
    };

    VpnManager(Tg tg) {
        this.tg = tg;
        this.store = new VpnStore(tg.app);
        tg.app.registerReceiver(receiver, new IntentFilter(XrayService.ACTION_STATE));
    }

    void addListener(Listener l) {
        if (!listeners.contains(l)) listeners.add(l);
    }

    void removeListener(Listener l) {
        listeners.remove(l);
    }

    private void notifyListeners() {
        for (Listener l : new ArrayList<>(listeners)) l.onVpnState();
    }

    void autoStartIfEnabled() {
        if (store.enabled && store.currentServer() != null) startCurrent();
    }

    /** Запустить (или перезапустить на новом сервере) локальный SOCKS5-прокси Xray. */
    void startCurrent() {
        VpnLinks.Server s = store.currentServer();
        if (s == null) return;
        store.setEnabled(true);
        reqSeq++;
        state = XrayService.CONNECTING;
        name = s.name;
        error = null;
        delayMs = Long.MIN_VALUE;
        bind();
        tg.app.startService(new Intent(tg.app, XrayService.class)
                .setAction(XrayService.ACTION_START)
                .putExtra("link", s.link)
                .putExtra("name", s.name)
                .putExtra("seq", reqSeq));
        notifyListeners();
    }

    /** Пользователь выключил встроенный VPN: отключить прокси в TDLib и остановить процесс :xray. */
    void stopUser() {
        store.setEnabled(false);
        applyTdProxy(false, 0, false);
        stopServiceOnly();
    }

    /** Пользователь вручную выбрал сторонний прокси TDLib или «Без прокси» — остановить Xray. */
    void onExternalProxySelected() {
        store.setEnabled(false);
        stopServiceOnly();
    }

    /** Остановить процесс :xray (например, при закрытии приложения), не сбрасывая флаг enabled. */
    void stopServiceOnly() {
        unbind();
        state = XrayService.OFF;
        port = 0;
        delayMs = Long.MIN_VALUE;
        appliedPort = 0;
        if (xrayProcessAlive()) {
            tg.app.startService(new Intent(tg.app, XrayService.class).setAction(XrayService.ACTION_STOP));
        }
        notifyListeners();
    }

    void query() {
        if (xrayProcessAlive()) {
            tg.app.startService(new Intent(tg.app, XrayService.class).setAction(XrayService.ACTION_QUERY));
        } else if (state != XrayService.OFF) {
            unbind();
            state = XrayService.OFF;
            port = 0;
            delayMs = Long.MIN_VALUE;
            appliedPort = 0;
            notifyListeners();
        }
    }

    void test() {
        if (state == XrayService.ON) {
            tg.app.startService(new Intent(tg.app, XrayService.class).setAction(XrayService.ACTION_TEST));
        }
    }

    /** Вызывается из Tg после SetTdlibParameters: синхронизирует локальный прокси с состоянием Xray. */
    void syncOnTdReady() {
        if (state == XrayService.ON && port > 0) {
            appliedSeq = reqSeq;
            appliedPort = port;
            applyTdProxy(true, port, false);
        } else if (!store.enabled) {
            applyTdProxy(false, 0, false);
        }
    }

    static boolean isXrayProxy(TdApi.AddedProxy ap) {
        if (ap == null) return false;
        if (XRAY_COMMENT.equals(ap.comment)) return true;
        return ap.proxy != null && "127.0.0.1".equals(ap.proxy.server)
                && ap.proxy.type instanceof TdApi.ProxyTypeSocks5;
    }

    private void applyTdProxy(final boolean enable, final int p, final boolean reconnect) {
        if (!tg.paramsSent) return;
        tg.send(new TdApi.GetProxies(), new Tg.Cb() {
            @Override
            public void on(TdApi.Object o) {
                if (!(o instanceof TdApi.AddedProxies)) return;
                TdApi.AddedProxy[] list = ((TdApi.AddedProxies) o).proxies;
                if (enable) {
                    TdApi.AddedProxy match = null;
                    for (TdApi.AddedProxy ap : list) {
                        if (isXrayProxy(ap)) {
                            if (match == null && ap.proxy != null && ap.proxy.port == p) match = ap;
                            else tg.send(new TdApi.RemoveProxy(ap.id));
                        }
                    }
                    if (match != null) {
                        if (!match.isEnabled) {
                            tg.send(new TdApi.EnableProxy(match.id));
                        } else if (reconnect) {
                            final int id = match.id;
                            tg.send(new TdApi.DisableProxy(), new Tg.Cb() {
                                @Override
                                public void on(TdApi.Object r) {
                                    if (state == XrayService.ON && port == p) tg.send(new TdApi.EnableProxy(id));
                                }
                            });
                        }
                    } else {
                        TdApi.Proxy pr = new TdApi.Proxy();
                        pr.server = "127.0.0.1";
                        pr.port = p;
                        TdApi.ProxyTypeSocks5 s5 = new TdApi.ProxyTypeSocks5();
                        s5.username = "";
                        s5.password = "";
                        pr.type = s5;
                        TdApi.AddProxy add = new TdApi.AddProxy();
                        add.proxy = pr;
                        add.enable = true;
                        add.comment = XRAY_COMMENT;
                        tg.send(add);
                    }
                } else {
                    for (TdApi.AddedProxy ap : list) {
                        if (ap.isEnabled && isXrayProxy(ap)) {
                            tg.send(new TdApi.DisableProxy());
                            break;
                        }
                    }
                }
            }
        });
    }

    private void bind() {
        if (bound) return;
        try {
            bound = tg.app.bindService(new Intent(tg.app, XrayService.class), conn, Context.BIND_AUTO_CREATE);
        } catch (Exception ignored) {
            bound = false;
        }
    }

    private void unbind() {
        if (!bound) return;
        bound = false;
        try {
            tg.app.unbindService(conn);
        } catch (Exception ignored) {
        }
    }

    boolean xrayProcessAlive() {
        ActivityManager am = (ActivityManager) tg.app.getSystemService(Context.ACTIVITY_SERVICE);
        List<ActivityManager.RunningAppProcessInfo> l = am.getRunningAppProcesses();
        if (l == null) return false;
        String me = tg.app.getPackageName() + ":xray";
        for (ActivityManager.RunningAppProcessInfo p : l) if (me.equals(p.processName)) return true;
        return false;
    }

    String delayText() {
        if (delayMs == Long.MIN_VALUE) return null;
        if (delayMs == Long.MIN_VALUE + 1) return "Проверка связи…";
        if (delayMs < 0) return "Сервер не отвечает";
        return "Связь есть: " + delayMs + " мс";
    }

    boolean delayBad() {
        return delayMs < 0 && delayMs != Long.MIN_VALUE && delayMs != Long.MIN_VALUE + 1;
    }

    /** Ошибки ядра — цепочка «a: … > b: … > c: суть»: на экран 240×320 — только последнее звено. */
    static String shortError(String e) {
        if (e == null) return null;
        int gt = e.lastIndexOf(" > ");
        if (gt < 0) return e;
        String last = e.substring(gt + 3);
        int colon = last.indexOf(": ");
        if (colon > 0 && last.substring(0, colon).contains("/")) last = last.substring(colon + 2);
        return "Ошибка конфига: " + last;
    }
}
