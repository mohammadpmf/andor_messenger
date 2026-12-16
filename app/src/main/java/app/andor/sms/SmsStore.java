package app.andor.sms;

import android.app.role.RoleManager;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;
import android.os.Build;
import android.provider.Telephony;
import android.telephony.PhoneNumberUtils;
import android.util.Log;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static android.provider.Telephony.Sms.*;

final class SmsStore {
    private static final String[] COLUMNS = {_ID, THREAD_ID, ADDRESS, BODY, DATE, TYPE, READ, SUBSCRIPTION_ID};
    private static final String NEWEST = DATE + " DESC, " + _ID + " DESC";
    private static final Object INBOX_LOCK = new Object();
    private static LocalDb local;

    record Message(long id, long thread, String address, String body, long date, int type,
                   int unreadCount, boolean manualUnread, int subscription, boolean pinned) {
        boolean unread() { return unreadCount > 0 || manualUnread; }
    }

    record History(List<Message> messages, boolean hasOlder) {}

    private final ContentResolver resolver;
    private final LocalDb db;

    SmsStore(Context context) {
        resolver = context.getContentResolver();
        synchronized (SmsStore.class) {
            if (local == null) {
                local = new LocalDb(context.getApplicationContext());
            }
            db = local;
        }
    }

    static boolean isDefault(Context context) {
        if (Build.VERSION.SDK_INT >= 29) {
            RoleManager roles = context.getSystemService(RoleManager.class);
            return roles != null && roles.isRoleHeld(RoleManager.ROLE_SMS);
        }
        return context.getPackageName().equals(Telephony.Sms.getDefaultSmsPackage(context));
    }

    long receive(String from, String body, long networkTime, int subscription, int slot, boolean ad) {
        synchronized (INBOX_LOCK) {
            long now = System.currentTimeMillis();
            ContentValues values = values(from, body, now, MESSAGE_TYPE_INBOX);
            values.put(DATE_SENT, networkTime);
            values.put(READ, ad ? 1 : 0);
            values.put(SEEN, ad ? 1 : 0);
            if (subscription >= 0) {
                values.put(SUBSCRIPTION_ID, subscription);
            }
            long id = insert(values);
            if (ad) {
                saveAd(db.getWritableDatabase(), id, now);
            }
            if (slot >= 0) {
                ContentValues entry = new ContentValues();
                entry.put("sms_id", id);
                entry.put("received", now);
                entry.put("slot", slot);
                try {
                    db.getWritableDatabase().replaceOrThrow("received_sim", null, entry);
                } catch (SQLiteException error) {
                    Log.w("AndorSms", "Unable to save receiving SIM slot");
                }
            }
            return id;
        }
    }

    private static void saveAd(SQLiteDatabase database, long id, long date) {
        ContentValues entry = new ContentValues();
        entry.put("sms_id", id);
        entry.put("received", date);
        database.replaceOrThrow("ads", null, entry);
    }

    long outgoing(String to, String body, int parts, int subscription) {
        ContentValues values = values(to, body, System.currentTimeMillis(), MESSAGE_TYPE_OUTBOX);
        values.put(READ, 1);
        values.put(SEEN, 1);
        values.put(SUBSCRIPTION_ID, subscription);
        long id = insert(values);
        ContentValues state = new ContentValues();
        state.put("sms_id", id);
        state.put("remaining", parts);
        state.put("failed", 0);
        try {
            db.getWritableDatabase().insertOrThrow("sending", null, state);
        } catch (RuntimeException error) {
            updateType(id, MESSAGE_TYPE_FAILED);
            throw error;
        }
        return id;
    }

