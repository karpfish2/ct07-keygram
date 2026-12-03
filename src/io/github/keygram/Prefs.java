package io.github.keygram;

import android.content.Context;
import android.content.SharedPreferences;

/** Настройки приложения (сами данные Telegram хранит TDLib в своей базе). */
final class Prefs {
    static final float[] FONT = {0.88f, 1f, 1.12f, 1.25f};

    int seed, font = 1;
    boolean dark, notify = true, sound = true, vibrate = true;
    private final SharedPreferences sp;

    Prefs(Context c) {
        sp = c.getSharedPreferences("keygram", Context.MODE_PRIVATE);
        seed = sp.getInt("seed", ThemeColors.defaultSeed(c, 0));
        if (seed < 0 || seed >= ThemeColors.SEEDS.length) seed = 0;
        font = sp.getInt("font", 1);
        if (font < 0 || font >= FONT.length) font = 1;
        dark = sp.getBoolean("dark", false);
        notify = sp.getBoolean("notify", true);
        sound = sp.getBoolean("sound", true);
        vibrate = sp.getBoolean("vibrate", true);
    }

    void save() {
        sp.edit().putInt("seed", seed).putInt("font", font).putBoolean("dark", dark).putBoolean("notify", notify)
                .putBoolean("sound", sound).putBoolean("vibrate", vibrate).apply();
    }

    ThemeColors theme() {
        return ThemeColors.from(ThemeColors.SEEDS[seed], dark);
    }
}
