package io.github.keygram;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

import org.drinkless.tdlib.TdApi;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;

/**
 * Уведомления по API уведомлений TDLib (updateNotificationGroup): TDLib сам учитывает mute и убирает
 * прочитанное на других устройствах. Одна группа = один чат = одно уведомление Android.
 */
final class Notifier {
    static final int ID_SERVICE = 1;
    static final String EXTRA_CHAT = "chat_id";
    private static final int BASE = 1000;

    private final Context c;
    private final Tg tg;
    private final NotificationManager nm;
    private final HashMap<Integer, Group> groups = new HashMap<>();

    private static final class Group {
        long chatId;
        int total;
        final ArrayList<TdApi.Notification> list = new ArrayList<>();
    }

    Notifier(Context c, Tg tg) {
        this.c = c;
        this.tg = tg;
        nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
    }

    void onUpdate(TdApi.Object o) {
        if (o instanceof TdApi.UpdateActiveNotifications) {
            clearAll();
            for (TdApi.NotificationGroup ng : ((TdApi.UpdateActiveNotifications) o).groups) {
                Group g = new Group();
                g.chatId = ng.chatId;
                g.total = ng.totalCount;
                for (TdApi.Notification n : ng.notifications) g.list.add(n);
                groups.put(ng.id, g);
                show(ng.id, g, false);
            }
            return;
        }
        TdApi.UpdateNotificationGroup u = (TdApi.UpdateNotificationGroup) o;
        Group g = groups.get(u.notificationGroupId);
        if (g == null) groups.put(u.notificationGroupId, g = new Group());
        g.chatId = u.chatId;
        g.total = u.totalCount;
        if (u.removedNotificationIds != null) {
            for (int id : u.removedNotificationIds) {
                for (Iterator<TdApi.Notification> it = g.list.iterator(); it.hasNext(); ) if (it.next().id == id) it.remove();
            }
        }
        boolean alert = false;
        if (u.addedNotifications != null) {
            for (TdApi.Notification n : u.addedNotifications) {
                g.list.add(n);
                if (!n.isSilent) alert = true;
            }
        }
        while (g.list.size() > 6) g.list.remove(0);
        if (g.list.isEmpty() || g.total == 0) {
            groups.remove(u.notificationGroupId);
            nm.cancel(BASE + u.notificationGroupId);
            return;
        }
        if (MainActivity.visibleChat == g.chatId) alert = false; // чат и так на экране
        show(u.notificationGroupId, g, alert);
    }

    void clearAll() {
        for (Integer id : groups.keySet()) nm.cancel(BASE + id);
        groups.clear();
    }

    private void show(int groupId, Group g, boolean alert) {
        if (!tg.prefs.notify) return;
        TdApi.Chat chat = tg.chats.get(g.chatId);
        String title = tg.chatTitle(g.chatId);
        boolean group = chat != null && (Tg.isGroup(chat));
        Notification.InboxStyle style = new Notification.InboxStyle();
        String last = "";
        for (TdApi.Notification n : g.list) {
            String line;
            if (n.type instanceof TdApi.NotificationTypeNewMessage) {
                TdApi.NotificationTypeNewMessage nt = (TdApi.NotificationTypeNewMessage) n.type;
                line = nt.showPreview ? Content.preview(tg, nt.message) : "Новое сообщение";
                if (group && Content.service(tg, nt.message) == null) line = tg.senderName(nt.message.senderId) + ": " + line;
            } else {
                line = "Новое уведомление";
            }
            style.addLine(line);
            last = line;
        }
        if (g.total > 1) style.setSummaryText(g.total + " " + plural(g.total, "сообщение", "сообщения", "сообщений"));
        Intent i = new Intent(c, MainActivity.class).putExtra(EXTRA_CHAT, g.chatId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, groupId, i, PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(c)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(last)
                .setStyle(style)
                .setNumber(g.total)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setColor(ThemeColors.SEEDS[tg.prefs.seed])
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setShowWhen(true);
        if (!g.list.isEmpty()) b.setWhen(g.list.get(g.list.size() - 1).date * 1000L);
        if (alert) {
            int def = Notification.DEFAULT_LIGHTS;
            if (tg.prefs.sound) def |= Notification.DEFAULT_SOUND;
            if (tg.prefs.vibrate) def |= Notification.DEFAULT_VIBRATE;
            b.setDefaults(def).setPriority(Notification.PRIORITY_HIGH);
        } else {
            b.setPriority(Notification.PRIORITY_DEFAULT);
        }
        nm.notify(BASE + groupId, b.build());
    }

    /** Постоянное тихое уведомление фонового сервиса. */
    static Notification service(Context c) {
        PendingIntent pi = PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class), 0);
        return new Notification.Builder(c)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("KeyGram")
                .setContentText("Получает сообщения")
                .setPriority(Notification.PRIORITY_MIN)
                .setOngoing(true)
                .setShowWhen(false)
                .setContentIntent(pi)
                .build();
    }

    static String plural(int n, String one, String few, String many) {
        int m10 = n % 10, m100 = n % 100;
        if (m10 == 1 && m100 != 11) return one;
        if (m10 >= 2 && m10 <= 4 && (m100 < 12 || m100 > 14)) return few;
        return many;
    }
}