    void sentPart(long id, boolean success) {
        SQLiteDatabase database = db.getWritableDatabase();
        database.beginTransaction();
        try {
            int remaining;
            boolean failed;
            try (Cursor cursor = database.query("sending", new String[]{"remaining", "failed"},
                    "sms_id=?", args(id), null, null, null)) {
                if (!cursor.moveToFirst()) {
                    return;
                }
                remaining = cursor.getInt(0) - 1;
                failed = cursor.getInt(1) != 0 || !success;
            }
            if (remaining == 0) {
                updateType(id, failed ? MESSAGE_TYPE_FAILED : MESSAGE_TYPE_SENT);
                database.delete("sending", "sms_id=?", args(id));
            } else {
                ContentValues state = new ContentValues();
                state.put("remaining", remaining);
                state.put("failed", failed ? 1 : 0);
                database.update("sending", state, "sms_id=?", args(id));
            }
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
    }

    void failSend(long id) {
        updateType(id, MESSAGE_TYPE_FAILED);
        db.getWritableDatabase().delete("sending", "sms_id=?", args(id));
    }

    List<Message> conversations(boolean archived) {
        Map<Long, Long> archive = new HashMap<>();
        Map<Long, Long> manual = new HashMap<>();
        try (Cursor cursor = db.getReadableDatabase().query("archive", new String[]{"thread_id", "latest_sms_id"},
                null, null, null, null, null)) {
            while (cursor.moveToNext()) {
                archive.put(cursor.getLong(0), cursor.getLong(1));
            }
        }
        try (Cursor cursor = db.getReadableDatabase().query("manual_unread", new String[]{"thread_id", "sms_id"},
                null, null, null, null, null)) {
            while (cursor.moveToNext()) {
                manual.put(cursor.getLong(0), cursor.getLong(1));
            }
        }
        LinkedHashMap<Long, Message> latest = new LinkedHashMap<>();
        synchronized (INBOX_LOCK) {
            Set<Long> pinned = new HashSet<>();
            if (!archived) {
                try (Cursor cursor = db.getReadableDatabase().query("pinned", new String[]{"thread_id"},
                        null, null, null, null, null)) {
                    while (cursor.moveToNext()) {
                        pinned.add(cursor.getLong(0));
                    }
                }
            }
            Map<Long, Long> ads = advertising();
            try (Cursor cursor = resolver.query(CONTENT_URI, COLUMNS, null, null, NEWEST)) {
                while (cursor != null && cursor.moveToNext()) {
                    if (isAdvertising(cursor, ads)) {
                        continue;
                    }
                    long thread = cursor.getLong(1);
                    Message existing = latest.get(thread);
                    if (existing == null) {
                        Message message = readMessage(cursor);
                        latest.put(thread, new Message(message.id(), thread, message.address(), message.body(),
                                message.date(), message.type(), message.unreadCount(),
                                manual.containsKey(thread), message.subscription(), pinned.contains(thread)));
                    } else if (cursor.getInt(6) == 0 && existing.unreadCount() < 11) {
                        latest.put(thread, new Message(existing.id(), thread, existing.address(),
                                existing.body(), existing.date(), existing.type(),
                                existing.unreadCount() + 1, existing.manualUnread(), existing.subscription(),
                                existing.pinned()));
                    }
                }
            }
        }
        List<Message> result = new ArrayList<>();
        for (Message message : latest.values()) {
            if ((message.id() == archive.getOrDefault(message.thread(), -1L)) == archived) {
                result.add(message);
            }
        }
        if (!archived) {
            // The provider already orders each group by newest message.
            result.sort(Comparator.comparing(Message::pinned).reversed());
        }
        return result;
    }

    void setPinned(long thread, boolean pinned) {
        synchronized (INBOX_LOCK) {
            SQLiteDatabase database = db.getWritableDatabase();
            if (pinned) {
                ContentValues entry = new ContentValues();
                entry.put("thread_id", thread);
                database.replaceOrThrow("pinned", null, entry);
            } else {
                database.delete("pinned", "thread_id=?", args(thread));
            }
        }
    }

    int receivedSimSlot(Message message) {
        synchronized (INBOX_LOCK) {
            try (Cursor cursor = db.getReadableDatabase().query("received_sim", new String[]{"slot"},
                    "sms_id=? AND received=?", new String[]{Long.toString(message.id()), Long.toString(message.date())},
                    null, null, null)) {
                return cursor.moveToFirst() ? cursor.getInt(0) : -1;
            }
        }
    }

    void setArchived(Message message, boolean archived) {
        SQLiteDatabase database = db.getWritableDatabase();
        if (archived) {
            ContentValues row = new ContentValues();
            row.put("thread_id", message.thread());
            row.put("latest_sms_id", message.id());
            database.replaceOrThrow("archive", null, row);
        } else {
            database.delete("archive", "thread_id=?", args(message.thread()));
        }
    }

    List<Message> search(String query) {
        String normalized = searchText(query).trim();
        List<Message> result = new ArrayList<>();
        if (normalized.isEmpty()) {
            return result;
        }
        String digits = normalized.replaceAll("[ +()\\-]", "");
        boolean phone = digits.matches("[0-9]+");
        for (Message message : messages(null, null, false)) {
            String address = searchText(message.address());
            if (address.contains(normalized) || searchText(message.body()).contains(normalized)
                    || (phone && address.replaceAll("[ +()\\-]", "").contains(digits))) {
                result.add(message);
            }
        }
        return result;
    }

    private static String searchText(String value) {
        if (value == null) {
            return "";
        }
        return PhoneNumberUtils.replaceUnicodeDigits(Normalizer.normalize(value, Normalizer.Form.NFKC))
                .toLowerCase(Locale.ROOT).replace('ي', 'ی').replace('ى', 'ی').replace('ك', 'ک')
                .replace('\u200c', ' ').replace("\u200d", "")
                .replaceAll("\\p{M}", "");
    }

    List<Message> ads() {
        return messages(null, null, true);
    }

    List<Long> moveConversationToAds(long thread) {
        synchronized (INBOX_LOCK) {
            SQLiteDatabase database = db.getWritableDatabase();
            List<Long> moved = new ArrayList<>();
            database.beginTransaction();
            try (Cursor cursor = resolver.query(CONTENT_URI, new String[]{_ID, DATE},
                    THREAD_ID + "=?", args(thread), null)) {
                if (cursor == null) {
                    throw new IllegalStateException("SMS provider did not return the conversation");
                }
                Map<Long, Long> ads = advertising();
                while (cursor.moveToNext()) {
                    long id = cursor.getLong(0);
                    long date = cursor.getLong(1);
                    Long recordedDate = ads.get(id);
                    if (recordedDate == null || recordedDate != date) {
                        saveAd(database, id, date);
                        moved.add(id);
                    }
                }
                database.setTransactionSuccessful();
            } finally {
                database.endTransaction();
            }
            return moved;
        }
    }

    History history(long thread, int limit, long anchor) {
        synchronized (INBOX_LOCK) {
            Map<Long, Long> ads = advertising();
            List<Message> result = new ArrayList<>();
            boolean anchorFound = anchor < 0;
            try (Cursor cursor = resolver.query(CONTENT_URI, COLUMNS, THREAD_ID + "=?", args(thread), NEWEST)) {
                while (cursor != null && cursor.moveToNext()) {
                    if (isAdvertising(cursor, ads)) {
                        continue;
                    }
                    if (anchorFound && result.size() >= limit) {
                        return new History(result, true);
                    }
                    Message message = readMessage(cursor);
                    result.add(message);
                    anchorFound |= message.id() == anchor;
                }
            }
            return new History(result, false);
        }
    }

    long threadFor(long message) {
        try (Cursor cursor = resolver.query(uri(message), new String[]{THREAD_ID}, null, null, null)) {
            return cursor != null && cursor.moveToFirst() ? cursor.getLong(0) : -1;
        }
    }

    void markRead(long message) {
        ContentValues state = new ContentValues();
        state.put(READ, 1);
        state.put(SEEN, 1);
        resolver.update(uri(message), state, READ + "=0", null);
    }

    void setManualUnread(Message message) {
        ContentValues state = new ContentValues();
        state.put("thread_id", message.thread());
        state.put("sms_id", message.id());
        db.getWritableDatabase().replaceOrThrow("manual_unread", null, state);
    }

    List<Long> markConversationRead(long thread) {
        synchronized (INBOX_LOCK) {
            db.getWritableDatabase().delete("manual_unread", "thread_id=?", args(thread));
            Map<Long, Long> ads = advertising();
            List<Long> ids = new ArrayList<>();
            try (Cursor cursor = resolver.query(CONTENT_URI, new String[]{_ID, DATE},
                    THREAD_ID + "=? AND " + READ + "=0", args(thread), null)) {
                while (cursor != null && cursor.moveToNext()) {
                    long id = cursor.getLong(0);
                    Long adDate = ads.get(id);
                    if (adDate == null || adDate != cursor.getLong(1)) {
                        ids.add(id);
                    }
                }
            }
            for (long id : ids) {
                markRead(id);
            }
            return ids;
        }
    }

    void restoreAd(Message message) {
        synchronized (INBOX_LOCK) {
            db.getWritableDatabase().delete("ads", "sms_id=? AND received=?",
                    new String[]{Long.toString(message.id()), Long.toString(message.date())});
            setArchived(message, false);
        }
    }

    void deleteMessage(Message message) {
        synchronized (INBOX_LOCK) {
            try (Cursor cursor = resolver.query(uri(message.id()), new String[]{THREAD_ID, DATE},
                    null, null, null)) {
                if (cursor == null || !cursor.moveToFirst()) {
                    return;
                }
                if (cursor.getLong(0) != message.thread() || cursor.getLong(1) != message.date()
                        || resolver.delete(uri(message.id()), null, null) == 0) {
                    throw new IllegalStateException("SMS provider did not delete the selected message");
                }
                clearMessageMetadata(message.id());
                preserveArchiveAfterDelete(message);
                try (Cursor remaining = resolver.query(CONTENT_URI, new String[]{_ID},
                        THREAD_ID + "=?", args(message.thread()), null)) {
                    if (remaining != null && !remaining.moveToFirst()) {
                        setPinned(message.thread(), false);
                    }
                }
            }
        }
    }

    List<Long> deleteConversation(long thread) {
        synchronized (INBOX_LOCK) {
            List<Long> ids = new ArrayList<>();
            try (Cursor cursor = resolver.query(CONTENT_URI, new String[]{_ID},
                    THREAD_ID + "=?", args(thread), null)) {
                while (cursor != null && cursor.moveToNext()) {
                    ids.add(cursor.getLong(0));
                }
            }
            int deleted = resolver.delete(ContentUris.withAppendedId(
                    Telephony.Sms.Conversations.CONTENT_URI, thread), null, null);
            if (deleted != ids.size()) {
                throw new IllegalStateException("SMS provider did not delete the complete conversation");
            }
            for (long id : ids) {
                clearMessageMetadata(id);
            }
            db.getWritableDatabase().delete("archive", "thread_id=?", args(thread));
            db.getWritableDatabase().delete("manual_unread", "thread_id=?", args(thread));
            setPinned(thread, false);
            return ids;
        }
    }

    private void preserveArchiveAfterDelete(Message message) {
        SQLiteDatabase database = db.getWritableDatabase();
        try (Cursor cursor = database.query("archive", new String[]{"latest_sms_id"},
                "thread_id=?", args(message.thread()), null, null, null)) {
            if (!cursor.moveToFirst() || cursor.getLong(0) != message.id()) {
                return;
            }
        }
        List<Message> remaining = history(message.thread(), 1, -1).messages();
        if (remaining.isEmpty()) {
            setArchived(message, false);
        } else {
            setArchived(remaining.get(0), true);
        }
    }

    private void clearMessageMetadata(long id) {
        SQLiteDatabase database = db.getWritableDatabase();
        database.delete("ads", "sms_id=?", args(id));
        database.delete("received_sim", "sms_id=?", args(id));
        database.delete("sending", "sms_id=?", args(id));
        database.delete("manual_unread", "sms_id=?", args(id));
    }

    private List<Message> messages(String selection, String[] arguments, boolean adsOnly) {
        synchronized (INBOX_LOCK) {
            Map<Long, Long> ads = advertising();
            List<Message> result = new ArrayList<>();
            try (Cursor cursor = resolver.query(CONTENT_URI, COLUMNS, selection, arguments, NEWEST)) {
                while (cursor != null && cursor.moveToNext()) {
                    if (isAdvertising(cursor, ads) == adsOnly) {
                        result.add(readMessage(cursor));
                    }
                }
            }
            return result;
        }
    }

    private Map<Long, Long> advertising() {
        Map<Long, Long> ads = new HashMap<>();
        try (Cursor cursor = db.getReadableDatabase().query("ads", new String[]{"sms_id", "received"},
                null, null, null, null, null)) {
            while (cursor.moveToNext()) {
                ads.put(cursor.getLong(0), cursor.getLong(1));
            }
        }
        return ads;
    }

    private static boolean isAdvertising(Cursor cursor, Map<Long, Long> ads) {
        Long received = ads.get(cursor.getLong(0));
        return received != null && received == cursor.getLong(4);
    }

    private static Message readMessage(Cursor cursor) {
        return new Message(cursor.getLong(0), cursor.getLong(1), cursor.getString(2),
                cursor.getString(3), cursor.getLong(4), cursor.getInt(5), cursor.getInt(6) == 0 ? 1 : 0, false,
                cursor.isNull(7) ? -1 : cursor.getInt(7), false);
    }

    private long insert(ContentValues values) {
        Uri inserted = resolver.insert(CONTENT_URI, values);
        if (inserted == null) {
            throw new IllegalStateException("SMS provider declined insert");
        }
        return ContentUris.parseId(inserted);
    }

    private void updateType(long id, int type) {
        ContentValues state = new ContentValues();
        state.put(TYPE, type);
        resolver.update(uri(id), state, null, null);
    }

    private static ContentValues values(String address, String body, long date, int type) {
        ContentValues values = new ContentValues();
        values.put(ADDRESS, address);
        values.put(BODY, body);
        values.put(DATE, date);
        values.put(TYPE, type);
        return values;
    }

    private static Uri uri(long id) {
        return ContentUris.withAppendedId(CONTENT_URI, id);
    }

    private static String[] args(long value) {
        return new String[]{Long.toString(value)};
    }

    private static final class LocalDb extends SQLiteOpenHelper {
        LocalDb(Context context) {
            super(context, "sms_metadata.db", null, 5);
        }

        @Override public void onCreate(SQLiteDatabase database) {
            database.execSQL("CREATE TABLE ads (sms_id INTEGER PRIMARY KEY, received INTEGER NOT NULL)");
            database.execSQL("CREATE TABLE sending (sms_id INTEGER PRIMARY KEY,"
                    + " remaining INTEGER NOT NULL, failed INTEGER NOT NULL)");
            createArchive(database);
            createManualUnread(database);
            createReceivedSim(database);
            createPinned(database);
        }

        @Override public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
            if (oldVersion < 2) {
                createArchive(database);
            }
            if (oldVersion < 3) {
                createManualUnread(database);
            }
            if (oldVersion < 4) {
                createReceivedSim(database);
            }
            if (oldVersion < 5) {
                createPinned(database);
            }
        }

        private static void createPinned(SQLiteDatabase database) {
            database.execSQL("CREATE TABLE pinned (thread_id INTEGER PRIMARY KEY)");
        }

        private static void createReceivedSim(SQLiteDatabase database) {
            database.execSQL("CREATE TABLE received_sim (sms_id INTEGER PRIMARY KEY,"
                    + " received INTEGER NOT NULL, slot INTEGER NOT NULL)");
        }

        private static void createManualUnread(SQLiteDatabase database) {
            database.execSQL("CREATE TABLE manual_unread (thread_id INTEGER PRIMARY KEY, sms_id INTEGER NOT NULL)");
        }

        private static void createArchive(SQLiteDatabase database) {
            database.execSQL("CREATE TABLE archive (thread_id INTEGER PRIMARY KEY, latest_sms_id INTEGER NOT NULL)");
        }
    }
}
