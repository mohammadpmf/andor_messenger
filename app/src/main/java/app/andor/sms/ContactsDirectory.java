package app.andor.sms;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.telephony.PhoneNumberUtils;
import android.telephony.TelephonyManager;
import android.content.Context;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class ContactsDirectory {
    record Entry(String name, String number, Uri photo) {}

    private final Map<String, Entry> byNumber = new HashMap<>();
    private final List<Entry> entries = new ArrayList<>();
    private final String country;

    ContactsDirectory(Context context) {
        TelephonyManager manager = context.getSystemService(TelephonyManager.class);
        String iso = manager == null ? "" : manager.getNetworkCountryIso();
        country = iso == null || iso.isEmpty() ? "IR" : iso.toUpperCase(Locale.ROOT);
    }

    static ContactsDirectory load(Context context) {
        ContactsDirectory directory = new ContactsDirectory(context);
        ContentResolver resolver = context.getContentResolver();
        Set<String> seen = new HashSet<>();
        try (Cursor cursor = resolver.query(Phone.CONTENT_URI, new String[]{Phone.CONTACT_ID,
                Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER, Phone.NORMALIZED_NUMBER, Phone.PHOTO_THUMBNAIL_URI},
                null, null, Phone.SORT_KEY_PRIMARY + " ASC")) {
            while (cursor != null && cursor.moveToNext()) {
                String number = cursor.getString(2);
                if (number == null || SmsSending.number(number).isEmpty()) {
                    continue;
                }
                String key = directory.key(number);
                if (!seen.add(cursor.getLong(0) + ":" + key)) {
                    continue;
                }
                String photo = cursor.getString(4);
                Entry entry = new Entry(cursor.getString(1), number, photo == null ? null : Uri.parse(photo));
                directory.entries.add(entry);
                directory.byNumber.putIfAbsent(key, entry);
                String normalized = cursor.getString(3);
                if (normalized != null && !normalized.isEmpty()) {
                    directory.byNumber.putIfAbsent(directory.key(normalized), entry);
                }
            }
        }
        return directory;
    }

    Entry lookup(String number) {
        return number == null ? null : byNumber.get(key(number));
    }

    List<Entry> entries() {
        return entries;
    }

    private String key(String number) {
        String dial = SmsSending.number(number);
        String international = PhoneNumberUtils.formatNumberToE164(dial, country);
        return international == null ? dial : international;
    }
}
