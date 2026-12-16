package app.andor.sms;

import android.content.Context;
import android.content.SharedPreferences;
import android.telephony.PhoneNumberUtils;

import java.net.IDN;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class FilterRules {
    static final long PAUSE_DURATION_MS = 60_000L;
    private static final Pattern MARKS = Pattern.compile("\\p{M}|ـ");
    private static final Pattern WORD_SEPARATORS = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern PHRASE_SPACE = Pattern.compile("[\\s\\p{Z}\\u200c]+");
    private static final Pattern OPT_OUT_11_SUFFIX = Pattern.compile("(?:^| )لغو ?11$");
    private static final Pattern REMINDUS_NAME = Pattern.compile("(?:^| )ریمای?ند ?اس(?= |$)");
    private static final Pattern AMOUNT = Pattern.compile(
            "(?:^| )\\p{Nd}+(?: \\p{Nd}+)*(?: هزار| میلیون)? (?:تومان|تومن|ریال)(?= |$)");
    private static final Pattern OPT_OUT = Pattern.compile(
            "(?iu)(?:^|\\R)\\h*(?:لغو(?:\\h+ارسال|\\h+عضویت)?|unsubscribe)"
                    + "\\h*[:：-]?\\h*\\p{Nd}*\\h*(?=\\R|$)");
    private static final Pattern HOST = Pattern.compile(
            "(?iu)(?<![\\p{L}\\p{N}.@/_=%+?#-])(?:https?://)?"
                    + "([\\p{L}\\p{N}]+(?:[-][\\p{L}\\p{N}]+)*"
                    + "(?:\\.[\\p{L}\\p{N}]+(?:[-][\\p{L}\\p{N}]+)*)+)"
                    + "(?![\\p{L}\\p{N}@_-]|\\.[\\p{L}\\p{N}])");
    private static final Pattern ASCII_HOST = Pattern.compile(
            "[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)+");

    private static final String[] TRANSACTIONAL = {
            "کد ورود", "رمز ورود", "کد تأیید", "کد تایید", "کد فعال سازی", "کد فعالسازی",
            "کد احراز هویت", "کد امنیتی", "رمز موقت", "رمز یکبار مصرف", "رمز یک بار مصرف",
            "verification code", "login code", "one time password", "otp",
            "وضعیت سفارش", "شماره سفارش", "سفارش شما", "سفارش ثبت شد", "سفارش ارسال شد",
            "سفارش تحویل داده شد", "سفارش لغو شد", "مرسوله شما", "کد رهگیری", "کد پیگیری",
            "رسید خرید", "رسید پرداخت", "رسید سفارش", "رسید تراکنش", "رسید شما",
            "صورتحساب", "صورت حساب", "شماره فاکتور", "فاکتور خرید", "فاکتور شما", "شماره تراکنش",
            "پرداخت موفق", "پرداخت شما",
            "مبلغ پرداختی", "مبلغ تراکنش", "سفر شما", "مشخصات راننده"
    };
    private static final String[] OFFERS = {
            "کد تخفیف", "فروش ویژه", "پیشنهاد ویژه", "پیشنهاد شگفت انگیز", "تخفیف ویژه",
            "تخفیف انحصاری", "حراج", "جشنواره تخفیف", "جشنواره فروش", "فروش شگفت انگیز",
            "شگفت انگیزها", "شگفت انگیز های", "تخفیف تا سقف", "کد هدیه", "اعتبار هدیه",
            "ارزان بخرید", "ارزان بخر", "ارزان تر بخرید", "ارزانتر بخرید",
            "discount code", "special offer", "flash sale"
    };
    private static final String[] DISCOUNTS = {
            "تخفیف", "تخفیفات", "discount", "حراج"
    };
    private static final String[] PROMPTS = {
            "همین حالا", "همین امروز", "خرید کنید", "خرید کن", "سفارش بده", "سفارش دهید",
            "فرصت محدود", "تا پایان", "فقط امروز", "تا امشب", "استفاده کنید", "استفاده کن",
            "درصد", "درصدی", "با خرید", "برای خرید", "ارسال رایگان",
            "percent", "limited time", "shop now", "buy now"
    };

    private final SharedPreferences preferences;

    FilterRules(Context context) {
        preferences = context.getSharedPreferences("ad_filter", Context.MODE_PRIVATE);
        migrateBrandSettings();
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

    String names() {
        return preferences.getString("names", "");
    }

    String domains() {
        return preferences.getString("domains", "");
    }

    boolean pauseForMinute() {
        return preferences.edit().putLong("paused_until", System.currentTimeMillis() + PAUSE_DURATION_MS).commit();
    }

    long remainingPause() {
        return Math.max(0, preferences.getLong("paused_until", 0) - System.currentTimeMillis());
    }

    private void migrateBrandSettings() {
        synchronized (preferences) {
            if (preferences.getBoolean("custom_brands_only", false)) {
                return;
            }
            List<String> names = lines(names());
            names.removeIf(name -> switch (words(name)) {
                case "اسنپ", "snapp", "دیجی کالا", "دیجیکالا", "digikala" -> true;
                default -> false;
            });
            List<String> domains = lines(domains());
            domains.removeIf(value -> switch (value.toLowerCase(Locale.ROOT)) {
                case "snapp.ir", "snappfood.ir", "digikala.com", "digikala.ir" -> true;
                default -> false;
            });
            preferences.edit().putString("names", String.join("\n", names))
                    .putString("domains", String.join("\n", domains))
                    .putBoolean("custom_brands_only", true).commit();
        }
    }

    boolean optOut11Enabled() {
        return preferences.getBoolean("filter_opt_out_11", false);
    }

    String phrases() {
        return preferences.getString("filter_phrases", "");
    }

    boolean save(String names, String domains, boolean filterOptOut11, String phrases) {
        List<String> cleanedDomains = new ArrayList<>();
        for (String line : lines(domains)) {
            String domain = domain(line);
            cleanedDomains.add(domain);
        }
        return preferences.edit()
                .putString("names", String.join("\n", lines(names)))
                .putString("domains", String.join("\n", cleanedDomains))
                .putBoolean("filter_opt_out_11", filterOptOut11)
                .putString("filter_phrases", String.join("\n", lines(phrases)))
                .commit();
    }

    boolean isAd(String body) {
        if (!enabled() || remainingPause() > 0) {
            return false;
        }
        String normalized = words(body);
        if (REMINDUS_NAME.matcher(normalized).find()) {
            return false;
        }
        // Explicit rules apply without brand matching, under the main filter switch.
        if ((optOut11Enabled() && OPT_OUT_11_SUFFIX.matcher(normalized).find())
                || containsCustomPhrase(body, phrases())) {
            return true;
        }
        if (hasAny(normalized, TRANSACTIONAL)) {
            return false;
        }
        if (!hasBrand(normalized) && !hasBrandDomain(body)) {
            return false;
        }
        return hasAny(normalized, OFFERS)
                || (hasAny(normalized, DISCOUNTS)
                    && (hasAny(normalized, PROMPTS) || body.contains("%") || body.contains("٪")
                        || AMOUNT.matcher(normalized).find() || OPT_OUT.matcher(body).find()));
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

    private boolean hasBrand(String body) {
        for (String name : lines(names())) {
            String phrase = words(name);
            if (phrase.isEmpty()) {
                continue;
            }
            if (hasPhrase(body, phrase)) {
                return true;
            }
        }
        return false;
    }

    private boolean hasBrandDomain(String body) {
        List<String> brands = lines(domains());
        Matcher matcher = HOST.matcher(body);
        while (matcher.find()) {
            String host;
            try {
                host = domain(matcher.group(1));
            } catch (IllegalArgumentException ex) {
                continue;
            }
            // An @ immediately after a URL host can make that host user information.
            if (matcher.end() < body.length() && body.charAt(matcher.end()) == '@') {
                continue;
            }
            for (String brand : brands) {
                if (host.equals(brand) || host.endsWith("." + brand)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String domain(String value) {
        String ascii = IDN.toASCII(value, IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT);
        if (!ASCII_HOST.matcher(ascii).matches()) {
            throw new IllegalArgumentException("Invalid domain");
        }
        return ascii;
    }

    private static boolean hasAny(String body, String[] phrases) {
        for (String phrase : phrases) {
            if (hasPhrase(body, words(phrase))) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasPhrase(String body, String phrase) {
        return (" " + body + " ").contains(" " + phrase + " ");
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
