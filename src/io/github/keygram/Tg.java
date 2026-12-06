package io.github.keygram;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;

import org.drinkless.tdlib.Client;
import org.drinkless.tdlib.TdApi;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;

/**
 * Ядро клиента: один TDLib-клиент на процесс (модуль TDLib из Telegram X), кеш чатов и пользователей.
 * Все апдейты и ответы переносятся в главный поток — там же живёт весь UI, поэтому блокировок нет.
 */
final class Tg implements Client.ResultHandler {
    static final String TAG = "KeyGram";

    interface Cb {
        void on(TdApi.Object o);
    }

    interface Listener {
        void onUpdate(TdApi.Object u);
    }

    private static Tg inst;

    static synchronized Tg get(Context c) {
        if (inst == null) inst = new Tg(c.getApplicationContext());
        return inst;
    }

    static Tg peek() {
        return inst;
    }

    final Context app;
    final Prefs prefs;
    final Handler h = new Handler(Looper.getMainLooper());
    final HashMap<Long, TdApi.Chat> chats = new HashMap<>();
    final HashMap<Long, TdApi.User> users = new HashMap<>();
    final HashMap<Long, TdApi.Supergroup> supergroups = new HashMap<>();
    final Notifier notifier;
    final Vpn vpn;
    TdApi.AuthorizationState auth;
    TdApi.ConnectionState conn;
    long myId;
    String version = "";
    boolean mainComplete, archiveComplete; // loadChats ответил 404 — все чаты списка уже известны
    boolean online;
    boolean paramsSent;

    private Client client;
    private boolean closing;
    private final ArrayList<Listener> listeners = new ArrayList<>();
    private List<TdApi.Chat> mainList, archiveList;

