package app.andor.sms;

import java.text.Normalizer;
import java.util.regex.Pattern;

final class NotificationPreview {
    private static final Pattern DIGIT = Pattern.compile("\\p{Nd}");
    private static final String CODE = "(?<!\\p{Nd})\\p{Nd}{4,8}(?!\\p{Nd})";
    private static final Pattern NUMBER_ONLY = Pattern.compile("[\\s\\p{Z}]*" + CODE + "[\\s\\p{Z}]*");
    private static final String KEYWORD = "(?<!\\p{L})(?:"
            + "(?:کد|رمز)\\s*(?:ورود|تایید|احراز\\s*هویت|فعال\\s*سازی|امنیتی|اعتبارسنجی|یک\\s*بار\\s*مصرف)"
            + "|رمز\\s*پویا|otp|(?:verification|login|security|access|your)\\s+code"
            + "|one[ -]?time\\s+(?:password|code|pin))(?!\\p{L})";
    private static final String GAP = "[^\\p{Nd}]{0,24}";
    private static final Pattern NEAR_CODE = Pattern.compile(
            KEYWORD + GAP + CODE + "|" + CODE + GAP + KEYWORD, Pattern.CASE_INSENSITIVE);

    static String maskCodes(String body) {
        String text = Normalizer.normalize(body, Normalizer.Form.NFKC)
                .replace('ي', 'ی').replace('ى', 'ی').replace('ك', 'ک').replace('ئ', 'ی')
                .replace('\u200c', ' ').replaceAll("[\\p{M}\\p{Cf}ـ]", "");
        if (NUMBER_ONLY.matcher(text).matches() || NEAR_CODE.matcher(text).find()) {
            return DIGIT.matcher(body).replaceAll("*");
        }
        return body;
    }
}
