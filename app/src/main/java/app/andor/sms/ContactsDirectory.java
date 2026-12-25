package app.andor.sms;

import android.Manifest;
import android.content.ContentResolver;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.Contacts;
import android.provider.ContactsContract.PhoneLookup;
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
    record Entry(String name, String number, Uri photo, Uri lookupUri) {}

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
                Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER, Phone.NORMALIZED_NUMBER, Phone.PHOTO_THUMBNAIL_URI,
                Phone.LOOKUP_KEY},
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
                Uri lookup = Contacts.getLookupUri(cursor.getLong(0), cursor.getString(5));
                Entry entry = new Entry(cursor.getString(1), number, photo == null ? null : Uri.parse(photo), lookup);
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

    static boolean displayEnabled(Context context) {
        return context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
                && context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
                        .getBoolean("contacts_enabled", false);
    }

    static String displayName(Context context, String address) {
        String fallback = PhoneNumbers.display(address);
        if (!displayEnabled(context) || SmsSending.number(fallback).isEmpty()) {
            return fallback;
        }
        try {
            String name = lookupName(context, address);
            if (name == null && !fallback.equals(address)) {
                name = lookupName(context, fallback);
            }
            String international = PhoneNumbers.iranianInternational(address);
            if (name == null && !international.isEmpty() && !international.equals(address)) {
                name = lookupName(context, international);
            }
            return name == null ? fallback : PhoneNumbers.display(name);
        } catch (RuntimeException unavailable) {
            return fallback;
        }
    }

    private static String lookupName(Context context, String number) {
        Uri uri = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number));
        try (Cursor cursor = context.getContentResolver().query(uri,
                new String[]{PhoneLookup.DISPLAY_NAME}, null, null, null)) {
            while (cursor != null && cursor.moveToNext()) {
                String name = cursor.getString(0);
                if (name != null && !name.trim().isEmpty()) {
                    return name;
                }
            }
        }
        return null;
    }

    Entry lookup(String number) {
        return number == null ? null : byNumber.get(key(number));
    }

    List<Entry> entries() {
        return entries;
    }

    private String key(String number) {
        String dial = SmsSending.number(number);
        String local = PhoneNumbers.display(dial);
        if (!local.equals(dial) || local.matches("0[0-9]{10}")) {
            return local;
        }
        String international = PhoneNumberUtils.formatNumberToE164(dial, country);
        return international == null ? dial : PhoneNumbers.display(international);
    }
}
