package app.andor.sms;

import android.app.IntentService;
import android.content.Intent;
import android.util.Log;

public final class RespondViaMessageService extends IntentService {
    public RespondViaMessageService() {
        super("SmsCallReply");
    }

    @Override protected void onHandleIntent(Intent intent) {
        if (intent == null || !"android.intent.action.RESPOND_VIA_MESSAGE".equals(intent.getAction())
                || intent.getData() == null) {
            return;
        }
        String body = intent.getStringExtra(Intent.EXTRA_TEXT);
        if (body != null) {
            try {
                SmsSending.send(this, intent.getData().getSchemeSpecificPart().split("\\?", 2)[0], body);
            } catch (RuntimeException error) {
                Log.e("AndorSms", "Unable to send call reply: " + error.getClass().getSimpleName());
            }
        }
    }
}
