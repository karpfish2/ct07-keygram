package io.github.keygram;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * После обновления (прошивка дописывает пакет в «режим мыши» — вычёркиваем себя) и после загрузки:
 * запустить фоновый сервис, если уведомления включены.
 */
public final class UpdateReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        MouseMode.removeSelf(c);
        if (new Prefs(c).notify) c.startService(new Intent(c, TgService.class));
    }
}
