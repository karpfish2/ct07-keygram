package io.github.keygram;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;

import org.drinkless.tdlib.TdApi;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Полная реализация встроенного Xray SOCKS5-прокси (без TUN) и импорта VPN-конфигов по QR.
 * Подставляется при сборке KeyGram-Xray (XRAY=1).
 */
final class Vpn {
    static final boolean ENABLED = true;
    static final int OFF = XrayService.OFF, CONNECTING = XrayService.CONNECTING, ON = XrayService.ON;

    interface Listener {
        void onVpnState();
    }

    interface AsyncCb {
        void onDone(String snack, boolean openVpn, boolean autoConnect);
    }

    private final Tg tg;
    private final VpnManager mgr;
    private final ArrayList<Listener> listeners = new ArrayList<>();
    private HandlerThread worker;
    private Handler wh;
    private boolean subBusy;

    Vpn(Tg tg) {
        this.tg = tg;
        this.mgr = new VpnManager(tg);
        this.mgr.addListener(new VpnManager.Listener() {
            @Override
            public void onVpnState() {
                for (Listener l : new ArrayList<>(listeners)) l.onVpnState();
            }
        });
    }

    private synchronized Handler worker() {
        if (wh == null) {
            worker = new HandlerThread("vpn-ui");
            worker.start();
            wh = new Handler(worker.getLooper());
        }
        return wh;
    }

    void addListener(Listener l) {
        if (!listeners.contains(l)) listeners.add(l);
    }

    void removeListener(Listener l) {
        listeners.remove(l);
    }

    void autoStart() { mgr.autoStartIfEnabled(); }
    void stopServiceOnly() { mgr.stopServiceOnly(); }
    void syncOnTdReady() { mgr.syncOnTdReady(); }
    void onExternalProxySelected() { mgr.onExternalProxySelected(); }
    void query() { mgr.query(); }
    void test() { mgr.test(); }
    void startCurrent() { mgr.startCurrent(); }
    void stopUser() { mgr.stopUser(); }

    int state() { return mgr.state; }
    int port() { return mgr.port; }
    String error() { return mgr.error; }
    long since() { return mgr.since; }
    long up() { return mgr.up; }
    long down() { return mgr.down; }
    String delayText() { return mgr.delayText(); }
    boolean delayBad() { return mgr.delayBad(); }

    int serverCount() { return mgr.store.servers.size(); }
    int currentIndex() { return mgr.store.current; }

    String currentName() {
        VpnLinks.Server s = mgr.store.currentServer();
        return s != null ? s.name : null;
    }

    String currentSummary() {
        VpnLinks.Server s = mgr.store.currentServer();
        return s != null ? s.summary() : null;
    }

    private String currentLink() {
        VpnLinks.Server s = mgr.store.currentServer();
        return s != null ? s.link : null;
    }

    int subCount() { return mgr.store.subs.size(); }

    void step(int dir) {
        int n = mgr.store.servers.size();
        if (n < 2) return;
        mgr.store.current = (mgr.store.current + dir + n) % n;
        mgr.store.saveServers();
    }

    boolean select(int i) {
        if (i < 0 || i >= mgr.store.servers.size()) return false;
        boolean changed = i != mgr.store.current;
        mgr.store.current = i;
        mgr.store.saveServers();
        if (changed || mgr.state == OFF) mgr.startCurrent();
        return true;
    }

    String serverName(int i) {
        return i >= 0 && i < mgr.store.servers.size() ? mgr.store.servers.get(i).name : "";
    }

    String serverListSummary(int i) {
        if (i < 0 || i >= mgr.store.servers.size()) return "";
        String sum = mgr.store.servers.get(i).summary();
        int dot = sum.indexOf(' ');
        return dot > 0 ? sum.substring(0, dot) : sum;
    }

    List<String> serverInfoLines(int i) {
        if (i < 0 || i >= mgr.store.servers.size()) return Collections.emptyList();
        VpnLinks.Server x = mgr.store.servers.get(i);
        String sub = x.sub.isEmpty() ? "нет" : Uri.parse(x.sub).getHost();
        List<String> lines = new ArrayList<>();
        lines.add("Протокол: " + x.summary());
        lines.add("Адрес: " + (x.address().isEmpty() ? "—" : x.address()));
        lines.add("Подписка: " + sub);
        return lines;
    }

    boolean removeServer(int i) {
        if (i < 0 || i >= mgr.store.servers.size()) return false;
        boolean wasCur = i == mgr.store.current;
        mgr.store.remove(i);
        if (wasCur && mgr.state != OFF) {
            if (mgr.store.servers.isEmpty()) mgr.stopUser();
            else mgr.startCurrent();
        }
        return wasCur;
    }

    boolean isVpnLink(String url) { return VpnLinks.isLink(url); }
    boolean looksLikeVpn(String text) { return VpnLinks.looksLikeVpn(text); }

