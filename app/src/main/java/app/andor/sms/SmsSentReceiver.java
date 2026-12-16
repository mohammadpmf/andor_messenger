package app.andor.sms;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class SmsSentReceiver extends BroadcastReceiver {
    private static final ExecutorService RESULTS = Executors.newSingleThreadExecutor();

    @Override public void onReceive(Context context, Intent intent) {
        long id = intent.getLongExtra(SmsSending.ID, -1);
        if (!SmsSending.SENT.equals(intent.getAction()) || id < 0 || !SmsStore.isDefault(context)) {
            return;
        }
        boolean success = getResultCode() == Activity.RESULT_OK;
        Context app = context.getApplicationContext();
        PendingResult result = goAsync();
        RESULTS.execute(() -> {
            try {
                new SmsStore(app).sentPart(id, success);
            } catch (RuntimeException error) {
                Log.e("AndorSms", "Unable to save SMS send result: " + error.getClass().getSimpleName());
            } finally {
                result.finish();
            }
        });
    }
}
