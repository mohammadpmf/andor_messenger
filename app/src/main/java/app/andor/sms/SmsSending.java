package app.andor.sms;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.telephony.PhoneNumberUtils;
import android.telephony.SmsManager;

import java.util.ArrayList;

final class SmsSending {
    static final String SENT = "app.andor.sms.SMS_SENT";
    static final String ID = "sms_id";

    static String number(String input) {
        String number = PhoneNumberUtils.replaceUnicodeDigits(input).replaceAll("[\\s()\\-]", "");
        return number.matches("\\+?[0-9]{1,20}") ? number : "";
    }

    static long send(Context context, String input, String text) {
        String to = number(input);
        if (to.isEmpty() || text.trim().isEmpty()) {
            throw new IllegalArgumentException("Invalid destination or empty SMS");
        }
        if (!SmsStore.isDefault(context)) {
            throw new IllegalStateException("SMS role is required");
        }
        int subscription = SimChoice.forSending(context);
        SmsManager manager = Build.VERSION.SDK_INT >= 31
                ? context.getSystemService(SmsManager.class).createForSubscriptionId(subscription)
                : SmsManager.getSmsManagerForSubscriptionId(subscription);
        ArrayList<String> parts = manager.divideMessage(text);
        SmsStore store = new SmsStore(context);
        long id = store.outgoing(to, text, parts.size(), subscription);
        ArrayList<PendingIntent> callbacks = new ArrayList<>();
        for (int part = 0; part < parts.size(); part++) {
            Intent result = new Intent(context, SmsSentReceiver.class)
                    .setAction(SENT)
                    .setData(Uri.parse("andorsms://sent/" + id + "/" + part))
                    .putExtra(ID, id);
            callbacks.add(PendingIntent.getBroadcast(context, 0, result,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT));
        }
        try {
            if (parts.size() == 1) {
                manager.sendTextMessage(to, null, parts.get(0), callbacks.get(0), null);
            } else {
                manager.sendMultipartTextMessage(to, null, parts, callbacks, null);
            }
        } catch (RuntimeException error) {
            for (PendingIntent callback : callbacks) {
                callback.cancel();
            }
            store.failSend(id);
        }
        return id;
    }
}
