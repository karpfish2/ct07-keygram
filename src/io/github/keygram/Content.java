package io.github.keygram;

import org.drinkless.tdlib.TdApi;

import java.util.ArrayList;
import java.util.List;

/** Текст и подписи сообщений по типу содержимого (по образцу TD.java из Telegram X, упрощённо). */
final class Content {
    private Content() {}

    static String dur(int s) {
        return s / 60 + ":" + Fmt.two(s % 60);
    }

    static TdApi.FormattedText caption(TdApi.MessageContent c) {
        if (c == null) return null;
        switch (c.getConstructor()) {
            case TdApi.MessageText.CONSTRUCTOR: return ((TdApi.MessageText) c).text;
            case TdApi.MessagePhoto.CONSTRUCTOR: return ((TdApi.MessagePhoto) c).caption;
            case TdApi.MessageVideo.CONSTRUCTOR: return ((TdApi.MessageVideo) c).caption;
            case TdApi.MessageAnimation.CONSTRUCTOR: return ((TdApi.MessageAnimation) c).caption;
            case TdApi.MessageDocument.CONSTRUCTOR: return ((TdApi.MessageDocument) c).caption;
            case TdApi.MessageAudio.CONSTRUCTOR: return ((TdApi.MessageAudio) c).caption;
            case TdApi.MessageVoiceNote.CONSTRUCTOR: return ((TdApi.MessageVoiceNote) c).caption;
        }
        return null;
    }

    static String text(TdApi.MessageContent c) {
        TdApi.FormattedText t = caption(c);
        return t == null || t.text == null ? "" : t.text;
    }

    /** Подпись нетекстового содержимого («Фото», «Голосовое 0:12»…) или null для текста. */
    static String label(Tg tg, TdApi.MessageContent c) {
        if (c == null) return "Сообщение";
        switch (c.getConstructor()) {
            case TdApi.MessageText.CONSTRUCTOR: return null;
            case TdApi.MessagePhoto.CONSTRUCTOR: return "Фото";
            case TdApi.MessageExpiredPhoto.CONSTRUCTOR: return "Фото (исчезло)";
            case TdApi.MessageSticker.CONSTRUCTOR: {
                String e = ((TdApi.MessageSticker) c).sticker.emoji;
                return (e == null || e.isEmpty() ? "" : e + " ") + "Стикер";
            }
            case TdApi.MessageAnimatedEmoji.CONSTRUCTOR: return ((TdApi.MessageAnimatedEmoji) c).emoji;
            case TdApi.MessageDice.CONSTRUCTOR: return ((TdApi.MessageDice) c).emoji + " " + ((TdApi.MessageDice) c).value;
            case TdApi.MessageVoiceNote.CONSTRUCTOR: return "Голосовое " + dur(((TdApi.MessageVoiceNote) c).voiceNote.duration);
            case TdApi.MessageVideoNote.CONSTRUCTOR: return "Видеосообщение " + dur(((TdApi.MessageVideoNote) c).videoNote.duration);
            case TdApi.MessageVideo.CONSTRUCTOR: return "Видео " + dur(((TdApi.MessageVideo) c).video.duration);
            case TdApi.MessageAnimation.CONSTRUCTOR: return "GIF";
            case TdApi.MessageAudio.CONSTRUCTOR: {
                TdApi.Audio a = ((TdApi.MessageAudio) c).audio;
                String n = (a.performer == null || a.performer.isEmpty() ? "" : a.performer + " — ") + (a.title == null || a.title.isEmpty() ? a.fileName : a.title);
                return "Музыка: " + n;
            }
            case TdApi.MessageDocument.CONSTRUCTOR: return "Файл: " + ((TdApi.MessageDocument) c).document.fileName;
            case TdApi.MessageContact.CONSTRUCTOR: {
                TdApi.Contact ct = ((TdApi.MessageContact) c).contact;
                return "Контакт: " + (ct.firstName + " " + ct.lastName).trim() + (ct.phoneNumber.isEmpty() ? "" : ", +" + ct.phoneNumber);
            }
            case TdApi.MessageLocation.CONSTRUCTOR: return "Геопозиция";
            case TdApi.MessageVenue.CONSTRUCTOR: return "Место: " + ((TdApi.MessageVenue) c).venue.title;
            case TdApi.MessagePoll.CONSTRUCTOR: return "Опрос: " + ((TdApi.MessagePoll) c).poll.question.text;
            case TdApi.MessageCall.CONSTRUCTOR: {
                TdApi.MessageCall m = (TdApi.MessageCall) c;
                return (m.isVideo ? "Видеозвонок" : "Звонок") + (m.duration > 0 ? " " + dur(m.duration) : "");
            }
            case TdApi.MessageStory.CONSTRUCTOR: return "История";
            case TdApi.MessageGame.CONSTRUCTOR: return "Игра";
            case TdApi.MessageInvoice.CONSTRUCTOR: return "Счёт";
            case TdApi.MessagePaidMedia.CONSTRUCTOR: return "Платное медиа";
            case TdApi.MessageGiveaway.CONSTRUCTOR: return "Розыгрыш";
            case TdApi.MessageGift.CONSTRUCTOR: return "Подарок";
            case TdApi.MessageUnsupported.CONSTRUCTOR: return "Сообщение не поддерживается";
        }
        return null;
    }

