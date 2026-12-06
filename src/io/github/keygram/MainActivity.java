package io.github.keygram;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Bitmap;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.MimeTypeMap;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.drinkless.tdlib.TdApi;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;

/**
 * KeyGram — клиент Telegram для кнопочного CT07 (ядро TDLib из Telegram X).
 * Чаты: ↑/↓, * # страница, OK открыть, цифры — поиск T9, долгое OK — действия, левая софт — меню.
 * Чат: ↑/↓ по сообщениям, OK на сообщении — действия, на поле ответа (или зелёная) — набор, * # — к началу/концу.
 */
public final class MainActivity extends Activity implements Tg.Listener, Images.Sink, Vpn.Listener {
    private static final int SHEET_MENU = 1, SHEET_CHAT = 2, SHEET_CHATMENU = 3, SHEET_MSG = 4, SHEET_CONFIRM = 5,
            SHEET_LINKS = 6, SHEET_PICK = 7, SHEET_CONTACTS = 8, SHEET_PROXY = 9, SHEET_PROXY_ITEM = 10,
            SHEET_INFO = 11, SHEET_DELETE = 12, SHEET_VPN_SERVERS = 13, SHEET_VPN_CTX = 14;
    private static final int M_ARCHIVE = 0, M_CONTACTS = 1, M_NOTIFY = 2, M_SOUND = 3, M_VIBRATE = 4, M_PROXY = 5,
            M_COLOR = 6, M_THEME = 7, M_FONT = 8, M_ABOUT = 9, M_LOGOUT = 10, M_EXIT = 11, M_QR = 12, M_PHONE = 13, M_SAVED = 14,
            M_VPN = 15, M_VPN_TOGGLE = 16, M_VPN_SCAN = 17, M_VPN_SERVERS = 18, M_VPN_UPDATE = 19, M_VPN_TEST = 20,
            M_VPN_LOG = 21, M_VPN_NEXT = 22, M_VPN_PASTE = 23;
    private static final int A_OPEN = 20, A_READ = 21, A_UNREAD = 22, A_MUTE = 23, A_WRITE = 24, A_TOP = 25,
            A_BOTTOM = 26, A_REPLY = 27, A_COPY = 28, A_PHOTO = 29, A_LINK = 30, A_FORWARD = 31, A_DELETE = 32,
            A_SAVE = 33, A_RETRY = 34, A_YES = 35, A_NO = 36, A_DEL_ALL = 37, A_DEL_ME = 38, A_ENABLE = 39,
            A_REMOVE = 40, A_NOPROXY = 41, A_PASTE = 42, A_TYPE = 43, A_SEND_PHOTO = 44, A_SEND_NOTE = 45, A_PLAY = 46,
            A_VPN_USE = 47, A_VPN_INFO = 48, A_VPN_DEL = 49;
    private static final int REQ_PICK = 10, REQ_NOTE = 11, REQ_SCAN = 12;
    private static final int PICK_FORWARD = 1, PICK_SHARE = 2;
    private static final int IN_MSG = 0, IN_PASSWORD = 1, IN_NAME = 2, IN_EMAIL = 3, IN_PROXY = 4, IN_CAPTION = 5;
    private static final int CONFIRM_LOGOUT = 1, CONFIRM_PROXY = 2, CONFIRM_VPN_DEL = 3;

    /** Чат на экране: его сообщения не дают звука уведомления. */
    static volatile long visibleChat;

    private Tg tg;
    private Prefs prefs;
    private Vpn vpn;
    private MainView view;
    private Images img;
    private FrameLayout root;
    private final Handler h = new Handler();
    private boolean resumed;

    // встроенный VPN
    private boolean vpnDismissed;
    private int vpnReturnScreen = MainView.LIST, vpnCtxIndex = -1;

    private final Runnable vpnTick = new Runnable() {
        @Override
        public void run() {
            if (resumed && view.screen == MainView.VPN && vpn.state() == Vpn.ON) {
                vpn.query();
                view.invalidate();
            }
            if (resumed) h.postDelayed(this, 1000);
        }
    };

    private final Runnable vpnRestart = new Runnable() {
        @Override
        public void run() {
            if (vpn.state() != Vpn.OFF) vpn.startCurrent();
        }
    };

    private final Vpn.AsyncCb vpnAsyncCb = new Vpn.AsyncCb() {
        @Override
        public void onDone(String snack, boolean open, boolean autoConnect) {
            if (open && view.screen != MainView.VPN) openVpn(!tg.ready() && !vpnDismissed);
            if (snack != null) view.showSnack(snack);
            syncVpnView();
            view.invalidate();
        }
    };

    // вход
    private boolean editingPhone, loginBusy;
    private String lastPhone = "";

    // список
    private final HashMap<Long, String[]> t9cache = new HashMap<>();

    // чат
    private long chatId;
    private final ArrayList<TdApi.Message> msgs = new ArrayList<>();
    private boolean loadingHist, histEnd, firstLoad;
    private int histGen;
    private long replyTo;
    private int prevScreen = MainView.CHAT;

    // ввод
    private EditText edit;
    private int inputMode, inputDown = -1;
    private boolean inputCancel;

    // клавиши
    private int downCode = -1;
    private boolean okDown, backLong;

    // панели и отложенное
    private TdApi.Chat sheetChat;
    private TdApi.Message sheetMsg;
    private List<String> sheetLinks = Collections.emptyList();
    private int confirmAction, pickMode, sheetProxyId;
    private TdApi.Proxy pendingProxy;
    private String shareText;
    private long pendingChat;
    private String pendingLink;
    private Photos.Prepared sendPhoto; // фото на экране подтверждения
    private long sendChat;
    private TdApi.AddedProxy[] proxies = new TdApi.AddedProxy[0];

    private boolean refreshPosted;
    private final Runnable refreshRun = new Runnable() {
        @Override
        public void run() {
            refreshPosted = false;
            if (view.screen == MainView.LIST) applyList();
            else if (view.screen == MainView.CHAT) updateChatHeader();
            view.invalidate();
        }
    };

