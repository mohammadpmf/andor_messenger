package app.andor.sms;

import android.content.Context;
import android.content.SharedPreferences;
import android.telephony.PhoneNumberUtils;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

final class FilterRules {
    static final long PAUSE_DURATION_MS = 60_000L;
    private static final Pattern MARKS = Pattern.compile("\\p{M}|ـ");
    private static final Pattern WORD_SEPARATORS = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern PHRASE_SPACE = Pattern.compile("[\\s\\p{Z}\\u200c]+");
    private static final Pattern OPT_OUT_11_SUFFIX = Pattern.compile("(?:^| )لغو ?11$");
    private static final Pattern REMINDER = Pattern.compile("یاداوری ?:");
    private final SharedPreferences preferences;

    FilterRules(Context context) {
        preferences = context.getSharedPreferences("ad_filter", Context.MODE_PRIVATE);
    }

    boolean enabled() {
        return preferences.getBoolean("enabled", true);
    }

    boolean setEnabled(boolean enabled) {
        SharedPreferences.Editor edit = preferences.edit().putBoolean("enabled", enabled);
        if (!enabled) {
            edit.remove("paused_until");
        }
        return edit.commit();
    }

    boolean pauseForMinute() {
        return preferences.edit().putLong("paused_until", System.currentTimeMillis() + PAUSE_DURATION_MS).commit();
    }

    long remainingPause() {
        return Math.max(0, preferences.getLong("paused_until", 0) - System.currentTimeMillis());
    }

    boolean optOut11Enabled() {
        return preferences.getBoolean("filter_opt_out_11", false);
    }

    String phrases() {
        return preferences.getString("filter_phrases", "");
    }

    String whitelist() {
        return preferences.getString("whitelist", "");
    }

    boolean save(boolean filterOptOut11, String phrases, String whitelist) {
        return preferences.edit()
                .remove("names")
                .remove("domains")
                .putBoolean("filter_opt_out_11", filterOptOut11)
                .putString("filter_phrases", String.join("\n", lines(phrases)))
                .putString("whitelist", String.join("\n", lines(whitelist)))
                .commit();
    }

    boolean isAd(String body) {
        if (!enabled() || remainingPause() > 0 || containsCustomPhrase(body, whitelist())) {
            return false;
        }
        String blacklist = phrases();
        if (REMINDER.matcher(phraseText(body)).find()) {
            for (String line : lines(blacklist)) {
                String phrase = phraseText(line).replace(" :", ":");
                if (phrase.equals("یاداور") || phrase.equals("یاداوری") || phrase.equals("یاداوری:")) {
                    return true;
                }
            }
            return false;
        }
        return (optOut11Enabled() && OPT_OUT_11_SUFFIX.matcher(words(body)).find())
                || containsCustomPhrase(body, blacklist);
    }

    private static boolean containsCustomPhrase(String body, String configuredPhrases) {
        if (configuredPhrases.isEmpty()) {
            return false;
        }
        String text = phraseText(body);
        for (String line : lines(configuredPhrases)) {
            String phrase = phraseText(line);
            if (!phrase.isEmpty() && text.contains(phrase)) {
                return true;
            }
        }
        return false;
    }

    private static String words(String value) {
        return WORD_SEPARATORS.matcher(MARKS.matcher(fold(value)).replaceAll("")).replaceAll(" ").trim();
    }

    private static String phraseText(String value) {
        return PHRASE_SPACE.matcher(MARKS.matcher(fold(value)).replaceAll("")).replaceAll(" ").trim();
    }

    private static String fold(String value) {
        return PhoneNumberUtils.replaceUnicodeDigits(Normalizer.normalize(value, Normalizer.Form.NFKC))
                .toLowerCase(Locale.ROOT)
                .replace('ي', 'ی').replace('ى', 'ی').replace('ك', 'ک')
                .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
                .replace("\u200d", "").replace("\u200e", "").replace("\u200f", "")
                .replace("\u061c", "").replace("\ufeff", "");
    }

    private static List<String> lines(String value) {
        List<String> items = new ArrayList<>();
        for (String line : value.split("\\R")) {
            String item = line.trim();
            if (!item.isEmpty()) {
                items.add(item);
            }
        }
        return items;
    }
}
