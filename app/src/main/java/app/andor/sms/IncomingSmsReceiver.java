package app.andor.sms;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Telephony;
import android.telephony.SmsMessage;
import android.telephony.SubscriptionManager;
import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class IncomingSmsReceiver extends BroadcastReceiver {
    private static final ExecutorService RECEIVING = Executors.newSingleThreadExecutor();

    @Override public void onReceive(Context context, Intent intent) {
        // The system sends this protected broadcast only to the default SMS app.
        if (!Telephony.Sms.Intents.SMS_DELIVER_ACTION.equals(intent.getAction())) {
            return;
        }
        SmsMessage[] parts = Telephony.Sms.Intents.getMessagesFromIntent(intent);
        if (parts == null || parts.length == 0 || parts[0] == null) {
            Log.w("AndorSms", "Received SMS has no decodable parts");
            setResultCode(Telephony.Sms.Intents.RESULT_SMS_GENERIC_ERROR);
            return;
        }
        String from = parts[0].getDisplayOriginatingAddress();
        if (from == null || from.isEmpty()) {
            from = "فرستندهٔ ناشناس";
        }
        StringBuilder assembled = new StringBuilder();
        boolean complete = true;
        for (SmsMessage part : parts) {
            if (part == null || part.getDisplayMessageBody() == null) {
                complete = false;
            } else {
                assembled.append(part.getDisplayMessageBody());
            }
        }
        String body = assembled.toString();
        boolean ad = complete && classify(context, body);
        String address = from;
        long timestamp = parts[0].getTimestampMillis();
        Bundle extras = intent.getExtras();
        Object rawSubscription = extras == null ? null : extras.get("subscription");
        int subscription = rawSubscription instanceof Number number ? number.intValue()
                : intent.getIntExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, -1);
        int slot = intent.getIntExtra("slot", -1);
        Context app = context.getApplicationContext();
        PendingResult result = goAsync();
        RECEIVING.execute(() -> {
            try {
                long id;
                try {
                    id = new SmsStore(app).receive(address, body, timestamp, subscription, slot, ad);
                } catch (RuntimeException error) {
                    Log.e("AndorSms", "Unable to save incoming SMS: " + error.getClass().getSimpleName());
                    result.setResultCode(Telephony.Sms.Intents.RESULT_SMS_GENERIC_ERROR);
                    return;
                }
                Log.i("AndorSms", ad ? "Incoming SMS saved as advertising" : "Incoming SMS saved to inbox");
                if (!ad) {
                    SmsNotifications.post(app, id, address, body);
                }
            } catch (RuntimeException error) {
                Log.e("AndorSms", "Unable to post SMS notification: " + error.getClass().getSimpleName());
            } finally {
                result.finish();
            }
        });
    }

    private static boolean classify(Context context, String body) {
        try {
            return new FilterRules(context).isAd(body);
        } catch (RuntimeException error) {
            Log.e("AndorSms", "Unable to classify incoming SMS: " + error.getClass().getSimpleName());
            return false;
        }
    }
}
