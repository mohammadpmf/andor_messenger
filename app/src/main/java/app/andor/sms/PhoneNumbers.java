package app.andor.sms;

final class PhoneNumbers {
    private PhoneNumbers() {}

    static String display(String value) {
        if (value == null) {
            return "";
        }
        String dial = SmsSending.number(value);
        int prefix = dial.startsWith("+98") ? 3 : dial.startsWith("0098") ? 4 : 0;
        if (prefix == 0 || dial.length() == prefix) {
            return value;
        }
        String national = dial.substring(prefix);
        return national.startsWith("0") ? national : "0" + national;
    }

    static String iranianInternational(String value) {
        String dial = SmsSending.number(display(value));
        return dial.matches("0[0-9]{10}") ? "+98" + dial.substring(1) : dial;
    }
}