    Intent scanIntent(Context c) {
        return new Intent(c, ScanActivity.class);
    }

    void decodeQrFile(final String path, final AsyncCb cb) {
        worker().post(new Runnable() {
            @Override
            public void run() {
                final String t = Qr.decodeFile(path);
                tg.h.post(new Runnable() {
                    @Override
                    public void run() {
                        if (t == null) cb.onDone("QR не найден на картинке", false, false);
                        else importText(t, cb);
                    }
                });
            }
        });
    }

    void importText(String text, AsyncCb cb) {
        text = text.trim();
        if (VpnLinks.isSubscription(text)) {
            fetchSubs(Collections.singletonList(text), cb);
            return;
        }
        List<VpnLinks.Server> l = VpnLinks.parseList(text);
        if (l.isEmpty()) {
            cb.onDone(text.toLowerCase().startsWith("ss://") || text.contains("://")
                    ? "Ссылка не разобрана" : "Это не VPN-конфиг", false, false);
            return;
        }
        String before = currentLink();
        int added = mgr.store.add(l, null);
        String snack = added == 0 ? "Уже есть в списке" : added == 1 ? "Добавлен: " + l.get(0).name
                : "Добавлено серверов: " + added;
        String now = currentLink();
        boolean connect = mgr.state == OFF || (now != null && !now.equals(before));
        if (connect) mgr.startCurrent();
        cb.onDone(snack, true, connect);
    }

    void updateSubs(AsyncCb cb) {
        if (mgr.store.subs.isEmpty()) return;
        fetchSubs(new ArrayList<>(mgr.store.subs), cb);
    }

    private void fetchSubs(final List<String> urls, final AsyncCb cb) {
        if (subBusy) return;
        subBusy = true;
        cb.onDone(urls.size() == 1 ? "Загрузка подписки…" : "Обновление подписок…", false, false);
        worker().post(new Runnable() {
            @Override
            public void run() {
                final List<List<VpnLinks.Server>> got = new ArrayList<>();
                final List<String> ok = new ArrayList<>();
                String err = null;
                for (String u : urls) {
                    try {
                        got.add(VpnSub.fetch(tg.app, u));
                        ok.add(u);
                    } catch (Exception e) {
                        err = e.getMessage() == null ? e.toString() : e.getMessage();
                    }
                }
                final String fe = err;
                tg.h.post(new Runnable() {
                    @Override
                    public void run() {
                        subBusy = false;
                        String before = currentLink();
                        int total = 0;
                        for (int k = 0; k < ok.size(); k++) {
                            mgr.store.add(got.get(k), ok.get(k));
                            total += got.get(k).size();
                        }
                        if (ok.isEmpty()) {
                            cb.onDone("Подписка: " + fe, false, false);
                        } else {
                            String now = currentLink();
                            boolean connect = mgr.state == OFF || (now != null && !now.equals(before));
                            if (connect) mgr.startCurrent();
                            cb.onDone("Серверов в подписке: " + total, true, connect);
                        }
                    }
                });
            }
        });
    }

    List<String> readLogLines() {
        List<String> lines = new ArrayList<>();
        File f = new File(tg.app.getFilesDir(), "xray.log");
        try {
            RandomAccessFile raf = new RandomAccessFile(f, "r");
            long len = raf.length();
            long from = Math.max(0, len - 6000);
            raf.seek(from);
            byte[] b = new byte[(int) (len - from)];
            raf.readFully(b);
            raf.close();
            String[] all = new String(b, "UTF-8").split("\n");
            for (int k = all.length - 1; k >= (from > 0 ? 1 : 0) && lines.size() < 60; k--) {
                String l = all[k].trim();
                if (l.isEmpty()) continue;
                if (l.length() > 27 && l.charAt(4) == '/' && l.charAt(10) == ' ') {
                    String time = l.substring(11, 19);
                    String rest = l.substring(l.indexOf(' ', 11) + 1);
                    rest = rest.replace("[Warning] ", "W ").replace("[Error] ", "E ").replace("[Info] ", "I ");
                    l = time + " " + rest;
                }
                wrapLine(l, 28, lines);
            }
        } catch (Exception e) {
            lines.add("Журнал пуст");
        }
        if (lines.isEmpty()) lines.add("Журнал пуст");
        return lines;
    }

    private static void wrapLine(String l, int width, List<String> out) {
        while (l.length() > width) {
            int cut = l.lastIndexOf(' ', width);
            if (cut < width / 2) cut = width;
            out.add(l.substring(0, cut));
            l = "  " + l.substring(cut).trim();
        }
        out.add(l);
    }

    String coreVersion() {
        return tg.app.getString(R.string.core_version);
    }

    boolean isManagedProxy(TdApi.AddedProxy ap) {
        return VpnManager.isXrayProxy(ap);
    }

    static String bytes(long b) { return VpnStore.bytes(b); }
    static String duration(long ms) { return VpnStore.duration(ms); }
}
