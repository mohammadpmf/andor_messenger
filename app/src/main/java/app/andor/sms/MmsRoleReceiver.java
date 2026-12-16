package app.andor.sms;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class MmsRoleReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        // The SMS role requires a WAP push component. This app requests no MMS or WAP receive permission.
    }
}