    /** Служебное сообщение («X вступил в группу») или null. */
    static String service(Tg tg, TdApi.Message m) {
        TdApi.MessageContent c = m.content;
        String who = tg.senderName(m.senderId);
        switch (c.getConstructor()) {
            case TdApi.MessageChatAddMembers.CONSTRUCTOR: {
                long[] ids = ((TdApi.MessageChatAddMembers) c).memberUserIds;
                if (ids.length == 1 && m.senderId instanceof TdApi.MessageSenderUser
                        && ((TdApi.MessageSenderUser) m.senderId).userId == ids[0]) return who + " вступил(а) в группу";
                StringBuilder sb = new StringBuilder();
                for (long id : ids) {
                    if (sb.length() > 0) sb.append(", ");
                    sb.append(tg.userName(id));
                }
                return who + " добавил(а) " + sb;
            }
            case TdApi.MessageChatJoinByLink.CONSTRUCTOR:
            case TdApi.MessageChatJoinByRequest.CONSTRUCTOR: return who + " вступил(а) по ссылке";
            case TdApi.MessageChatDeleteMember.CONSTRUCTOR: {
                long id = ((TdApi.MessageChatDeleteMember) c).userId;
                if (m.senderId instanceof TdApi.MessageSenderUser && ((TdApi.MessageSenderUser) m.senderId).userId == id) return who + " покинул(а) группу";
                return who + " удалил(а) " + tg.userName(id);
            }
            case TdApi.MessageChatChangeTitle.CONSTRUCTOR: return who + " изменил(а) название: «" + ((TdApi.MessageChatChangeTitle) c).title + "»";
            case TdApi.MessageChatChangePhoto.CONSTRUCTOR: return who + " изменил(а) фото группы";
            case TdApi.MessageChatDeletePhoto.CONSTRUCTOR: return who + " удалил(а) фото группы";
            case TdApi.MessageBasicGroupChatCreate.CONSTRUCTOR:
            case TdApi.MessageSupergroupChatCreate.CONSTRUCTOR: return who + " создал(а) группу";
            case TdApi.MessagePinMessage.CONSTRUCTOR: return who + " закрепил(а) сообщение";
            case TdApi.MessageScreenshotTaken.CONSTRUCTOR: return who + " сделал(а) скриншот";
            case TdApi.MessageContactRegistered.CONSTRUCTOR: return who + " теперь в Telegram";
            case TdApi.MessageChatUpgradeTo.CONSTRUCTOR:
            case TdApi.MessageChatUpgradeFrom.CONSTRUCTOR: return "Группа преобразована в супергруппу";
            case TdApi.MessageChatSetMessageAutoDeleteTime.CONSTRUCTOR: return "Изменён таймер автоудаления";
            case TdApi.MessageVideoChatStarted.CONSTRUCTOR: return "Видеочат начат";
            case TdApi.MessageVideoChatEnded.CONSTRUCTOR: return "Видеочат завершён";
            case TdApi.MessageForumTopicCreated.CONSTRUCTOR: return "Создана тема";
            case TdApi.MessageChatSetTheme.CONSTRUCTOR: return who + " изменил(а) тему чата";
            case TdApi.MessageChatSetBackground.CONSTRUCTOR: return who + " изменил(а) обои чата";
            case TdApi.MessageCustomServiceAction.CONSTRUCTOR: return ((TdApi.MessageCustomServiceAction) c).text;
            case TdApi.MessageBotWriteAccessAllowed.CONSTRUCTOR: return "Вы разрешили боту писать вам";
            case TdApi.MessageGiftedPremium.CONSTRUCTOR: return "Подарок: Telegram Premium";
            case TdApi.MessageGiftedStars.CONSTRUCTOR: return "Подарок: звёзды";
        }
        return null;
    }

