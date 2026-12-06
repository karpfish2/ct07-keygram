package io.github.keygram;

import android.content.Context;
import android.content.Intent;

import org.drinkless.tdlib.TdApi;

import java.util.Collections;
import java.util.List;

/**
 * Заглушка встроенного VPN для обычной сборки KeyGram (без libxray.so, libqr.so и XrayService).
 * При XRAY=1 подставляется полная реализация из xray/src/io/github/keygram/Vpn.java.
 */
final class Vpn {
    static final boolean ENABLED = false;
    static final int OFF = 0, CONNECTING = 1, ON = 2;

    interface Listener {
        void onVpnState();
    }

    interface AsyncCb {
        void onDone(String snack, boolean openVpn, boolean autoConnect);
    }

    Vpn(Tg tg) {}

    void addListener(Listener l) {}
    void removeListener(Listener l) {}
    void autoStart() {}
    void stopServiceOnly() {}
    void syncOnTdReady() {}
    void onExternalProxySelected() {}
    void query() {}
    void test() {}
    void startCurrent() {}
    void stopUser() {}

    int state() { return OFF; }
    int port() { return 0; }
    String error() { return null; }
    long since() { return 0; }
    long up() { return 0; }
    long down() { return 0; }
    String delayText() { return null; }
    boolean delayBad() { return false; }

    int serverCount() { return 0; }
    int currentIndex() { return 0; }
    String currentName() { return null; }
    String currentSummary() { return null; }
    int subCount() { return 0; }

    void step(int dir) {}
    boolean select(int i) { return false; }
    String serverName(int i) { return ""; }
    String serverListSummary(int i) { return ""; }
    List<String> serverInfoLines(int i) { return Collections.emptyList(); }
    boolean removeServer(int i) { return false; }

    boolean isVpnLink(String url) { return false; }
    boolean looksLikeVpn(String text) { return false; }
    Intent scanIntent(Context c) { return null; }
    void decodeQrFile(String path, AsyncCb cb) {}
    void importText(String text, AsyncCb cb) {}
    void updateSubs(AsyncCb cb) {}
    List<String> readLogLines() { return Collections.emptyList(); }
    String coreVersion() { return ""; }
    boolean isManagedProxy(TdApi.AddedProxy ap) { return false; }

    static String bytes(long b) { return ""; }
    static String duration(long ms) { return ""; }
}