    private Tg(Context c) {
        app = c;
        prefs = new Prefs(c);
        System.loadLibrary("c++_shared");
        System.loadLibrary("cryptox");
        System.loadLibrary("sslx");
        System.loadLibrary("tdjni");
        try {
            Client.execute(new TdApi.SetLogVerbosityLevel(1));
            TdApi.Object v = Client.execute(new TdApi.GetOption("version"));
            if (v instanceof TdApi.OptionValueString) version = ((TdApi.OptionValueString) v).value;
        } catch (Exception e) {
            Log.e(TAG, "tdlib", e);
        }
        notifier = new Notifier(c, this);
        vpn = new Vpn(this);
        vpn.autoStart();
        client = Client.create(this, null, null);
        c.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent i) {
                updateNetwork();
            }
        }, new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION));
    }

    // ---------------- запросы ----------------

    void send(TdApi.Function<?> f, final Cb cb) {
        if (client == null) {
            if (cb != null) {
                final TdApi.Error e = new TdApi.Error(500, "Клиент закрыт");
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        cb.on(e);
                    }
                });
            }
            return;
        }
        client.send(f, cb == null ? null : new Client.ResultHandler() {
            @Override
            public void onResult(final TdApi.Object o) {
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        cb.on(o);
                    }
                });
            }
        });
    }

    void send(TdApi.Function<?> f) {
        send(f, null);
    }

    static String error(TdApi.Object o) {
        if (!(o instanceof TdApi.Error)) return null;
        TdApi.Error e = (TdApi.Error) o;
        String m = e.message == null ? "" : e.message;
        switch (m) {
            case "PHONE_NUMBER_INVALID": return "Неверный номер";
            case "PHONE_CODE_INVALID": return "Неверный код";
            case "PHONE_CODE_EXPIRED": return "Код устарел";
            case "PASSWORD_HASH_INVALID": return "Неверный пароль";
            case "PHONE_NUMBER_BANNED": return "Номер заблокирован в Telegram";
            case "PHONE_NUMBER_FLOOD":
            case "Too Many Requests: retry later": return "Слишком много попыток, подождите";
            case "API_ID_INVALID":
            case "API_ID_PUBLISHED_FLOOD": return "Ключи api_id не приняты";
            case "CHAT_WRITE_FORBIDDEN": return "Писать в этот чат нельзя";
            case "MESSAGE_DELETE_FORBIDDEN": return "Удалить нельзя";
        }
        if (m.startsWith("FLOOD_WAIT_") || m.startsWith("Too Many Requests")) return "Слишком часто, подождите";
        return m.isEmpty() ? "Ошибка " + e.code : m;
    }

    void addListener(Listener l) {
        if (!listeners.contains(l)) listeners.add(l);
    }

    void removeListener(Listener l) {
        listeners.remove(l);
    }

    boolean ready() {
        return auth instanceof TdApi.AuthorizationStateReady;
    }

    /** Закрыть TDLib и завершить процесс (когда приложение закрыто и уведомления не нужны). */
    void shutdown() {
        if (closing) return;
        closing = true;
        vpn.stopServiceOnly();
        if (client == null) { Process.killProcess(Process.myPid()); return; }
        send(new TdApi.Close());
        h.postDelayed(new Runnable() { // если TDLib не ответит
            @Override
            public void run() {
                Process.killProcess(Process.myPid());
            }
        }, 8000);
    }

    void setOnline(boolean on) {
        online = on;
        if (ready()) send(new TdApi.SetOption("online", new TdApi.OptionValueBoolean(on)));
    }

    void applyNotifyOptions() {
        if (!ready()) return;
        send(new TdApi.SetOption("notification_group_count_max", new TdApi.OptionValueInteger(prefs.notify ? 10 : 0)));
        send(new TdApi.SetOption("notification_group_size_max", new TdApi.OptionValueInteger(6)));
    }

    // ---------------- апдейты ----------------

    @Override
    public void onResult(final TdApi.Object o) {
        h.post(new Runnable() {
            @Override
            public void run() {
                handle(o);
            }
        });
    }

    private void handle(TdApi.Object o) {
        TdApi.Chat c;
        switch (o.getConstructor()) {
            case TdApi.UpdateAuthorizationState.CONSTRUCTOR:
                onAuth(((TdApi.UpdateAuthorizationState) o).authorizationState);
                break;
            case TdApi.UpdateNewChat.CONSTRUCTOR: {
                TdApi.Chat ch = ((TdApi.UpdateNewChat) o).chat;
                chats.put(ch.id, ch);
                listDirty();
                break;
            }
            case TdApi.UpdateChatTitle.CONSTRUCTOR: {
                TdApi.UpdateChatTitle u = (TdApi.UpdateChatTitle) o;
                if ((c = chats.get(u.chatId)) != null) c.title = u.title;
                break;
            }
            case TdApi.UpdateChatPhoto.CONSTRUCTOR: {
                TdApi.UpdateChatPhoto u = (TdApi.UpdateChatPhoto) o;
                if ((c = chats.get(u.chatId)) != null) c.photo = u.photo;
                break;
            }
            case TdApi.UpdateChatLastMessage.CONSTRUCTOR: {
                TdApi.UpdateChatLastMessage u = (TdApi.UpdateChatLastMessage) o;
                if ((c = chats.get(u.chatId)) != null) {
                    c.lastMessage = u.lastMessage;
                    if (u.positions != null) for (TdApi.ChatPosition p : u.positions) setPosition(c, p);
                    listDirty();
                }
                break;
            }
            case TdApi.UpdateChatPosition.CONSTRUCTOR: {
                TdApi.UpdateChatPosition u = (TdApi.UpdateChatPosition) o;
                if ((c = chats.get(u.chatId)) != null) { setPosition(c, u.position); listDirty(); }
                break;
            }
            case TdApi.UpdateChatDraftMessage.CONSTRUCTOR: {
                TdApi.UpdateChatDraftMessage u = (TdApi.UpdateChatDraftMessage) o;
                if ((c = chats.get(u.chatId)) != null) {
                    c.draftMessage = u.draftMessage;
                    if (u.positions != null) for (TdApi.ChatPosition p : u.positions) setPosition(c, p);
                    listDirty();
                }
                break;
            }
            case TdApi.UpdateChatReadInbox.CONSTRUCTOR: {
                TdApi.UpdateChatReadInbox u = (TdApi.UpdateChatReadInbox) o;
                if ((c = chats.get(u.chatId)) != null) { c.lastReadInboxMessageId = u.lastReadInboxMessageId; c.unreadCount = u.unreadCount; }
                break;
            }
            case TdApi.UpdateChatReadOutbox.CONSTRUCTOR: {
                TdApi.UpdateChatReadOutbox u = (TdApi.UpdateChatReadOutbox) o;
                if ((c = chats.get(u.chatId)) != null) c.lastReadOutboxMessageId = u.lastReadOutboxMessageId;
                break;
            }
            case TdApi.UpdateChatUnreadMentionCount.CONSTRUCTOR: {
                TdApi.UpdateChatUnreadMentionCount u = (TdApi.UpdateChatUnreadMentionCount) o;
                if ((c = chats.get(u.chatId)) != null) c.unreadMentionCount = u.unreadMentionCount;
                break;
            }
            case TdApi.UpdateChatIsMarkedAsUnread.CONSTRUCTOR: {
                TdApi.UpdateChatIsMarkedAsUnread u = (TdApi.UpdateChatIsMarkedAsUnread) o;
                if ((c = chats.get(u.chatId)) != null) c.isMarkedAsUnread = u.isMarkedAsUnread;
                break;
            }
            case TdApi.UpdateChatNotificationSettings.CONSTRUCTOR: {
                TdApi.UpdateChatNotificationSettings u = (TdApi.UpdateChatNotificationSettings) o;
                if ((c = chats.get(u.chatId)) != null) c.notificationSettings = u.notificationSettings;
                break;
            }
            case TdApi.UpdateUser.CONSTRUCTOR: {
                TdApi.User u = ((TdApi.UpdateUser) o).user;
                users.put(u.id, u);
                break;
            }
            case TdApi.UpdateSupergroup.CONSTRUCTOR: {
                TdApi.Supergroup s = ((TdApi.UpdateSupergroup) o).supergroup;
                supergroups.put(s.id, s);
                break;
            }
            case TdApi.UpdateUserStatus.CONSTRUCTOR: {
                TdApi.UpdateUserStatus u = (TdApi.UpdateUserStatus) o;
                TdApi.User us = users.get(u.userId);
                if (us != null) us.status = u.status;
                break;
            }
            case TdApi.UpdateConnectionState.CONSTRUCTOR:
                conn = ((TdApi.UpdateConnectionState) o).state;
                break;
            case TdApi.UpdateOption.CONSTRUCTOR: {
                TdApi.UpdateOption u = (TdApi.UpdateOption) o;
                if ("my_id".equals(u.name) && u.value instanceof TdApi.OptionValueInteger) myId = ((TdApi.OptionValueInteger) u.value).value;
                break;
            }
            case TdApi.UpdateNotificationGroup.CONSTRUCTOR:
            case TdApi.UpdateActiveNotifications.CONSTRUCTOR:
                notifier.onUpdate(o);
                break;
        }
        for (Listener l : new ArrayList<>(listeners)) l.onUpdate(o);
    }

    private void onAuth(TdApi.AuthorizationState s) {
        auth = s;
        switch (s.getConstructor()) {
            case TdApi.AuthorizationStateWaitTdlibParameters.CONSTRUCTOR:
                sendParameters();
                break;
            case TdApi.AuthorizationStateReady.CONSTRUCTOR:
                send(new TdApi.SetOption("use_storage_optimizer", new TdApi.OptionValueBoolean(true)));
                send(new TdApi.SetOption("online", new TdApi.OptionValueBoolean(online)));
                applyNotifyOptions();
                updateNetwork();
                break;
            case TdApi.AuthorizationStateClosed.CONSTRUCTOR:
                client = null;
                paramsSent = false;
                if (closing) { Process.killProcess(Process.myPid()); return; }
                // выход из аккаунта (или сбой): новый клиент с чистым состоянием
                chats.clear();
                users.clear();
                supergroups.clear();
                listDirty();
                mainComplete = archiveComplete = false;
                notifier.clearAll();
                client = Client.create(this, null, null);
                break;
        }
    }

    private void sendParameters() {
        TdApi.SetTdlibParameters p = new TdApi.SetTdlibParameters();
        boolean test = testDc();
        p.useTestDc = test;
        p.databaseDirectory = new File(app.getFilesDir(), test ? "td_test" : "td").getAbsolutePath();
        p.filesDirectory = new File(app.getFilesDir(), test ? "td_test_files" : "td_files").getAbsolutePath();
        if (!test) { // остатки проверочной сборки с тестовым сервером
            deleteTree(new File(app.getFilesDir(), "td_test"));
            deleteTree(new File(app.getFilesDir(), "td_test_files"));
        }
        p.databaseEncryptionKey = new byte[0];
        p.useFileDatabase = true;
        p.useChatInfoDatabase = true;
        p.useMessageDatabase = true;
        p.useSecretChats = false;
        p.apiId = Integer.parseInt(app.getString(R.string.api_id));
        p.apiHash = app.getString(R.string.api_hash);
        p.systemLanguageCode = "ru";
        p.deviceModel = "Ctyon CT07";
        p.systemVersion = "Android " + android.os.Build.VERSION.RELEASE;
        p.applicationVersion = "KeyGram " + appVersion();
        send(p, new Cb() {
            @Override
            public void on(TdApi.Object o) {
                if (o instanceof TdApi.Error) Log.e(TAG, "params: " + o);
                else {
                    paramsSent = true;
                    vpn.syncOnTdReady();
                }
            }
        });
        updateNetwork();
    }

    String appVersion() {
        try {
            return app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "1.0";
        }
    }

    boolean testKeys() {
        return "94575".equals(app.getString(R.string.api_id));
    }

    /** Проверочная сборка (TEST_DC=1 ./build.sh): тестовый сервер Telegram, номера 99966XYYYY, код — цифра X пять раз. */
    boolean testDc() {
        return "1".equals(app.getString(R.string.test_dc));
    }

    private static void deleteTree(File f) {
        if (!f.exists()) return;
        File[] l = f.listFiles();
        if (l != null) for (File c : l) deleteTree(c);
        f.delete();
    }

    private void updateNetwork() {
        if (client == null) return;
        NetworkInfo ni = ((ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE)).getActiveNetworkInfo();
        TdApi.NetworkType t;
        if (ni == null || !ni.isConnected()) t = new TdApi.NetworkTypeNone();
        else if (ni.getType() == ConnectivityManager.TYPE_WIFI) t = new TdApi.NetworkTypeWiFi();
        else if (ni.getType() == ConnectivityManager.TYPE_MOBILE) t = new TdApi.NetworkTypeMobile();
        else t = new TdApi.NetworkTypeOther();
        send(new TdApi.SetNetworkType(t));
    }

    // ---------------- списки чатов ----------------

    private static boolean sameList(TdApi.ChatList a, TdApi.ChatList b) {
        if (a == null || b == null || a.getConstructor() != b.getConstructor()) return false;
        if (a instanceof TdApi.ChatListFolder) return ((TdApi.ChatListFolder) a).chatFolderId == ((TdApi.ChatListFolder) b).chatFolderId;
        return true;
    }

    private static void setPosition(TdApi.Chat c, TdApi.ChatPosition p) {
        ArrayList<TdApi.ChatPosition> l = new ArrayList<>();
        if (c.positions != null) for (TdApi.ChatPosition cp : c.positions) if (!sameList(cp.list, p.list)) l.add(cp);
        if (p.order != 0) l.add(p);
        c.positions = l.toArray(new TdApi.ChatPosition[0]);
    }

    static TdApi.ChatPosition position(TdApi.Chat c, boolean archive) {
        if (c.positions == null) return null;
        for (TdApi.ChatPosition p : c.positions) {
            if (archive ? p.list instanceof TdApi.ChatListArchive : p.list instanceof TdApi.ChatListMain) return p;
        }
        return null;
    }

    private void listDirty() {
        mainList = null;
        archiveList = null;
    }

    /** Чаты списка по порядку TDLib (закреплённые сверху). */
    List<TdApi.Chat> list(final boolean archive) {
        List<TdApi.Chat> cached = archive ? archiveList : mainList;
        if (cached != null) return cached;
        ArrayList<TdApi.Chat> out = new ArrayList<>();
        for (TdApi.Chat c : chats.values()) if (position(c, archive) != null) out.add(c);
        Collections.sort(out, new Comparator<TdApi.Chat>() {
            @Override
            public int compare(TdApi.Chat a, TdApi.Chat b) {
                long oa = position(a, archive).order, ob = position(b, archive).order;
                if (oa != ob) return oa > ob ? -1 : 1;
                return a.id == b.id ? 0 : a.id > b.id ? -1 : 1;
            }
        });
        if (archive) archiveList = out;
        else mainList = out;
        return out;
    }

    private boolean loadingMain, loadingArchive;

    /** Подгрузить ещё чатов в список (ответ придёт апдейтами UpdateNewChat/UpdateChatPosition). */
    void loadMore(final boolean archive) {
        if (!ready() || (archive ? archiveComplete || loadingArchive : mainComplete || loadingMain)) return;
        if (archive) loadingArchive = true;
        else loadingMain = true;
        TdApi.ChatList l = archive ? new TdApi.ChatListArchive() : new TdApi.ChatListMain();
        send(new TdApi.LoadChats(l, 40), new Cb() {
            @Override
            public void on(TdApi.Object o) {
                if (archive) loadingArchive = false;
                else loadingMain = false;
                if (o instanceof TdApi.Error && ((TdApi.Error) o).code == 404) {
                    if (archive) archiveComplete = true;
                    else mainComplete = true;
                }
                for (Listener ls : new ArrayList<>(listeners)) ls.onUpdate(o instanceof TdApi.Ok ? o : new TdApi.Ok());
            }
        });
    }

    // ---------------- имена ----------------

    String userName(long id) {
        TdApi.User u = users.get(id);
        if (u == null) return "…";
        if (u.type instanceof TdApi.UserTypeDeleted) return "Удалённый аккаунт";
        String n = (u.firstName + " " + u.lastName).trim();
        return n.isEmpty() ? "…" : n;
    }

    String senderName(TdApi.MessageSender s) {
        if (s instanceof TdApi.MessageSenderUser) {
            long id = ((TdApi.MessageSenderUser) s).userId;
            return id == myId ? "Вы" : userName(id);
        }
        if (s instanceof TdApi.MessageSenderChat) {
            TdApi.Chat c = chats.get(((TdApi.MessageSenderChat) s).chatId);
            return c == null ? "…" : c.title;
        }
        return "…";
    }

    String chatTitle(long chatId) {
        TdApi.Chat c = chats.get(chatId);
        if (c == null) return "…";
        if (isSaved(c)) return "Избранное";
        return c.title == null || c.title.isEmpty() ? "Удалённый аккаунт" : c.title;
    }

    boolean isSaved(TdApi.Chat c) {
        return c.type instanceof TdApi.ChatTypePrivate && ((TdApi.ChatTypePrivate) c.type).userId == myId && myId != 0;
    }

    static boolean isGroup(TdApi.Chat c) {
        if (c == null) return false;
        return c.type instanceof TdApi.ChatTypeBasicGroup
                || (c.type instanceof TdApi.ChatTypeSupergroup && !((TdApi.ChatTypeSupergroup) c.type).isChannel);
    }

    static boolean isChannel(TdApi.Chat c) {
        return c != null && c.type instanceof TdApi.ChatTypeSupergroup && ((TdApi.ChatTypeSupergroup) c.type).isChannel;
    }

    /** Можно ли писать: в канал — только создателю и админам, в группе — по правам участников. */
    boolean canWrite(TdApi.Chat c) {
        if (c.type instanceof TdApi.ChatTypeSupergroup) {
            TdApi.Supergroup s = supergroups.get(((TdApi.ChatTypeSupergroup) c.type).supergroupId);
            boolean admin = s != null && (s.status instanceof TdApi.ChatMemberStatusCreator
                    || s.status instanceof TdApi.ChatMemberStatusAdministrator);
            if (((TdApi.ChatTypeSupergroup) c.type).isChannel) return admin;
            if (s != null && (s.status instanceof TdApi.ChatMemberStatusLeft || s.status instanceof TdApi.ChatMemberStatusBanned)) return false;
            return admin || c.permissions == null || c.permissions.canSendBasicMessages;
        }
        if (c.type instanceof TdApi.ChatTypeBasicGroup) return c.permissions == null || c.permissions.canSendBasicMessages;
        return true;
    }

    boolean muted(TdApi.Chat c) {
        TdApi.ChatNotificationSettings s = c.notificationSettings;
        if (s == null) return false;
        if (!s.useDefaultMuteFor) return s.muteFor > 0;
        return false;
    }

    /** Подзаголовок чата: «в сети», «был(а) недавно», «N участников»… */
    String status(TdApi.Chat c) {
        if (c.type instanceof TdApi.ChatTypePrivate) {
            if (isSaved(c)) return "";
            TdApi.User u = users.get(((TdApi.ChatTypePrivate) c.type).userId);
            if (u == null) return "";
            if (u.type instanceof TdApi.UserTypeBot) return "бот";
            TdApi.UserStatus s = u.status;
            if (s instanceof TdApi.UserStatusOnline) return "в сети";
            if (s instanceof TdApi.UserStatusOffline) {
                long t = ((TdApi.UserStatusOffline) s).wasOnline * 1000L;
                return "был(а) " + (Fmt.sameDay(t, System.currentTimeMillis()) ? "в " + Fmt.hm(t) : Fmt.when(t));
            }
            if (s instanceof TdApi.UserStatusRecently) return "был(а) недавно";
            if (s instanceof TdApi.UserStatusLastWeek) return "был(а) на этой неделе";
            if (s instanceof TdApi.UserStatusLastMonth) return "был(а) в этом месяце";
            return "";
        }
        if (isChannel(c)) return "канал";
        if (isGroup(c)) return "группа";
        return "";
    }

    String connText() {
        if (conn == null) return null;
        switch (conn.getConstructor()) {
            case TdApi.ConnectionStateWaitingForNetwork.CONSTRUCTOR: return "Ожидание сети…";
            case TdApi.ConnectionStateConnectingToProxy.CONSTRUCTOR: return "Подключение к прокси…";
            case TdApi.ConnectionStateConnecting.CONSTRUCTOR: return "Соединение…";
            case TdApi.ConnectionStateUpdating.CONSTRUCTOR: return "Обновление…";
            default: return null;
        }
    }
}