    /** Одна строка для списка чатов и уведомлений: подпись + текст. */
    static String preview(Tg tg, TdApi.Message m) {
        if (m == null) return "";
        String s = service(tg, m);
        if (s != null) return s;
        String l = label(tg, m.content), t = text(m.content).replace('\n', ' ');
        if (l == null) return t;
        return t.isEmpty() ? l : l + ", " + t;
    }

    /** Ссылки в тексте: адреса как есть, скрытые ссылки (TextUrl), почта и упоминания. */
    static List<String> links(TdApi.MessageContent c) {
        List<String> out = new ArrayList<>();
        TdApi.FormattedText t = caption(c);
        if (t == null || t.entities == null) return out;
        for (TdApi.TextEntity e : t.entities) {
            String s = safeSub(t.text, e.offset, e.length);
            if (s == null) continue;
            switch (e.type.getConstructor()) {
                case TdApi.TextEntityTypeUrl.CONSTRUCTOR:
                    out.add(s.contains("://") ? s : "http://" + s);
                    break;
                case TdApi.TextEntityTypeTextUrl.CONSTRUCTOR:
                    out.add(((TdApi.TextEntityTypeTextUrl) e.type).url);
                    break;
                case TdApi.TextEntityTypeEmailAddress.CONSTRUCTOR:
                    out.add("mailto:" + s);
                    break;
                case TdApi.TextEntityTypeMention.CONSTRUCTOR:
                    out.add("https://t.me/" + s.substring(1));
                    break;
                case TdApi.TextEntityTypePhoneNumber.CONSTRUCTOR:
                    out.add("tel:" + s);
                    break;
            }
        }
        return out;
    }

    /** offset/length у TDLib — в UTF-16, как и у String в Java. */
    static String safeSub(String s, int off, int len) {
        if (s == null || off < 0 || len <= 0 || off + len > s.length()) return null;
        return s.substring(off, off + len);
    }

    /** Фото: наибольший размер не больше maxSide (для просмотра) или наименьший не меньше minSide (для пузыря). */
    static TdApi.PhotoSize size(TdApi.Photo p, int minSide) {
        if (p == null || p.sizes == null || p.sizes.length == 0) return null;
        TdApi.PhotoSize best = null;
        for (TdApi.PhotoSize s : p.sizes) {
            if (Math.max(s.width, s.height) >= minSide && (best == null || s.width < best.width)) best = s;
        }
        if (best != null) return best;
        best = p.sizes[0];
        for (TdApi.PhotoSize s : p.sizes) if (s.width > best.width) best = s;
        return best;
    }

    /** Картинка стикера, которую умеет декодировать Android 6: сам WebP или превью WebP/JPEG. */
    static TdApi.File stickerFile(TdApi.Sticker s) {
        if (s.format instanceof TdApi.StickerFormatWebp) return s.sticker;
        if (s.thumbnail != null && (s.thumbnail.format instanceof TdApi.ThumbnailFormatWebp
                || s.thumbnail.format instanceof TdApi.ThumbnailFormatJpeg)) return s.thumbnail.file;
        return null;
    }

    static String forwardFrom(Tg tg, TdApi.MessageForwardInfo f) {
        if (f == null || f.origin == null) return null;
        TdApi.MessageOrigin o = f.origin;
        switch (o.getConstructor()) {
            case TdApi.MessageOriginUser.CONSTRUCTOR: return tg.userName(((TdApi.MessageOriginUser) o).senderUserId);
            case TdApi.MessageOriginHiddenUser.CONSTRUCTOR: return ((TdApi.MessageOriginHiddenUser) o).senderName;
            case TdApi.MessageOriginChat.CONSTRUCTOR: return tg.chatTitle(((TdApi.MessageOriginChat) o).senderChatId);
            case TdApi.MessageOriginChannel.CONSTRUCTOR: return tg.chatTitle(((TdApi.MessageOriginChannel) o).chatId);
        }
        return null;
    }
}
