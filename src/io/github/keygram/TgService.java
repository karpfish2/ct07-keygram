package io.github.keygram;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;

/**
 * Фоновый сервис: держит процесс с TDLib на связи, чтобы приходили уведомления (Google-пушей на CT07 нет).
 * Работает, пока в настройках включены уведомления; стартует и после перезагрузки.
 */
public final class TgService extends Service {
    static void sync(Context c) {
        Intent i = new Intent(c, TgService.class);
        if (Tg.get(c).prefs.notify) c.startService(i);
        else c.stopService(i);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Tg.get(this);
        startForeground(Notifier.ID_SERVICE, Notifier.service(this));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!Tg.get(this).prefs.notify) {
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