    private final ContentObserver mouseObserver = new ContentObserver(new Handler()) {
        @Override
        public void onChange(boolean self) {
            MouseMode.removeSelf(MainActivity.this);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        MouseMode.removeSelf(this);
        super.onCreate(b);
        tg = Tg.get(this);
        prefs = tg.prefs;
        vpn = tg.vpn;
        view = new MainView(this, tg);
        view.setFocusable(false); // все клавиши приходят в onKeyDown активити
        view.setFontScale(Prefs.FONT[prefs.font]);
        img = new Images(tg, this);
        view.img = img;
        root = new FrameLayout(this);
        root.setFocusable(true);
        root.setFocusableInTouchMode(true);
        root.addView(view);
        setContentView(root);
        applyTheme();
        tg.addListener(this);
        vpn.addListener(this);
        syncVpnView();
        updateLogin();
        if (tg.ready()) {
            vpnDismissed = true;
            showList(false);
            TgService.sync(this);
        } else if (Vpn.ENABLED && tg.auth instanceof TdApi.AuthorizationStateWaitPhoneNumber && !vpnDismissed) {
            openVpn(true);
        }
        handleIntent(getIntent());
        new Thread(new Runnable() {
            @Override
            public void run() {
                Photos.cleanup(MainActivity.this);
            }
        }).start();
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacks(vpnTick);
        h.removeCallbacks(vpnRestart);
        tg.removeListener(this);
        vpn.removeListener(this);
        img.close();
        if (isFinishing() && !(prefs.notify && tg.ready())) tg.shutdown();
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        handleIntent(i);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        MouseMode.removeSelf(this);
        getContentResolver().registerContentObserver(MouseMode.URI, false, mouseObserver);
        tg.setOnline(true);
        if (Vpn.ENABLED) {
            vpn.query();
            syncVpnView();
            h.removeCallbacks(vpnTick);
            h.post(vpnTick);
        }
        if (view.screen == MainView.CHAT || view.screen == MainView.PHOTO) {
            tg.send(new TdApi.OpenChat(chatId));
            visibleChat = chatId;
            markViewed();
        }
        view.invalidate();
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        h.removeCallbacks(vpnTick);
        getContentResolver().unregisterContentObserver(mouseObserver);
        if (edit != null && inputMode == IN_MSG) saveDraft(edit.getText().toString());
        if (chatId != 0 && (view.screen == MainView.CHAT || view.screen == MainView.PHOTO)) tg.send(new TdApi.CloseChat(chatId));
        visibleChat = 0;
        tg.setOnline(false);
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        img.trim();
    }

    @Override
    public void onImage() {
        view.invalidate();
    }

    @Override
    public void onVpnState() {
        syncVpnView();
        view.invalidate();
    }

    private void refresh() {
        if (!refreshPosted) {
            refreshPosted = true;
            h.postDelayed(refreshRun, 150);
        }
    }

    private void applyTheme() {
        ThemeColors t = prefs.theme();
        view.t = t;
        Window w = getWindow();
        w.setStatusBarColor(t.surface);
        w.setNavigationBarColor(t.surface);
        w.getDecorView().setSystemUiVisibility(prefs.dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        if (edit != null) styleEdit(edit);
        view.relayout();
    }

    // ---------------- интенты ----------------

    private void handleIntent(Intent i) {
        if (i == null) return;
        final String file = i.getStringExtra("file");
        final String text = i.getStringExtra("text");
        long cid = i.getLongExtra(Notifier.EXTRA_CHAT, 0);
        Uri data = i.getData();
        if (Vpn.ENABLED && text != null) {
            vpn.importText(text, vpnAsyncCb);
        } else if (Vpn.ENABLED && file != null) {
            vpn.decodeQrFile(file, vpnAsyncCb);
        } else if (cid != 0) {
            if (tg.ready()) openChat(cid);
            else pendingChat = cid;
        } else if (Intent.ACTION_VIEW.equals(i.getAction()) && data != null) {
            String url = data.toString();
            if (Vpn.ENABLED && vpn.isVpnLink(url)) {
                vpn.importText(url, vpnAsyncCb);
            } else {
                pendingLink = url;
                processPendingLink();
            }
        } else if (Intent.ACTION_SEND.equals(i.getAction()) && i.getStringExtra(Intent.EXTRA_TEXT) != null) {
            String extra = i.getStringExtra(Intent.EXTRA_TEXT);
            if (Vpn.ENABLED && vpn.looksLikeVpn(extra)) {
                vpn.importText(extra, vpnAsyncCb);
            } else {
                shareText = extra;
                if (tg.ready()) pickChat(PICK_SHARE, "Отправить в чат");
            }
        }
        setIntent(new Intent(this, MainActivity.class)); // не повторять при пересоздании
        view.invalidate();
    }

    private void processPendingLink() {
        if (pendingLink == null || tg.auth == null || tg.auth instanceof TdApi.AuthorizationStateWaitTdlibParameters) return;
        String l = pendingLink;
        pendingLink = null;
        openInternal(l, !tg.ready());
    }

    // ---------------- апдейты ----------------

    @Override
    public void onUpdate(TdApi.Object u) {
        switch (u.getConstructor()) {
            case TdApi.UpdateAuthorizationState.CONSTRUCTOR:
                onAuthChanged();
                return;
            case TdApi.UpdateNewMessage.CONSTRUCTOR: {
                TdApi.Message m = ((TdApi.UpdateNewMessage) u).message;
                if (m.chatId == chatId && view.screen != MainView.LIST && find(m.id) < 0) {
                    if (msgs.isEmpty() || m.id > msgs.get(msgs.size() - 1).id || m.sendingState != null) msgs.add(m);
                    else insertSorted(m);
                    applyMsgs();
                    if (!m.isOutgoing) markViewed();
                }
                break;
            }
            case TdApi.UpdateMessageSendSucceeded.CONSTRUCTOR: {
                TdApi.UpdateMessageSendSucceeded s = (TdApi.UpdateMessageSendSucceeded) u;
                replace(s.oldMessageId, s.message);
                break;
            }
            case TdApi.UpdateMessageSendFailed.CONSTRUCTOR: {
                TdApi.UpdateMessageSendFailed s = (TdApi.UpdateMessageSendFailed) u;
                replace(s.oldMessageId, s.message);
                if (s.message.chatId == chatId) view.showSnack("Не отправлено: " + Tg.error(s.error));
                break;
            }
            case TdApi.UpdateMessageContent.CONSTRUCTOR: {
                TdApi.UpdateMessageContent c = (TdApi.UpdateMessageContent) u;
                int k = c.chatId == chatId ? find(c.messageId) : -1;
                if (k >= 0) { msgs.get(k).content = c.newContent; view.dirty(c.messageId); applyMsgs(); }
                break;
            }
            case TdApi.UpdateMessageEdited.CONSTRUCTOR: {
                TdApi.UpdateMessageEdited e = (TdApi.UpdateMessageEdited) u;
                int k = e.chatId == chatId ? find(e.messageId) : -1;
                if (k >= 0) { msgs.get(k).editDate = e.editDate; view.dirty(e.messageId); applyMsgs(); }
                break;
            }
            case TdApi.UpdateDeleteMessages.CONSTRUCTOR: {
                TdApi.UpdateDeleteMessages dm = (TdApi.UpdateDeleteMessages) u;
                if (dm.chatId == chatId && dm.isPermanent) {
                    boolean changed = false;
                    for (long id : dm.messageIds) {
                        int k = find(id);
                        if (k >= 0) { msgs.remove(k); changed = true; }
                    }
                    if (changed) applyMsgs();
                }
                break;
            }
            case TdApi.UpdateConnectionState.CONSTRUCTOR:
            case TdApi.UpdateUser.CONSTRUCTOR:
            case TdApi.UpdateUserStatus.CONSTRUCTOR:
            case TdApi.UpdateSupergroup.CONSTRUCTOR:
            case TdApi.UpdateChatReadOutbox.CONSTRUCTOR:
            case TdApi.Ok.CONSTRUCTOR: // ответ loadMore
                break;
            default:
                // остальное влияет только на список чатов (UpdateNewChat, UpdateChatPosition, …)
                if (view.screen != MainView.LIST || !u.getClass().getSimpleName().startsWith("UpdateChat")
                        && !(u instanceof TdApi.UpdateNewChat)) return;
        }
        if (view.screen != MainView.LOGIN && view.screen != MainView.VPN) refresh();
        else view.invalidate();
    }

    private void onAuthChanged() {
        updateLogin();
        processPendingLink();
        if (tg.ready()) {
            vpnDismissed = true;
            if (view.screen == MainView.LOGIN || (view.screen == MainView.VPN && view.vpnOnboarding)) showList(false);
            TgService.sync(this);
            if (pendingChat != 0) { openChat(pendingChat); pendingChat = 0; }
            if (shareText != null) pickChat(PICK_SHARE, "Отправить в чат");
        } else if (tg.auth instanceof TdApi.AuthorizationStateClosed) {
            vpnDismissed = false;
            closeInput(false);
            view.sheet = null;
            view.screen = MainView.LOGIN;
            chatId = 0;
            msgs.clear();
        } else if (tg.auth instanceof TdApi.AuthorizationStateWaitPhoneNumber) {
            if (view.screen != MainView.LOGIN && view.screen != MainView.VPN) {
                closeInput(false);
                view.sheet = null;
                chatId = 0;
                msgs.clear();
            }
            if (Vpn.ENABLED && !vpnDismissed && view.screen != MainView.VPN) openVpn(true);
        } else if (view.screen != MainView.LOGIN && view.screen != MainView.VPN) {
            closeInput(false);
            view.sheet = null;
            view.screen = MainView.LOGIN;
            chatId = 0;
            msgs.clear();
        }
        view.invalidate();
    }

    // ---------------- вход ----------------

    private void updateLogin() {
        TdApi.AuthorizationState a = tg.auth;
        int step = MainView.L_WAIT;
        String info = "", hint = "";
        view.qr = null;
        if (a != null) {
            switch (a.getConstructor()) {
                case TdApi.AuthorizationStateWaitPhoneNumber.CONSTRUCTOR:
                    step = MainView.L_PHONE;
                    editingPhone = false;
                    break;
                case TdApi.AuthorizationStateWaitCode.CONSTRUCTOR: {
                    TdApi.AuthenticationCodeInfo ci = ((TdApi.AuthorizationStateWaitCode) a).codeInfo;
                    step = MainView.L_CODE;
                    info = codeWhere(ci);
                    if (lastPhone.isEmpty() && ci.phoneNumber != null) lastPhone = T9.digitsOf(ci.phoneNumber); // для «сменить номер»
                    int len = ci.type instanceof TdApi.AuthenticationCodeTypeSms ? ((TdApi.AuthenticationCodeTypeSms) ci.type).length
                            : ci.type instanceof TdApi.AuthenticationCodeTypeTelegramMessage ? ((TdApi.AuthenticationCodeTypeTelegramMessage) ci.type).length : 0;
                    if (len > 0) info += " (" + len + " " + Notifier.plural(len, "цифра", "цифры", "цифр") + ")";
                    break;
                }
                case TdApi.AuthorizationStateWaitPassword.CONSTRUCTOR: {
                    TdApi.AuthorizationStateWaitPassword wp = (TdApi.AuthorizationStateWaitPassword) a;
                    step = MainView.L_PASSWORD;
                    info = wp.passwordHint == null || wp.passwordHint.isEmpty() ? "Включена двухэтапная проверка" : "Подсказка: " + wp.passwordHint;
                    hint = "OK — ввести пароль";
                    break;
                }
                case TdApi.AuthorizationStateWaitRegistration.CONSTRUCTOR:
                    step = MainView.L_NAME;
                    info = "Номер ещё не зарегистрирован в Telegram";
                    hint = "OK — ввести имя";
                    break;
                case TdApi.AuthorizationStateWaitOtherDeviceConfirmation.CONSTRUCTOR:
                    step = MainView.L_QR;
                    view.qr = QrCode.encode(((TdApi.AuthorizationStateWaitOtherDeviceConfirmation) a).link);
                    break;
                case TdApi.AuthorizationStateWaitEmailAddress.CONSTRUCTOR:
                    step = MainView.L_EMAIL;
                    info = "Telegram просит привязать почту для входа";
                    hint = "OK — ввести адрес";
                    break;
                case TdApi.AuthorizationStateWaitEmailCode.CONSTRUCTOR:
                    step = MainView.L_EMAIL_CODE;
                    info = "Код отправлен на почту";
                    break;
                case TdApi.AuthorizationStateWaitPremiumPurchase.CONSTRUCTOR:
                    step = MainView.L_OTHER;
                    info = "Telegram требует Premium для входа с этого номера. Войдите через официальное приложение.";
                    break;
                case TdApi.AuthorizationStateReady.CONSTRUCTOR:
                    break;
                default:
                    step = MainView.L_WAIT;
            }
        }
        if (editingPhone && step != MainView.L_WAIT && step != MainView.L_PHONE) {
            step = MainView.L_PHONE;
            info = "";
        }
        if (step == MainView.L_PHONE) hint = Vpn.ENABLED
                ? "Цифры — номер с кодом страны (7… для России). Меню — VPN/прокси или вход по QR-коду."
                : "Цифры — номер с кодом страны (7… для России). Меню — вход по QR-коду или прокси.";
        if (step == MainView.L_CODE || step == MainView.L_EMAIL_CODE) hint = "Цифры — код, OK — войти. Правая софт на пустом поле — сменить номер.";
        if (step != view.login) {
            view.typed = step == MainView.L_PHONE ? lastPhone : "";
            if (tg.testKeys() && step == MainView.L_PHONE) info = "Сборка с тестовыми ключами TDLib";
        }
        view.login = step;
        view.loginInfo = info;
        view.loginHint = loginBusy ? "Проверка…" : hint;
    }

    private static String codeWhere(TdApi.AuthenticationCodeInfo ci) {
        String ph = ci.phoneNumber == null ? "" : " +" + ci.phoneNumber.replace("+", "");
        if (ci.type instanceof TdApi.AuthenticationCodeTypeTelegramMessage) return "Код отправлен в Telegram на другом вашем устройстве";
        if (ci.type instanceof TdApi.AuthenticationCodeTypeSms || ci.type instanceof TdApi.AuthenticationCodeTypeSmsWord
                || ci.type instanceof TdApi.AuthenticationCodeTypeSmsPhrase) return "Код отправлен по SMS на" + ph;
        if (ci.type instanceof TdApi.AuthenticationCodeTypeCall) return "Код продиктуют звонком на" + ph;
        if (ci.type instanceof TdApi.AuthenticationCodeTypeFlashCall || ci.type instanceof TdApi.AuthenticationCodeTypeMissedCall)
            return "Код — последние цифры номера, который позвонит на" + ph;
        if (ci.type instanceof TdApi.AuthenticationCodeTypeFragment) return "Код отправлен в Fragment";
        return "Код отправлен на" + ph;
    }

    private void loginOk() {
        if (loginBusy) return;
        switch (view.login) {
            case MainView.L_PHONE: {
                if (view.typed.length() < 6) { view.showSnack("Введите номер полностью"); return; }
                lastPhone = view.typed;
                TdApi.SetAuthenticationPhoneNumber f = new TdApi.SetAuthenticationPhoneNumber();
                f.phoneNumber = "+" + view.typed;
                f.settings = new TdApi.PhoneNumberAuthenticationSettings();
                loginQuery(f, true);
                break;
            }
            case MainView.L_CODE:
                if (view.typed.isEmpty()) return;
                loginQuery(new TdApi.CheckAuthenticationCode(view.typed), false);
                break;
            case MainView.L_EMAIL_CODE: {
                if (view.typed.isEmpty()) return;
                TdApi.EmailAddressAuthenticationCode c = new TdApi.EmailAddressAuthenticationCode();
                c.code = view.typed;
                loginQuery(new TdApi.CheckAuthenticationEmailCode(c), false);
                break;
            }
            case MainView.L_PASSWORD: openInput(IN_PASSWORD, ""); break;
            case MainView.L_NAME: openInput(IN_NAME, ""); break;
            case MainView.L_EMAIL: openInput(IN_EMAIL, ""); break;
        }
    }

    private void loginQuery(TdApi.Function<?> f, final boolean phone) {
        loginBusy = true;
        updateLogin();
        tg.send(f, new Tg.Cb() {
            @Override
            public void on(TdApi.Object o) {
                loginBusy = false;
                String e = Tg.error(o);
                if (e != null) {
                    android.util.Log.e(Tg.TAG, "auth: " + ((TdApi.Error) o).message);
                    view.showSnack(e);
                    if (!phone && view.login == MainView.L_CODE) view.typed = "";
                } else if (phone) editingPhone = false;
                updateLogin();
                view.invalidate();
            }
        });
    }

    private void loginBack() {
        if (view.login == MainView.L_PHONE || view.login == MainView.L_CODE || view.login == MainView.L_EMAIL_CODE) {
            if (!view.typed.isEmpty()) {
                view.typed = view.typed.substring(0, view.typed.length() - 1);
                return;
            }
        }
        switch (view.login) {
            case MainView.L_CODE:
            case MainView.L_PASSWORD:
            case MainView.L_NAME:
            case MainView.L_EMAIL:
            case MainView.L_EMAIL_CODE:
                editingPhone = true;
                updateLogin();
                break;
            case MainView.L_QR:
                // из QR назад к номеру можно только сбросом авторизации
                tg.send(new TdApi.LogOut());
                break;
            case MainView.L_PHONE:
                if (editingPhone && !(tg.auth instanceof TdApi.AuthorizationStateWaitPhoneNumber)) {
                    editingPhone = false;
                    updateLogin();
                } else finish();
                break;
            default:
                finish();
        }
    }

    private void requestQr() {
        tg.send(new TdApi.RequestQrCodeAuthentication(new long[0]), new Tg.Cb() {
            @Override
            public void on(TdApi.Object o) {
                String e = Tg.error(o);
                if (e != null) view.showSnack(e);
            }
        });
    }

    // ---------------- список чатов ----------------

    private void showList(boolean archive) {
        if (chatId != 0 && resumed) tg.send(new TdApi.CloseChat(chatId));
        chatId = 0;
        visibleChat = 0;
        msgs.clear();
        histGen++;
        view.screen = MainView.LIST;
        view.archive = archive;
        view.query = "";
        view.sel = 0;
        view.resetScroll();
        applyList();
        tg.loadMore(archive);
    }

    private String[] t9(TdApi.Chat c) {
        String title = tg.chatTitle(c.id);
        String[] e = t9cache.get(c.id);
        if (e == null || !e[0].equals(title)) t9cache.put(c.id, e = new String[]{title, T9.key(title)});
        return e;
    }

    private void applyList() {
        TdApi.Chat was = view.chatAt(view.sel);
        List<TdApi.Chat> base = tg.list(view.archive);
        List<TdApi.Chat> out;
        String q = view.query;
        if (q.isEmpty()) out = base;
        else {
            out = new ArrayList<>();
            for (TdApi.Chat c : base) if (T9.match(t9(c)[1], null, q) > 0) out.add(c);
        }
        view.shown = out;
        view.loaded = (view.archive ? tg.archiveComplete : tg.mainComplete) || !base.isEmpty();
        if (was != null) {
            for (int k = 0; k < out.size(); k++) if (out.get(k).id == was.id) { view.sel = k; break; }
        }
        if (view.sel >= out.size()) view.sel = Math.max(0, out.size() - 1);
        if (q.isEmpty() && view.sel >= out.size() - 6) tg.loadMore(view.archive);
    }

    // ---------------- чат ----------------

    private void openChat(final long id) {
        TdApi.Chat ch = tg.chats.get(id);
        if (ch == null) {
            tg.send(new TdApi.GetChat(id), new Tg.Cb() {
                @Override
                public void on(TdApi.Object o) {
                    if (o instanceof TdApi.Chat) openChat(id);
                    else view.showSnack("Чат не найден");
                }
            });
            return;
        }
        closeInput(false);
        view.sheet = null;
        if (chatId != 0 && chatId != id && resumed) tg.send(new TdApi.CloseChat(chatId));
        chatId = id;
        msgs.clear();
        histGen++;
        loadingHist = false;
        histEnd = false;
        firstLoad = true;
        replyTo = 0;
        view.replyLine = null;
        view.screen = MainView.CHAT;
        view.chatId = id;
        view.loaded = false;
        view.msgs = Collections.emptyList();
        view.tsel = 0;
        view.resetScroll();
        view.relayout();
        String dr = MainView.draftText(ch);
        view.draft = dr == null ? "" : dr;
        updateChatHeader();
        if (resumed) {
            tg.send(new TdApi.OpenChat(id));
            visibleChat = id;
        }
        loadHistory(true);
    }

    private void updateChatHeader() {
        TdApi.Chat ch = tg.chats.get(chatId);
        if (ch == null) return;
        view.title = tg.chatTitle(chatId);
        view.sub = tg.status(ch);
        view.canWrite = tg.canWrite(ch);
    }

    private void loadHistory(final boolean initial) {
        if (loadingHist || histEnd || chatId == 0) return;
        loadingHist = true;
        final long cid = chatId;
        final int g = histGen;
        final long from = msgs.isEmpty() ? 0 : msgs.get(0).id;
        tg.send(new TdApi.GetChatHistory(cid, from, 0, initial ? 30 : 40, false), new Tg.Cb() {
            @Override
            public void on(TdApi.Object o) {
                if (g != histGen || cid != chatId) return;
                loadingHist = false;
                if (!(o instanceof TdApi.Messages)) {
                    view.showSnack(Tg.error(o));
                    view.loaded = true;
                    view.invalidate();
                    return;
                }
                TdApi.Message[] ms = ((TdApi.Messages) o).messages;
                int added = 0;
                ArrayList<TdApi.Message> older = new ArrayList<>();
                for (int k = ms.length - 1; k >= 0; k--) {
                    if (ms[k] != null && find(ms[k].id) < 0) { older.add(ms[k]); added++; }
                }
                msgs.addAll(0, older);
                if (added == 0) histEnd = true;
                view.loaded = true;
                if (firstLoad && !msgs.isEmpty()) {
                    firstLoad = false;
                    view.setMsgs(new ArrayList<>(msgs), false);
                    selectFirstUnread();
                    markViewed();
                } else applyMsgs();
                view.invalidate();
                if (!histEnd && msgs.size() < 15) loadHistory(false); // первый ответ TDLib бывает из 1–2 сообщений
            }
        });
    }

    private void selectFirstUnread() {
        TdApi.Chat ch = tg.chats.get(chatId);
        view.tsel = msgs.size();
        if (ch != null && ch.unreadCount > 0) {
            for (int k = 0; k < msgs.size(); k++) {
                TdApi.Message m = msgs.get(k);
                if (m.id > ch.lastReadInboxMessageId && !m.isOutgoing) { view.tsel = k; break; }
            }
        }
        view.revealSel();
    }

    private void applyMsgs() {
        view.setMsgs(new ArrayList<>(msgs), true);
        view.invalidate();
    }

    private int find(long id) {
        for (int k = msgs.size() - 1; k >= 0; k--) if (msgs.get(k).id == id) return k;
        return -1;
    }

    private void insertSorted(TdApi.Message m) {
        int k = msgs.size();
        while (k > 0 && msgs.get(k - 1).id > m.id) k--;
        msgs.add(k, m);
    }

    private void replace(long oldId, TdApi.Message m) {
        if (m.chatId != chatId) return;
        int k = find(oldId);
        if (k < 0) return;
        boolean wasSel = view.tsel == k;
        msgs.set(k, m);
        view.dirty(oldId);
        view.dirty(m.id);
        applyMsgs();
        if (wasSel) view.tsel = k;
    }

    private void markViewed() {
        if (!resumed || chatId == 0 || msgs.isEmpty()) return;
        TdApi.ViewMessages v = new TdApi.ViewMessages();
        v.chatId = chatId;
        v.messageIds = view.visibleIds();
        v.source = new TdApi.MessageSourceChatHistory();
        v.forceRead = true;
        tg.send(v);
    }

    private void saveDraft(String text) {
        view.draft = text == null ? "" : text;
        if (chatId == 0) return;
        TdApi.DraftMessage dm = null;
        if (text != null && !text.trim().isEmpty()) {
            dm = new TdApi.DraftMessage();
            TdApi.DraftMessageContentText ct = new TdApi.DraftMessageContentText();
            ct.text = formatted(text);
            dm.content = ct;
            if (replyTo != 0) dm.replyTo = replyToInput();
        }
        TdApi.SetChatDraftMessage f = new TdApi.SetChatDraftMessage();
        f.chatId = chatId;
        f.draftMessage = dm;
        tg.send(f);
    }

    private static TdApi.FormattedText formatted(String s) {
        TdApi.FormattedText ft = new TdApi.FormattedText();
        ft.text = s;
        ft.entities = new TdApi.TextEntity[0];
        return ft;
    }

    private TdApi.InputMessageReplyToMessage replyToInput() {
        TdApi.InputMessageReplyToMessage r = new TdApi.InputMessageReplyToMessage();
        r.messageId = replyTo;
        return r;
    }

    private void sendText(long toChat, String text, boolean reply, final boolean snackOk) {
        TdApi.InputMessageText imt = new TdApi.InputMessageText();
        imt.text = formatted(text);
        imt.clearDraft = true;
        TdApi.SendMessage sm = new TdApi.SendMessage();
        sm.chatId = toChat;
        sm.inputMessageContent = imt;
        if (reply && replyTo != 0) sm.replyTo = replyToInput();
        tg.send(sm, new Tg.Cb() {
            @Override
            public void on(TdApi.Object o) {
                String e = Tg.error(o);
                if (e != null) view.showSnack(e);
                else if (snackOk) view.showSnack("Отправлено");
            }
        });
    }

    // ---------------- фото и кружки ----------------

    private void pickPhoto() {
        if (!view.canWrite) { view.showSnack("Писать в этот чат нельзя"); return; }
        view.sheet = null;
        startActivityForResult(new Intent(this, PickActivity.class), REQ_PICK);
    }

    private void recordNote() {
        if (!view.canWrite) { view.showSnack("Писать в этот чат нельзя"); return; }
        view.sheet = null;
        startActivityForResult(new Intent(this, CaptureActivity.class).putExtra(CaptureActivity.EXTRA_MODE, CaptureActivity.MODE_NOTE), REQ_NOTE);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (res != RESULT_OK || data == null) return;
        if (req == REQ_SCAN) {
            String t = data.getStringExtra("text");
            if (Vpn.ENABLED && t != null && !t.isEmpty()) {
                if (t.startsWith("tg:") || t.contains("t.me/proxy") || t.contains("telegram.me/proxy")) addProxyText(t);
                else vpn.importText(t, vpnAsyncCb);
            }
            return;
        }
        final String path = data.getStringExtra(CaptureActivity.EXTRA_PATH);
        if (path == null) return;
        final long toChat = chatId;
        if (req == REQ_NOTE) {
            sendNote(toChat, path, data.getIntExtra(CaptureActivity.EXTRA_DURATION, 1),
                    data.getStringExtra(CaptureActivity.EXTRA_THUMB), data.getIntExtra(CaptureActivity.EXTRA_THUMB_SIZE, 0));
            return;
        }
        if (req != REQ_PICK) return;
        view.showSnack("Подготовка…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Photos.Prepared p = Photos.prepare(MainActivity.this, path);
                if (path.startsWith(CaptureActivity.sendDir(MainActivity.this).getAbsolutePath())) new File(path).delete(); // снимок камеры
                final Bitmap b = p == null ? null : Images.load(p.path, 480, 640, false);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        if (p == null || b == null) { view.showSnack("Не удалось открыть фото"); return; }
                        if (view.screen != MainView.CHAT || chatId != toChat) { new File(p.path).delete(); return; }
                        sendPhoto = p;
                        sendChat = toChat;
                        prevScreen = view.screen;
                        view.sendBmp = b;
                        view.sendCaption = "";
                        view.photoFile = null;
                        view.photoMini = null;
                        view.zoom = 1;
                        view.panX = view.panY = 0;
                        view.screen = MainView.PHOTO;
                        view.invalidate();
                    }
                });
            }
        }).start();
    }

    private void closeSend() {
        sendPhoto = null;
        view.sendBmp = null;
        view.sendCaption = "";
        view.screen = prevScreen;
    }

    private TdApi.SendMessage newSend(long toChat, TdApi.InputMessageContent content) {
        TdApi.SendMessage sm = new TdApi.SendMessage();
        sm.chatId = toChat;
        sm.inputMessageContent = content;
        if (replyTo != 0 && toChat == chatId) {
            sm.replyTo = replyToInput();
            replyTo = 0;
            view.replyLine = null;
        }
        return sm;
    }

    private final Tg.Cb sendCb = new Tg.Cb() {
        @Override
        public void on(TdApi.Object o) {
            String e = Tg.error(o);
            if (e != null) view.showSnack(e);
        }
    };

    private void sendPhotoNow() {
        Photos.Prepared p = sendPhoto;
        if (p == null) return;
        TdApi.InputPhoto ip = new TdApi.InputPhoto();
        ip.photo = new TdApi.InputFileLocal(p.path);
        ip.addedStickerFileIds = new int[0];
        ip.width = p.w;
        ip.height = p.h;
        TdApi.InputMessagePhoto imp = new TdApi.InputMessagePhoto();
        imp.photo = ip;
        imp.caption = formatted(view.sendCaption);
        tg.send(newSend(sendChat, imp), sendCb);
        closeSend();
        view.tsel = view.msgs.size() + 1;
    }

    private void sendNote(long toChat, String path, int duration, String thumb, int thumbSize) {
        TdApi.InputVideoNote vn = new TdApi.InputVideoNote();
        vn.videoNote = new TdApi.InputFileLocal(path);
        vn.duration = duration;
        vn.length = NoteRecorder.SIDE;
        if (thumb != null && thumbSize > 0) {
            TdApi.InputThumbnail it = new TdApi.InputThumbnail();
            it.thumbnail = new TdApi.InputFileLocal(thumb);
            it.width = thumbSize;
            it.height = thumbSize;
            vn.thumbnail = it;
        }
        TdApi.InputMessageVideoNote ivn = new TdApi.InputMessageVideoNote();
        ivn.videoNote = vn;
        tg.send(newSend(toChat, ivn), sendCb);
        view.tsel = view.msgs.size() + 1;
    }

    /** Кружок или видео: скачать (если ещё нет) и показать. */
    private void play(final TdApi.Message m) {
        TdApi.File f;
        final boolean round = m.content instanceof TdApi.MessageVideoNote;
        if (round) f = ((TdApi.MessageVideoNote) m.content).videoNote.video;
        else if (m.content instanceof TdApi.MessageVideo) f = ((TdApi.MessageVideo) m.content).video.video;
        else return;
        if (f.local != null && f.local.isDownloadingCompleted) { startPlay(f.local.path, round); return; }
        view.showSnack("Загрузка…");
        tg.send(new TdApi.DownloadFile(f.id, 32, 0, 0, true), new Tg.Cb() {
            @Override
            public void on(TdApi.Object o) {
                if (o instanceof TdApi.File && ((TdApi.File) o).local.isDownloadingCompleted) startPlay(((TdApi.File) o).local.path, round);
                else view.showSnack(o instanceof TdApi.Error ? Tg.error(o) : "Не удалось скачать");
            }
        });
    }

    private void startPlay(String path, boolean round) {
        startActivity(new Intent(this, PlayActivity.class).putExtra(PlayActivity.EXTRA_PATH, path).putExtra(PlayActivity.EXTRA_ROUND, round));
    }

    private void openPhoto(TdApi.Message m) {
        if (!(m.content instanceof TdApi.MessagePhoto)) return;
        TdApi.Photo ph = ((TdApi.MessagePhoto) m.content).photo;
        TdApi.PhotoSize ps = Content.size(ph, 1280);
        if (ps == null) return;
        prevScreen = view.screen;
        view.photoFile = ps.photo;
        view.photoMini = ph.minithumbnail;
        view.photoKey = String.valueOf(m.id);
        view.zoom = 1;
        view.panX = view.panY = 0;
        view.screen = MainView.PHOTO;
    }

    // ---------------- ссылки ----------------

    private void openLink(String url) {
        if (url.startsWith("tg:") || url.contains("t.me/") || url.contains("telegram.me/") || url.contains("telegram.dog/")) {
            openInternal(url, false);
            return;
        }
        browse(url);
    }

    private void browse(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException | SecurityException e) {
            view.showSnack("Нет приложения для ссылки");
        }
    }

    /** Ссылки Telegram: прокси, публичные чаты, ссылки на сообщения; остальное — в браузер. */
    private void openInternal(final String url, final boolean onlyProxy) {
        tg.send(new TdApi.GetInternalLinkType(url), new Tg.Cb() {
            @Override
            public void on(TdApi.Object o) {
                if (o instanceof TdApi.InternalLinkTypeProxy) {
                    askAddProxy(((TdApi.InternalLinkTypeProxy) o).proxy);
                } else if (onlyProxy) {
                    if (!url.startsWith("tg:")) browse(url);
                } else if (o instanceof TdApi.InternalLinkTypePublicChat) {
                    tg.send(new TdApi.SearchPublicChat(((TdApi.InternalLinkTypePublicChat) o).chatUsername), new Tg.Cb() {
                        @Override
                        public void on(TdApi.Object c) {
                            if (c instanceof TdApi.Chat) openChat(((TdApi.Chat) c).id);
                            else view.showSnack(Tg.error(c));
                        }
                    });
                } else if (o instanceof TdApi.InternalLinkTypeMessage) {
                    tg.send(new TdApi.GetMessageLinkInfo(((TdApi.InternalLinkTypeMessage) o).url), new Tg.Cb() {
                        @Override
                        public void on(TdApi.Object c) {
                            if (c instanceof TdApi.MessageLinkInfo && ((TdApi.MessageLinkInfo) c).chatId != 0)
                                openChat(((TdApi.MessageLinkInfo) c).chatId);
                            else view.showSnack("Сообщение недоступно");
                        }
                    });
                } else if (url.startsWith("tg:")) {
                    view.showSnack("Ссылка не поддерживается");
                } else browse(url);
            }
        });
    }

    // ---------------- прокси ----------------

    private static String proxyName(TdApi.Proxy p) {
        String type = p.type instanceof TdApi.ProxyTypeMtproto ? "MTProto" : p.type instanceof TdApi.ProxyTypeSocks5 ? "SOCKS5" : "HTTP";
        return p.server + ":" + p.port + " · " + type;
    }

    private void askAddProxy(TdApi.Proxy p) {
        pendingProxy = p;
        confirm(CONFIRM_PROXY, "Добавить прокси " + p.server + ":" + p.port + "?", "Добавить и включить");
        view.invalidate();
    }

    private void addProxyText(String s) {
        s = s.trim();
        if (s.isEmpty()) return;
        if (Vpn.ENABLED && vpn.looksLikeVpn(s)) { vpn.importText(s, vpnAsyncCb); return; }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^([\\w.\\-]+):(\\d{1,5})$").matcher(s);
        if (m.matches()) {
            TdApi.Proxy p = new TdApi.Proxy();
            p.server = m.group(1);
            p.port = Integer.parseInt(m.group(2));
            TdApi.ProxyTypeSocks5 t = new TdApi.ProxyTypeSocks5();
            t.username = "";
            t.password = "";
            p.type = t;
            askAddProxy(p);
            return;
        }
        final String link = s;
        tg.send(new TdApi.GetInternalLinkType(link), new Tg.Cb() {
            @Override
            public void on(TdApi.Object o) {
                if (o instanceof TdApi.InternalLinkTypeProxy) askAddProxy(((TdApi.InternalLinkTypeProxy) o).proxy);
                else view.showSnack("Это не ссылка на прокси");
            }
        });
    }

    private void addProxy(TdApi.Proxy p) {
        vpn.onExternalProxySelected();
        TdApi.AddProxy f = new TdApi.AddProxy();
        f.proxy = p;
        f.enable = true;
        f.comment = "";
        tg.send(f, new Tg.Cb() {
            @Override
            public void on(TdApi.Object o) {
                String e = Tg.error(o);
                view.showSnack(e != null ? e : "Прокси включён");
            }
        });
    }

    private void proxySheet() {
        tg.send(new TdApi.GetProxies(), new Tg.Cb() {
            @Override
            public void on(TdApi.Object o) {
                proxies = o instanceof TdApi.AddedProxies ? ((TdApi.AddedProxies) o).proxies : new TdApi.AddedProxy[0];
                boolean any = false;
                for (TdApi.AddedProxy p : proxies) any |= p.isEnabled;
                List<Integer> ids = new ArrayList<>();
                List<String> names = new ArrayList<>(), vals = new ArrayList<>();
                ids.add(A_NOPROXY); names.add("Без прокси"); vals.add(any ? null : "✓");
                for (int k = 0; k < proxies.length; k++) {
                    if (vpn.isManagedProxy(proxies[k])) continue; // управляется через экран VPN
                    ids.add(1000 + k);
                    names.add(proxyName(proxies[k].proxy));
                    vals.add(proxies[k].isEnabled ? "✓" : null);
                }
                ids.add(A_PASTE); names.add("Добавить из буфера"); vals.add(null);
                ids.add(A_TYPE); names.add("Ввести ссылку…"); vals.add(null);
                MainView.Sheet s = sheet(SHEET_PROXY, Vpn.ENABLED ? "Прокси Telegram" : "Прокси", ids, names);
                s.value = vals.toArray(new String[0]);
                view.sheet = s;
                view.invalidate();
            }
        });
    }

    // ---------------- встроенный VPN (Xray SOCKS5, без TUN) ----------------

    private void openVpn(boolean onboarding) {
        if (!Vpn.ENABLED) return;
        closeInput(false);
        view.sheet = null;
        if (!onboarding && view.screen != MainView.VPN) vpnReturnScreen = view.screen;
        view.vpnOnboarding = onboarding;
        view.screen = MainView.VPN;
        syncVpnView();
        vpn.query();
        view.invalidate();
    }

    private void finishVpnOnboarding() {
        vpnDismissed = true;
        view.vpnOnboarding = false;
        view.screen = MainView.LOGIN;
        updateLogin();
        view.invalidate();
    }

    private void syncVpnView() {
        if (!Vpn.ENABLED) return;
        view.vpnState = vpn.state();
        view.vpnPort = vpn.port();
        view.vpnError = vpn.error();
        view.vpnSince = vpn.since();
        view.vpnUp = vpn.up();
        view.vpnDown = vpn.down();
        view.vpnDelay = vpn.delayText();
        view.vpnDelayBad = vpn.delayBad();
        view.vpnCount = vpn.serverCount();
        view.vpnIndex = vpn.currentIndex();
        view.vpnServer = vpn.currentName();
        view.vpnSummary = vpn.currentSummary();
    }

    private void scanQr() {
        Intent i = vpn.scanIntent(this);
        if (i != null) startActivityForResult(i, REQ_SCAN);
    }

    private void vpnStep(int dir) {
        if (vpn.serverCount() < 2) return;
        vpn.step(dir);
        syncVpnView();
        if (vpn.state() != Vpn.OFF) {
            h.removeCallbacks(vpnRestart);
            h.postDelayed(vpnRestart, 900);
        }
    }

    private void vpnSelect(int i) {
        if (vpn.select(i)) syncVpnView();
    }

    private void openVpnServers(int sel) {
        vpnCtxIndex = -1;
        int n = vpn.serverCount();
        if (n == 0) { view.sheet = null; return; }
        MainView.Sheet s = new MainView.Sheet();
        s.kind = SHEET_VPN_SERVERS;
        s.title = "VPN-серверы";
        s.ids = new int[n];
        s.main = new String[n];
        s.value = new String[n];
        int cur = vpn.currentIndex();
        for (int k = 0; k < n; k++) {
            s.ids[k] = k;
            s.main[k] = (k == cur ? "● " : "") + vpn.serverName(k);
            s.value[k] = vpn.serverListSummary(k);
        }
        s.sel = Math.max(0, Math.min(n - 1, sel < 0 ? cur : sel));
        view.sheet = s;
    }

    private void openVpnCtx(int i) {
        if (i < 0 || i >= vpn.serverCount()) return;
        vpnCtxIndex = i;
        List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        ids.add(A_VPN_USE); names.add(vpn.state() == Vpn.OFF ? "Выбрать и включить" : "Подключиться");
        ids.add(A_VPN_INFO); names.add("Подробности");
        ids.add(A_VPN_DEL); names.add("Удалить");
        view.sheet = sheet(SHEET_VPN_CTX, vpn.serverName(i), ids, names);
    }

    private void openVpnServerInfo(int i) {
        List<String> lines = vpn.serverInfoLines(i);
        List<Integer> ids = new ArrayList<>();
        for (int k = 0; k < lines.size(); k++) ids.add(k);
        view.sheet = sheet(SHEET_INFO, vpn.serverName(i), ids, lines);
    }

    private void openVpnLog() {
        vpnCtxIndex = -1;
        List<String> lines = vpn.readLogLines();
        List<Integer> ids = new ArrayList<>();
        for (int k = 0; k < lines.size(); k++) ids.add(k);
        view.sheet = sheet(SHEET_INFO, "Журнал Xray", ids, lines);
    }

    // ---------------- файлы ----------------

    private static TdApi.File fileOf(TdApi.MessageContent c, String[] name) {
        switch (c.getConstructor()) {
            case TdApi.MessageDocument.CONSTRUCTOR: {
                TdApi.Document d = ((TdApi.MessageDocument) c).document;
                name[0] = d.fileName;
                return d.document;
            }
            case TdApi.MessageAudio.CONSTRUCTOR: {
                TdApi.Audio a = ((TdApi.MessageAudio) c).audio;
                name[0] = a.fileName;
                return a.audio;
            }
            case TdApi.MessageVoiceNote.CONSTRUCTOR:
                name[0] = "voice.ogg";
                return ((TdApi.MessageVoiceNote) c).voiceNote.voice;
            case TdApi.MessageVideo.CONSTRUCTOR: {
                TdApi.Video v = ((TdApi.MessageVideo) c).video;
                name[0] = v.fileName == null || v.fileName.isEmpty() ? "video.mp4" : v.fileName;
                return v.video;
            }
            case TdApi.MessagePhoto.CONSTRUCTOR: {
                TdApi.PhotoSize ps = Content.size(((TdApi.MessagePhoto) c).photo, 4000);
                name[0] = "photo.jpg";
                return ps == null ? null : ps.photo;
            }
        }
        return null;
    }

    /** Скачать файл и положить копию в Загрузки/KeyGram, затем открыть подходящим приложением. */
    private void saveFile(final TdApi.Message m) {
        final String[] name = {"file"};
        TdApi.File f = fileOf(m.content, name);
        if (f == null) return;
        if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
            view.showSnack("Разрешите доступ к памяти и повторите");
            return;
        }
        view.showSnack("Загрузка…");
        tg.send(new TdApi.DownloadFile(f.id, 16, 0, 0, true), new Tg.Cb() {
            @Override
            public void on(TdApi.Object o) {
                if (!(o instanceof TdApi.File) || !((TdApi.File) o).local.isDownloadingCompleted) {
                    view.showSnack(o instanceof TdApi.Error ? Tg.error(o) : "Не удалось скачать");
                    return;
                }
                final String src = ((TdApi.File) o).local.path;
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final File out = copyToDownloads(src, name[0]);
                        h.post(new Runnable() {
                            @Override
                            public void run() {
                                if (out == null) { view.showSnack("Не удалось сохранить"); return; }
                                view.showSnack("Сохранено: Download/KeyGram");
                                openFile(out);
                            }
                        });
                    }
                }).start();
            }
        });
    }

    private static File copyToDownloads(String src, String name) {
        try {
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "KeyGram");
            if (!dir.isDirectory() && !dir.mkdirs()) return null;
            name = name.replaceAll("[\\\\/:*?\"<>|]", "_");
            File out = new File(dir, name);
            int dot = name.lastIndexOf('.');
            for (int k = 1; out.exists(); k++) {
                out = new File(dir, dot > 0 ? name.substring(0, dot) + " (" + k + ")" + name.substring(dot) : name + " (" + k + ")");
            }
            InputStream in = new FileInputStream(src);
            OutputStream os = new FileOutputStream(out);
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            in.close();
            os.close();
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    private void openFile(File f) {
        String ext = MimeTypeMap.getFileExtensionFromUrl(Uri.fromFile(f).toString());
        String mime = ext == null ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.toLowerCase());
        if (mime == null) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), mime));
        } catch (ActivityNotFoundException e) {
            // сохранено — открыть можно из «Файлов»
        }
    }

    // ---------------- ввод текста ----------------

    private void styleEdit(EditText e) {
        ThemeColors t = view.t;
        e.setTextSize(TypedValue.COMPLEX_UNIT_PX, 15 * view.sp);
        e.setTextColor(t.onSurface);
        e.setHintTextColor(t.onSurfaceVariant);
        e.setHighlightColor(ThemeColors.withAlpha(t.primary, 0x60));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(t.surfaceContainerHighest);
        bg.setCornerRadius(12 * view.d);
        bg.setStroke(Math.max(1, Math.round(2 * view.d)), t.primary);
        e.setBackground(bg);
    }

    private void openInput(int mode, String init) {
        if (edit != null) return;
        if (mode == IN_MSG && !view.canWrite) { view.showSnack("Писать в этот чат нельзя"); return; }
        inputMode = mode;
        inputDown = -1;
        view.sheet = null;
        edit = new EditText(this);
        switch (mode) {
            case IN_MSG:
                // Без MULTI_LINE: T9-клавиатура не вставляет перевод строки на OK, но текст переносится на 4 строки.
                edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
                edit.setHorizontallyScrolling(false);
                edit.setMaxLines(4);
                edit.setHint("Сообщение");
                view.inputLabel = "";
                break;
            case IN_PASSWORD:
                edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
                edit.setSingleLine(true);
                edit.setHint("Пароль");
                view.inputLabel = "Облачный пароль";
                break;
            case IN_NAME:
                edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS | InputType.TYPE_TEXT_VARIATION_PERSON_NAME);
                edit.setSingleLine(true);
                edit.setHint("Имя Фамилия");
                view.inputLabel = "Ваше имя";
                break;
            case IN_EMAIL:
                edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
                edit.setSingleLine(true);
                edit.setHint("name@example.com");
                view.inputLabel = "Адрес почты";
                break;
            case IN_CAPTION:
                edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
                edit.setHorizontallyScrolling(false);
                edit.setMaxLines(3);
                edit.setHint("Подпись к фото");
                view.inputLabel = "Подпись";
                break;
            default:
                edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
                edit.setSingleLine(true);
                edit.setHint("tg://proxy?… или host:port");
                view.inputLabel = "Ссылка на прокси";
        }
        edit.setImeOptions((mode == IN_MSG ? EditorInfo.IME_ACTION_SEND : EditorInfo.IME_ACTION_DONE)
                | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        styleEdit(edit);
        int pad = Math.round(8 * view.d);
        edit.setPadding(pad, pad / 2, pad, pad / 2);
        edit.setText(init);
        edit.setSelection(init.length());
        edit.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView tv, int action, KeyEvent e) {
                if (action == EditorInfo.IME_ACTION_SEND || action == EditorInfo.IME_ACTION_DONE) {
                    submitInput();
                    return true;
                }
                return false;
            }
        });
        edit.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                view.draftEmpty = s.length() == 0;
                view.invalidate();
            }
        });
        edit.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (view.inputTop != t) {
                    view.inputTop = t;
                    view.invalidate();
                }
            }
        });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        lp.bottomMargin = Math.round(view.softH() + 4 * view.d);
        lp.leftMargin = lp.rightMargin = Math.round(8 * view.d);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        root.addView(edit, lp);
        view.inputOpen = true;
        view.inputTop = 0;
        view.draftEmpty = init.isEmpty();
        edit.requestFocus();
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(edit, 0);
        view.invalidate();
    }

    private void closeInput(boolean keepDraft) {
        if (edit == null) return;
        if (keepDraft && inputMode == IN_MSG) saveDraft(edit.getText().toString());
        if (keepDraft && inputMode == IN_CAPTION) view.sendCaption = edit.getText().toString().trim();
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        imm.hideSoftInputFromWindow(edit.getWindowToken(), 0);
        // T9-клавиатура CT07 иначе продолжает считать поле активным и перехватывает OK/D-pad
        edit.setInputType(InputType.TYPE_NULL);
        imm.restartInput(edit);
        edit.clearFocus();
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        root.removeView(edit);
        root.requestFocus();
        imm.restartInput(root);
        imm.hideSoftInputFromWindow(root.getWindowToken(), 0);
        edit = null;
        view.inputOpen = false;
        view.inputTop = 0;
        if (inputMode == IN_MSG) view.tsel = view.msgs.size();
        view.invalidate();
    }

    private void submitInput() {
        if (edit == null) return;
        String text = edit.getText().toString().trim();
        if (inputMode == IN_CAPTION) {
            view.sendCaption = text;
            closeInput(false);
            return;
        }
        if (text.isEmpty()) { view.showSnack("Пусто"); return; }
        switch (inputMode) {
            case IN_MSG:
                sendText(chatId, text, true, false);
                edit.setText("");
                closeInput(false);
                replyTo = 0;
                view.replyLine = null;
                view.draft = "";
                view.tsel = msgs.size() + 1; // к полю ответа после прихода сообщения
                break;
            case IN_PASSWORD:
                closeInput(false);
                loginQuery(new TdApi.CheckAuthenticationPassword(text), false);
                break;
            case IN_NAME: {
                closeInput(false);
                int sp = text.indexOf(' ');
                TdApi.RegisterUser f = new TdApi.RegisterUser();
                f.firstName = sp > 0 ? text.substring(0, sp) : text;
                f.lastName = sp > 0 ? text.substring(sp + 1).trim() : "";
                loginQuery(f, false);
                break;
            }
            case IN_EMAIL:
                closeInput(false);
                loginQuery(new TdApi.SetAuthenticationEmailAddress(text), false);
                break;
            default:
                closeInput(false);
                addProxyText(text);
        }
    }

    private void backspace() {
        Editable t = edit.getText();
        int s = edit.getSelectionStart(), e = edit.getSelectionEnd();
        if (s < 0) s = e = t.length();
        if (s != e) t.delete(Math.min(s, e), Math.max(s, e));
        else if (s > 0) t.delete(s - 1, s);
    }

    /** Ввод: T9-клавиатура получает клавиши раньше нас; сюда доходит то, что она не взяла. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (edit == null) return super.dispatchKeyEvent(e);
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (down && e.getRepeatCount() == 0) inputDown = code;
                else if (!down && inputDown == code) { inputDown = -1; submitInput(); } // нажатие началось уже в поле
                return true;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SOFT_LEFT:
                if (down && e.getRepeatCount() == 0) inputDown = code;
                else if (!down && inputDown == code) { inputDown = -1; closeInput(true); }
                return true;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SOFT_RIGHT:
                if (down) {
                    if (e.getRepeatCount() == 0) {
                        inputDown = code;
                        inputCancel = edit.length() == 0;
                    }
                    if (!inputCancel) backspace();
                } else if (inputDown == code) {
                    inputDown = -1;
                    if (inputCancel) {
                        closeInput(true);
                        if (inputMode == IN_MSG && replyTo != 0) { replyTo = 0; view.replyLine = null; }
                    }
                }
                return true;
            case KeyEvent.KEYCODE_CALL:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return true;
        }
        return super.dispatchKeyEvent(e);
    }

    // ---------------- клавиши ----------------

    private static boolean isDigit(int code) {
        return code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9;
    }

    private static boolean passThrough(int code) {
        return code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_POWER || code == KeyEvent.KEYCODE_HOME || code == KeyEvent.KEYCODE_ENDCALL;
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (passThrough(code)) return super.onKeyDown(code, e);
        boolean first = e.getRepeatCount() == 0;
        if (first) { downCode = code; okDown = false; backLong = false; }
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
            if (first) {
                if (view.sheet != null && view.sheet.kind != SHEET_VPN_SERVERS) { selectSheet(view.sheet); view.invalidate(); }
                else { okDown = true; e.startTracking(); }
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_SOFT_RIGHT) {
            if (view.sheet == null && view.screen == MainView.LOGIN && !first && !view.typed.isEmpty()) {
                view.typed = view.typed.substring(0, view.typed.length() - 1); // удержание стирает
                backLong = true;
                view.invalidate();
            } else if (e.getRepeatCount() == 3 && view.sheet == null && view.screen == MainView.LIST && !view.query.isEmpty()) {
                view.query = "";
                applyList();
                backLong = true;
                view.invalidate();
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_SOFT_LEFT) return true;
        if (view.sheet != null) sheetKeyDown(code, e);
        else {
            switch (view.screen) {
                case MainView.LOGIN: loginKeyDown(code, first); break;
                case MainView.VPN: vpnKeyDown(code, first); break;
                case MainView.LIST: listKeyDown(code, e); break;
                case MainView.CHAT: chatKeyDown(code, first); break;
                default: photoKeyDown(code);
            }
        }
        view.invalidate();
        return true;
    }

    @Override
    public boolean onKeyLongPress(int code, KeyEvent e) {
        if ((code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) && okDown) {
            okDown = false;
            if (view.sheet != null && view.sheet.kind == SHEET_VPN_SERVERS) {
                openVpnCtx(view.sheet.sel);
            } else if (view.sheet == null) {
                if (view.screen == MainView.LIST) {
                    TdApi.Chat c = view.chatAt(view.sel);
                    if (c != null) chatSheet(c);
                } else if (view.screen == MainView.CHAT) {
                    TdApi.Message m = view.selMsg();
                    if (m != null) msgSheet(m);
                    else chatMenu();
                }
            }
            view.invalidate();
            return true;
        }
        return super.onKeyLongPress(code, e);
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        if (passThrough(code)) return super.onKeyUp(code, e);
        boolean mine = code == downCode;
        if (mine) downCode = -1;
        boolean longPress = e.isCanceled() || (e.getFlags() & KeyEvent.FLAG_CANCELED_LONG_PRESS) != 0;
        switch (code) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SOFT_RIGHT:
                if (mine && !longPress && !backLong) back();
                backLong = false;
                break;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SOFT_LEFT:
                if (mine) left();
                break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (mine && okDown && !longPress) {
                    if (view.sheet != null && view.sheet.kind == SHEET_VPN_SERVERS) selectSheet(view.sheet);
                    else ok();
                }
                okDown = false;
                break;
        }
        view.invalidate();
        return true; // MENU/CALL не отдаём PhoneWindow
    }

    private void left() {
        if (view.sheet != null) { view.sheet = null; vpnCtxIndex = -1; return; }
        switch (view.screen) {
            case MainView.LOGIN: openMenu(-1); break;
            case MainView.VPN: openMenu(-1); break;
            case MainView.LIST: openMenu(-1); break;
            case MainView.CHAT: chatMenu(); break;
            case MainView.PHOTO: if (sendPhoto != null) openInput(IN_CAPTION, view.sendCaption); break;
        }
    }

    private void back() {
        if (view.sheet != null) {
            int k = view.sheet.kind;
            if (k == SHEET_VPN_CTX || (k == SHEET_CONFIRM && confirmAction == CONFIRM_VPN_DEL)
                    || (k == SHEET_INFO && vpnCtxIndex >= 0)) {
                openVpnServers(vpnCtxIndex);
                return;
            }
            view.sheet = null;
            vpnCtxIndex = -1;
            return;
        }
        switch (view.screen) {
            case MainView.LOGIN:
                loginBack();
                break;
            case MainView.VPN:
                if (view.vpnOnboarding) {
                    if (vpn.state() != Vpn.OFF) { h.removeCallbacks(vpnRestart); vpn.stopUser(); }
                    else finishVpnOnboarding();
                } else {
                    view.screen = vpnReturnScreen;
                }
                break;
            case MainView.LIST:
                if (!view.query.isEmpty()) {
                    view.query = view.query.substring(0, view.query.length() - 1);
                    view.sel = 0;
                    applyList();
                } else if (view.archive) showList(false);
                else finish();
                break;
            case MainView.CHAT: {
                TdApi.Chat c = tg.chats.get(chatId);
                boolean arch = c != null && Tg.position(c, true) != null && Tg.position(c, false) == null;
                long was = chatId;
                showList(arch);
                for (int k = 0; k < view.shown.size(); k++) if (view.shown.get(k).id == was) { view.sel = k; break; }
                break;
            }
            default:
                if (sendPhoto != null) { new File(sendPhoto.path).delete(); closeSend(); break; }
                view.screen = prevScreen;
                view.photoFile = null;
        }
    }

    private void ok() {
        switch (view.screen) {
            case MainView.LOGIN: loginOk(); break;
            case MainView.VPN:
                if (vpn.serverCount() == 0) scanQr();
                else if (view.vpnOnboarding) {
                    if (vpn.state() == Vpn.OFF) vpn.startCurrent();
                    else finishVpnOnboarding();
                } else {
                    if (vpn.state() == Vpn.OFF) vpn.startCurrent();
                    else { h.removeCallbacks(vpnRestart); vpn.stopUser(); }
                }
                break;
            case MainView.LIST: {
                TdApi.Chat c = view.chatAt(view.sel);
                if (c != null) openChat(c.id);
                break;
            }
            case MainView.CHAT: {
                TdApi.Message m = view.selMsg();
                if (m != null) msgSheet(m);
                else openInput(IN_MSG, view.draft == null ? "" : view.draft);
                break;
            }
            default:
                if (sendPhoto != null) { sendPhotoNow(); break; }
                view.zoom = view.zoom > 1 ? 1 : 2.5f;
                view.panX = view.panY = 0;
        }
    }

    private void loginKeyDown(int code, boolean first) {
        if (code == KeyEvent.KEYCODE_CALL && first) { loginOk(); return; }
        int l = view.login;
        if (!first || !isDigit(code)) return;
        if ((l == MainView.L_PHONE || l == MainView.L_CODE || l == MainView.L_EMAIL_CODE) && view.typed.length() < 20) {
            view.typed += (char) ('0' + code - KeyEvent.KEYCODE_0);
        }
    }

    private void vpnKeyDown(int code, boolean first) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_LEFT:
                vpnStep(-1);
                return;
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                vpnStep(1);
                return;
            case KeyEvent.KEYCODE_CALL:
                if (first) scanQr();
                return;
        }
    }

    private void listKeyDown(int code, KeyEvent e) {
        int n = view.shown.size();
        boolean first = e.getRepeatCount() == 0;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (n > 0) view.sel = first ? (view.sel + n - 1) % n : Math.max(0, view.sel - 1);
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (n > 0) view.sel = first ? (view.sel + 1) % n : Math.min(n - 1, view.sel + 1);
                break;
            case KeyEvent.KEYCODE_STAR:
                view.sel = Math.max(0, view.sel - view.pageRows());
                break;
            case KeyEvent.KEYCODE_POUND:
                view.sel = Math.min(Math.max(0, n - 1), view.sel + view.pageRows());
                break;
            case KeyEvent.KEYCODE_CALL: {
                TdApi.Chat c = view.chatAt(view.sel);
                if (first && c != null) openChat(c.id);
                return;
            }
            default:
                if (first && isDigit(code) && view.query.length() < 20) {
                    view.query += (char) ('0' + code - KeyEvent.KEYCODE_0);
                    view.sel = 0;
                    applyList();
                }
                return;
        }
        if (view.query.isEmpty() && view.sel >= n - 6) tg.loadMore(view.archive);
    }

    private void chatKeyDown(int code, boolean first) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
                view.threadMove(-1);
                if (view.tsel <= 3) loadHistory(false);
                return;
            case KeyEvent.KEYCODE_DPAD_DOWN: view.threadMove(1); return;
            case KeyEvent.KEYCODE_STAR:
                if (first) { view.threadEdge(false); loadHistory(false); }
                return;
            case KeyEvent.KEYCODE_POUND: if (first) view.threadEdge(true); return;
            case KeyEvent.KEYCODE_CALL:
                if (first) openInput(IN_MSG, view.draft == null ? "" : view.draft);
                return;
            case KeyEvent.KEYCODE_1: if (first) pickPhoto(); return;
            case KeyEvent.KEYCODE_2: if (first) recordNote(); return;
        }
    }

    private void photoKeyDown(int code) {
        float step = 40 * view.d;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: view.panY += step; break;
            case KeyEvent.KEYCODE_DPAD_DOWN: view.panY -= step; break;
            case KeyEvent.KEYCODE_DPAD_LEFT: view.panX += step; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: view.panX -= step; break;
        }
    }

    // ---------------- панели ----------------

    private MainView.Sheet sheet(int kind, String title, List<Integer> ids, List<String> names) {
        MainView.Sheet s = new MainView.Sheet();
        s.kind = kind;
        s.title = title;
        s.ids = new int[ids.size()];
        for (int k = 0; k < s.ids.length; k++) s.ids[k] = ids.get(k);
        s.main = names.toArray(new String[0]);
        return s;
    }

    private void chatSheet(TdApi.Chat c) {
        sheetChat = c;
        List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        ids.add(A_OPEN); names.add("Открыть");
        if (c.unreadCount > 0 || c.isMarkedAsUnread) { ids.add(A_READ); names.add("Отметить прочитанным"); }
        else { ids.add(A_UNREAD); names.add("Отметить непрочитанным"); }
        if (!tg.isSaved(c)) { ids.add(A_MUTE); names.add(tg.muted(c) ? "Включить уведомления" : "Выключить уведомления"); }
        view.sheet = sheet(SHEET_CHAT, tg.chatTitle(c.id), ids, names);
    }

    private void chatMenu() {
        TdApi.Chat c = tg.chats.get(chatId);
        if (c == null) return;
        sheetChat = c;
        List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        if (view.canWrite) {
            ids.add(A_WRITE); names.add("Написать");
            ids.add(A_SEND_PHOTO); names.add("Фото  1");
            ids.add(A_SEND_NOTE); names.add("Кружок  2");
        }
        if (!tg.isSaved(c)) { ids.add(A_MUTE); names.add(tg.muted(c) ? "Включить уведомления" : "Выключить уведомления"); }
        ids.add(A_TOP); names.add("К началу  *");
        ids.add(A_BOTTOM); names.add("К концу  #");
        if (c.unreadMentionCount > 0) { ids.add(A_READ); names.add("Прочитать упоминания"); }
        view.sheet = sheet(SHEET_CHATMENU, view.title, ids, names);
    }

    private void msgSheet(TdApi.Message m) {
        sheetMsg = m;
        List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        if (m.sendingState instanceof TdApi.MessageSendingStateFailed) { ids.add(A_RETRY); names.add("Отправить ещё раз"); }
        if (view.canWrite && Content.service(tg, m) == null) { ids.add(A_REPLY); names.add("Ответить"); }
        if (m.content instanceof TdApi.MessagePhoto) { ids.add(A_PHOTO); names.add("Открыть фото"); }
        if (m.content instanceof TdApi.MessageVideoNote || m.content instanceof TdApi.MessageVideo) { ids.add(A_PLAY); names.add("Смотреть"); }
        sheetLinks = Content.links(m.content);
        if (sheetLinks.size() == 1) { ids.add(A_LINK); names.add("Открыть ссылку"); }
        else if (sheetLinks.size() > 1) { ids.add(A_LINK); names.add("Ссылки (" + sheetLinks.size() + ")"); }
        if (!Content.text(m.content).isEmpty()) { ids.add(A_COPY); names.add("Копировать текст"); }
        String[] nm = {""};
        if (fileOf(m.content, nm) != null) { ids.add(A_SAVE); names.add("Сохранить в Загрузки"); }
        ids.add(A_FORWARD); names.add("Переслать");
        ids.add(A_DELETE); names.add("Удалить");
        String head = m.isOutgoing ? "Ваше сообщение" : tg.senderName(m.senderId);
        view.sheet = sheet(SHEET_MSG, head + " · " + Fmt.hm(m.date * 1000L), ids, names);
    }

    private void confirm(int action, String title, String yes) {
        confirmAction = action;
        List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        ids.add(A_YES); names.add(yes);
        ids.add(A_NO); names.add("Отмена");
        view.sheet = sheet(SHEET_CONFIRM, title, ids, names);
    }

    private void deleteSheet(final TdApi.Message m) {
        tg.send(new TdApi.GetMessageProperties(m.chatId, m.id), new Tg.Cb() {
            @Override
            public void on(TdApi.Object o) {
                List<Integer> ids = new ArrayList<>();
                List<String> names = new ArrayList<>();
                boolean all = true, me = true;
                if (o instanceof TdApi.MessageProperties) {
                    all = ((TdApi.MessageProperties) o).canBeDeletedForAllUsers;
                    me = ((TdApi.MessageProperties) o).canBeDeletedOnlyForSelf;
                }
                TdApi.Chat c = tg.chats.get(m.chatId);
                boolean saved = c != null && tg.isSaved(c);
                if (all) { ids.add(A_DEL_ALL); names.add(saved || Tg.isChannel(c) || (c != null && Tg.isGroup(c)) ? "Удалить" : "Удалить у всех"); }
                if (me && !saved) { ids.add(A_DEL_ME); names.add("Удалить только у меня"); }
                else if (me && saved && !all) { ids.add(A_DEL_ME); names.add("Удалить"); } // в «Избранном» TDLib разрешает только так
                if (ids.isEmpty()) { view.showSnack("Это сообщение удалить нельзя"); return; }
                ids.add(A_NO); names.add("Отмена");
                view.sheet = sheet(SHEET_DELETE, "Удалить сообщение?", ids, names);
                view.invalidate();
            }
        });
    }

    private void pickChat(int mode, String title) {
        pickMode = mode;
        List<TdApi.Chat> l = tg.list(false);
        int n = Math.min(l.size(), 200);
        MainView.Sheet s = new MainView.Sheet();
        s.kind = SHEET_PICK;
        s.title = title;
        s.ids = new int[n];
        s.keys = new long[n];
        s.main = new String[n];
        for (int k = 0; k < n; k++) {
            s.ids[k] = k;
            s.keys[k] = l.get(k).id;
            s.main[k] = tg.chatTitle(l.get(k).id);
        }
        view.sheet = s;
    }

    private void contactsSheet() {
        tg.send(new TdApi.GetContacts(), new Tg.Cb() {
            @Override
            public void on(TdApi.Object o) {
                if (!(o instanceof TdApi.Users)) { view.showSnack(Tg.error(o)); return; }
                long[] uids = ((TdApi.Users) o).userIds;
                final ArrayList<Long> list = new ArrayList<>();
                for (long u : uids) list.add(u);
                Collections.sort(list, new Comparator<Long>() {
                    @Override
                    public int compare(Long a, Long b) {
                        return tg.userName(a).compareToIgnoreCase(tg.userName(b));
                    }
                });
                MainView.Sheet s = new MainView.Sheet();
                s.kind = SHEET_CONTACTS;
                s.title = "Контакты";
                int n = list.size();
                s.ids = new int[n];
                s.keys = new long[n];
                s.main = new String[n];
                for (int k = 0; k < n; k++) {
                    s.ids[k] = k;
                    s.keys[k] = list.get(k);
                    s.main[k] = tg.userName(list.get(k));
                }
                view.sheet = s;
                view.invalidate();
            }
        });
    }

    private void aboutSheet() {
        vpnCtxIndex = -1;
        List<String> lines = new ArrayList<>();
        lines.add("KeyGram " + tg.appVersion());
        lines.add("TDLib " + tg.version + " (модуль Telegram X)");
        if (Vpn.ENABLED) lines.add(vpn.coreVersion());
        lines.add(tg.testKeys() ? "Ключи API: тестовые TDLib" : "Ключи API: свои");
        if (tg.myId != 0) {
            TdApi.User me = tg.users.get(tg.myId);
            lines.add("Аккаунт: " + tg.userName(tg.myId));
            if (me != null && me.phoneNumber != null && !me.phoneNumber.isEmpty()) lines.add("+" + me.phoneNumber);
        }
        List<Integer> ids = new ArrayList<>();
        for (int k = 0; k < lines.size(); k++) ids.add(k);
        view.sheet = sheet(SHEET_INFO, "О программе", ids, lines);
    }

    private void openMenu(int selId) {
        vpnCtxIndex = -1;
        boolean login = view.screen == MainView.LOGIN;
        boolean vpnScreen = view.screen == MainView.VPN;
        List<Integer> ids = new ArrayList<>();
        if (vpnScreen) {
            if (view.vpnOnboarding) ids.add(M_VPN_NEXT);
            if (vpn.serverCount() > 0) ids.add(M_VPN_TOGGLE);
            ids.add(M_VPN_SCAN);
            if (vpn.serverCount() > 0) ids.add(M_VPN_SERVERS);
            if (vpn.subCount() > 0) ids.add(M_VPN_UPDATE);
            if (vpn.state() == Vpn.ON) ids.add(M_VPN_TEST);
            ids.add(M_VPN_PASTE);
            ids.add(M_VPN_LOG);
            ids.add(M_PROXY);
            ids.add(M_COLOR);
            ids.add(M_THEME);
            ids.add(M_FONT);
            ids.add(M_ABOUT);
            if (view.vpnOnboarding) ids.add(M_EXIT);
        } else if (login) {
            if (Vpn.ENABLED) ids.add(M_VPN);
            ids.add(view.login == MainView.L_QR ? M_PHONE : M_QR);
            ids.add(M_PROXY);
            ids.add(M_THEME);
            ids.add(M_FONT);
            ids.add(M_ABOUT);
            ids.add(M_EXIT);
        } else {
            ids.add(M_SAVED);
            ids.add(M_ARCHIVE);
            ids.add(M_CONTACTS);
            if (Vpn.ENABLED) ids.add(M_VPN);
            ids.add(M_NOTIFY);
            if (prefs.notify) { ids.add(M_SOUND); ids.add(M_VIBRATE); }
            ids.add(M_PROXY);
            ids.add(M_COLOR);
            ids.add(M_THEME);
            ids.add(M_FONT);
            ids.add(M_ABOUT);
            ids.add(M_LOGOUT);
            ids.add(M_EXIT);
        }
        MainView.Sheet s = new MainView.Sheet();
        s.kind = SHEET_MENU;
        s.title = vpnScreen ? "VPN · меню" : "Меню";
        int n = ids.size();
        s.ids = new int[n];
        s.main = new String[n];
        s.value = new String[n];
        s.adjust = new boolean[n];
        for (int k = 0; k < n; k++) {
            int id = ids.get(k);
            s.ids[k] = id;
            if (id == selId) s.sel = k;
            switch (id) {
                case M_ARCHIVE: s.main[k] = view.archive ? "Все чаты" : "Архив"; break;
                case M_CONTACTS: s.main[k] = "Контакты"; break;
                case M_SAVED: s.main[k] = "Избранное"; break;
                case M_VPN: s.main[k] = "VPN / Прокси"; s.value[k] = vpn.state() == Vpn.ON ? "Вкл" : null; break;
                case M_VPN_NEXT: s.main[k] = "К входу в Telegram"; break;
                case M_VPN_TOGGLE: s.main[k] = vpn.state() == Vpn.OFF ? "Включить прокси" : "Выключить прокси"; break;
                case M_VPN_SCAN: s.main[k] = "Сканировать QR"; break;
                case M_VPN_SERVERS: s.main[k] = "Серверы"; s.value[k] = String.valueOf(vpn.serverCount()); break;
                case M_VPN_UPDATE: s.main[k] = "Обновить подписки"; s.value[k] = String.valueOf(vpn.subCount()); break;
                case M_VPN_TEST: s.main[k] = "Проверить связь"; break;
                case M_VPN_PASTE: s.main[k] = "Вставить из буфера"; break;
                case M_VPN_LOG: s.main[k] = "Журнал Xray"; break;
                case M_NOTIFY: s.main[k] = "Уведомления"; s.value[k] = prefs.notify ? "Вкл" : "Выкл"; break;
                case M_SOUND: s.main[k] = "Звук"; s.value[k] = prefs.sound ? "Вкл" : "Выкл"; break;
                case M_VIBRATE: s.main[k] = "Вибрация"; s.value[k] = prefs.vibrate ? "Вкл" : "Выкл"; break;
                case M_PROXY: s.main[k] = Vpn.ENABLED ? "Прокси Telegram" : "Прокси"; break;
                case M_COLOR: s.main[k] = "Цвет"; s.value[k] = ThemeColors.SEED_NAMES[prefs.seed]; break;
                case M_THEME: s.main[k] = "Тема"; s.value[k] = prefs.dark ? "Тёмная" : "Светлая"; break;
                case M_FONT: s.main[k] = "Шрифт"; s.value[k] = Math.round(Prefs.FONT[prefs.font] * 100) + " %"; break;
                case M_ABOUT: s.main[k] = "О программе"; break;
                case M_LOGOUT: s.main[k] = "Выйти из аккаунта"; break;
                case M_EXIT: s.main[k] = "Выход"; break;
                case M_QR: s.main[k] = "Вход по QR-коду"; break;
                case M_PHONE: s.main[k] = "Вход по номеру"; break;
            }
            s.adjust[k] = id == M_NOTIFY || id == M_SOUND || id == M_VIBRATE || id == M_COLOR || id == M_THEME || id == M_FONT;
        }
        view.sheet = s;
    }

    private void sheetKeyDown(int code, KeyEvent e) {
        MainView.Sheet s = view.sheet;
        int n = s.size();
        boolean first = e.getRepeatCount() == 0;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (n > 0) s.sel = first ? (s.sel + n - 1) % n : Math.max(0, s.sel - 1);
                return;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (n > 0) s.sel = first ? (s.sel + 1) % n : Math.min(n - 1, s.sel + 1);
                return;
            case KeyEvent.KEYCODE_STAR:
                s.sel = Math.max(0, s.sel - 6);
                return;
            case KeyEvent.KEYCODE_POUND:
                s.sel = Math.min(Math.max(0, n - 1), s.sel + 6);
                return;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (s.kind == SHEET_MENU && first) adjust(s.ids[s.sel], code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                return;
        }
        if (!first || !isDigit(code) || s.kind == SHEET_INFO || s.kind == SHEET_PICK || s.kind == SHEET_CONTACTS
                || s.kind == SHEET_VPN_SERVERS) return;
        if (code != KeyEvent.KEYCODE_0 && code - KeyEvent.KEYCODE_1 < n) {
            s.sel = code - KeyEvent.KEYCODE_1;
            selectSheet(s);
        }
    }

    private void toggleMute(TdApi.Chat c) {
        boolean m = tg.muted(c);
        TdApi.ChatNotificationSettings ns = c.notificationSettings != null ? c.notificationSettings : new TdApi.ChatNotificationSettings();
        TdApi.ChatNotificationSettings n = new TdApi.ChatNotificationSettings();
        n.useDefaultMuteFor = false;
        n.muteFor = m ? 0 : Integer.MAX_VALUE;
        n.useDefaultSound = ns.useDefaultSound;
        n.soundId = ns.soundId;
        n.useDefaultShowPreview = ns.useDefaultShowPreview;
        n.showPreview = ns.showPreview;
        n.useDefaultMuteStories = ns.useDefaultMuteStories;
        n.muteStories = ns.muteStories;
        n.useDefaultStorySound = ns.useDefaultStorySound;
        n.storySoundId = ns.storySoundId;
        n.useDefaultShowStoryPoster = ns.useDefaultShowStoryPoster;
        n.showStoryPoster = ns.showStoryPoster;
        n.useDefaultDisablePinnedMessageNotifications = ns.useDefaultDisablePinnedMessageNotifications;
        n.disablePinnedMessageNotifications = ns.disablePinnedMessageNotifications;
        n.useDefaultDisableMentionNotifications = ns.useDefaultDisableMentionNotifications;
        n.disableMentionNotifications = ns.disableMentionNotifications;
        tg.send(new TdApi.SetChatNotificationSettings(c.id, n), new Tg.Cb() {
            @Override
            public void on(TdApi.Object o) {
                String e = Tg.error(o);
                view.showSnack(e != null ? e : m ? "Уведомления включены" : "Уведомления выключены");
            }
        });
    }

    private void selectSheet(MainView.Sheet s) {
        if (s.size() == 0) { view.sheet = null; return; }
        int id = s.ids[s.sel];
        switch (s.kind) {
            case SHEET_INFO:
                if (vpnCtxIndex >= 0) openVpnServers(vpnCtxIndex);
                else view.sheet = null;
                return;
            case SHEET_CONFIRM:
                view.sheet = null;
                if (id != A_YES) {
                    if (confirmAction == CONFIRM_VPN_DEL && vpnCtxIndex >= 0) openVpnServers(vpnCtxIndex);
                    return;
                }
                if (confirmAction == CONFIRM_LOGOUT) tg.send(new TdApi.LogOut());
                else if (confirmAction == CONFIRM_PROXY && pendingProxy != null) addProxy(pendingProxy);
                else if (confirmAction == CONFIRM_VPN_DEL && vpnCtxIndex >= 0 && vpnCtxIndex < vpn.serverCount()) {
                    int idx = vpnCtxIndex;
                    vpn.removeServer(idx);
                    syncVpnView();
                    if (vpn.serverCount() == 0) vpnCtxIndex = -1;
                    else openVpnServers(Math.min(idx, vpn.serverCount() - 1));
                }
                return;
            case SHEET_VPN_SERVERS:
                view.sheet = null;
                vpnSelect(s.sel);
                return;
            case SHEET_VPN_CTX:
                switch (id) {
                    case A_VPN_USE: {
                        int idx = vpnCtxIndex;
                        view.sheet = null;
                        vpnCtxIndex = -1;
                        vpnSelect(idx);
                        break;
                    }
                    case A_VPN_INFO: openVpnServerInfo(vpnCtxIndex); break;
                    case A_VPN_DEL:
                        confirm(CONFIRM_VPN_DEL, "Удалить «" + vpn.serverName(vpnCtxIndex) + "»?", "Удалить");
                        break;
                }
                return;
            case SHEET_CHAT:
            case SHEET_CHATMENU: {
                view.sheet = null;
                TdApi.Chat c = sheetChat;
                if (c == null) return;
                switch (id) {
                    case A_OPEN: openChat(c.id); break;
                    case A_WRITE: openInput(IN_MSG, view.draft == null ? "" : view.draft); break;
                    case A_SEND_PHOTO: pickPhoto(); break;
                    case A_SEND_NOTE: recordNote(); break;
                    case A_READ:
                        if (s.kind == SHEET_CHATMENU) tg.send(new TdApi.ReadAllChatMentions(c.id));
                        else {
                            if (c.isMarkedAsUnread) tg.send(new TdApi.ToggleChatIsMarkedAsUnread(c.id, false));
                            if (c.lastMessage != null) {
                                TdApi.ViewMessages v = new TdApi.ViewMessages();
                                v.chatId = c.id;
                                v.messageIds = new long[]{c.lastMessage.id};
                                v.source = new TdApi.MessageSourceChatList();
                                v.forceRead = true;
                                tg.send(v);
                            }
                            tg.send(new TdApi.ReadAllChatMentions(c.id));
                        }
                        break;
                    case A_UNREAD: tg.send(new TdApi.ToggleChatIsMarkedAsUnread(c.id, true)); break;
                    case A_MUTE: toggleMute(c); break;
                    case A_TOP: view.threadEdge(false); loadHistory(false); break;
                    case A_BOTTOM: view.threadEdge(true); break;
                }
                return;
            }
            case SHEET_MSG: {
                view.sheet = null;
                TdApi.Message m = sheetMsg;
                if (m == null) return;
                switch (id) {
                    case A_RETRY: tg.send(new TdApi.ResendMessages(m.chatId, new long[]{m.id}, null, 0)); break;
                    case A_REPLY:
                        replyTo = m.id;
                        view.replyLine = tg.senderName(m.senderId) + ": " + Content.preview(tg, m);
                        openInput(IN_MSG, view.draft == null ? "" : view.draft);
                        break;
                    case A_PHOTO: openPhoto(m); break;
                    case A_PLAY: play(m); break;
                    case A_LINK:
                        if (sheetLinks.size() == 1) openLink(sheetLinks.get(0));
                        else {
                            List<Integer> ids = new ArrayList<>();
                            for (int k = 0; k < sheetLinks.size(); k++) ids.add(k);
                            view.sheet = sheet(SHEET_LINKS, "Ссылки", ids, sheetLinks);
                        }
                        break;
                    case A_COPY:
                        ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("tg", Content.text(m.content)));
                        view.showSnack("Текст скопирован");
                        break;
                    case A_SAVE: saveFile(m); break;
                    case A_FORWARD: pickChat(PICK_FORWARD, "Переслать в чат"); break;
                    case A_DELETE: deleteSheet(m); break;
                }
                return;
            }
            case SHEET_DELETE: {
                view.sheet = null;
                TdApi.Message m = sheetMsg;
                if (m == null || id == A_NO) return;
                tg.send(new TdApi.DeleteMessages(m.chatId, new long[]{m.id}, id == A_DEL_ALL), new Tg.Cb() {
                    @Override
                    public void on(TdApi.Object o) {
                        String e = Tg.error(o);
                        view.showSnack(e != null ? e : "Удалено");
                    }
                });
                return;
            }
            case SHEET_LINKS:
                view.sheet = null;
                if (id < sheetLinks.size()) openLink(sheetLinks.get(id));
                return;
            case SHEET_PICK: {
                view.sheet = null;
                long to = s.keys[s.sel];
                if (pickMode == PICK_FORWARD && sheetMsg != null) {
                    TdApi.ForwardMessages f = new TdApi.ForwardMessages();
                    f.chatId = to;
                    f.fromChatId = sheetMsg.chatId;
                    f.messageIds = new long[]{sheetMsg.id};
                    tg.send(f, new Tg.Cb() {
                        @Override
                        public void on(TdApi.Object o) {
                            String e = Tg.error(o);
                            view.showSnack(e != null ? e : "Переслано");
                        }
                    });
                } else if (pickMode == PICK_SHARE && shareText != null) {
                    sendText(to, shareText, false, true);
                    shareText = null;
                    openChat(to);
                }
                return;
            }
            case SHEET_CONTACTS: {
                view.sheet = null;
                tg.send(new TdApi.CreatePrivateChat(s.keys[s.sel], false), new Tg.Cb() {
                    @Override
                    public void on(TdApi.Object o) {
                        if (o instanceof TdApi.Chat) openChat(((TdApi.Chat) o).id);
                        else view.showSnack(Tg.error(o));
                    }
                });
                return;
            }
            case SHEET_PROXY: {
                if (id == A_NOPROXY) {
                    view.sheet = null;
                    vpn.onExternalProxySelected();
                    tg.send(new TdApi.DisableProxy());
                    view.showSnack("Прокси выключен");
                } else if (id == A_PASTE) {
                    view.sheet = null;
                    ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    ClipData cd = cm.getPrimaryClip();
                    CharSequence t = cd != null && cd.getItemCount() > 0 ? cd.getItemAt(0).coerceToText(this) : null;
                    if (t == null || t.length() == 0) view.showSnack("Буфер обмена пуст");
                    else if (Vpn.ENABLED && vpn.looksLikeVpn(t.toString())) vpn.importText(t.toString(), vpnAsyncCb);
                    else addProxyText(t.toString());
                } else if (id == A_TYPE) {
                    view.sheet = null;
                    openInput(IN_PROXY, "");
                } else if (id >= 1000 && id - 1000 < proxies.length) {
                    TdApi.AddedProxy p = proxies[id - 1000];
                    sheetProxyId = p.id;
                    List<Integer> ids = new ArrayList<>();
                    List<String> names = new ArrayList<>();
                    if (!p.isEnabled) { ids.add(A_ENABLE); names.add("Включить"); }
                    ids.add(A_REMOVE); names.add("Удалить");
                    ids.add(A_NO); names.add("Отмена");
                    view.sheet = sheet(SHEET_PROXY_ITEM, proxyName(p.proxy), ids, names);
                }
                return;
            }
            case SHEET_PROXY_ITEM:
                view.sheet = null;
                if (id == A_ENABLE) { vpn.onExternalProxySelected(); tg.send(new TdApi.EnableProxy(sheetProxyId)); view.showSnack("Прокси включён"); }
                else if (id == A_REMOVE) { tg.send(new TdApi.RemoveProxy(sheetProxyId)); view.showSnack("Прокси удалён"); }
                return;
        }
        // главное меню
        switch (id) {
            case M_VPN: view.sheet = null; openVpn(false); break;
            case M_VPN_NEXT: view.sheet = null; finishVpnOnboarding(); break;
            case M_VPN_TOGGLE:
                view.sheet = null;
                if (vpn.state() == Vpn.OFF) vpn.startCurrent();
                else { h.removeCallbacks(vpnRestart); vpn.stopUser(); }
                break;
            case M_VPN_SCAN: view.sheet = null; scanQr(); break;
            case M_VPN_SERVERS: openVpnServers(-1); break;
            case M_VPN_UPDATE: view.sheet = null; vpn.updateSubs(vpnAsyncCb); break;
            case M_VPN_TEST: view.sheet = null; vpn.test(); break;
            case M_VPN_PASTE: {
                view.sheet = null;
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                ClipData cd = cm.getPrimaryClip();
                CharSequence t = cd != null && cd.getItemCount() > 0 ? cd.getItemAt(0).coerceToText(this) : null;
                if (t == null || t.length() == 0) view.showSnack("Буфер обмена пуст");
                else vpn.importText(t.toString(), vpnAsyncCb);
                break;
            }
            case M_VPN_LOG: openVpnLog(); break;
            case M_ARCHIVE: view.sheet = null; showList(!view.archive); break;
            case M_CONTACTS: view.sheet = null; contactsSheet(); break;
            case M_SAVED:
                view.sheet = null;
                if (tg.myId == 0) break;
                tg.send(new TdApi.CreatePrivateChat(tg.myId, false), new Tg.Cb() {
                    @Override
                    public void on(TdApi.Object o) {
                        if (o instanceof TdApi.Chat) openChat(((TdApi.Chat) o).id);
                        else view.showSnack(Tg.error(o));
                    }
                });
                break;
            case M_PROXY: view.sheet = null; proxySheet(); break;
            case M_ABOUT: aboutSheet(); break;
            case M_LOGOUT: confirm(CONFIRM_LOGOUT, "Выйти из аккаунта?", "Выйти"); break;
            case M_EXIT: view.sheet = null; finish(); break;
            case M_QR: view.sheet = null; requestQr(); break;
            case M_PHONE: view.sheet = null; tg.send(new TdApi.LogOut()); break;
            default: adjust(id, 1);
        }
    }

    private void adjust(int id, int dir) {
        switch (id) {
            case M_NOTIFY:
                prefs.notify = !prefs.notify;
                prefs.save();
                tg.applyNotifyOptions();
                if (!prefs.notify) tg.notifier.clearAll();
                TgService.sync(this);
                break;
            case M_SOUND: prefs.sound = !prefs.sound; break;
            case M_VIBRATE: prefs.vibrate = !prefs.vibrate; break;
            case M_COLOR:
                prefs.seed = (prefs.seed + dir + ThemeColors.SEEDS.length) % ThemeColors.SEEDS.length;
                applyTheme();
                break;
            case M_THEME:
                prefs.dark = !prefs.dark;
                applyTheme();
                break;
            case M_FONT:
                prefs.font = Math.max(0, Math.min(Prefs.FONT.length - 1, prefs.font + dir));
                view.setFontScale(Prefs.FONT[prefs.font]);
                break;
            default:
                return;
        }
        prefs.save();
        openMenu(id);
    }
}
