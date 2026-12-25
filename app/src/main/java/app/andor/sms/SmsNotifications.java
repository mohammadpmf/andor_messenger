package app.andor.sms;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;

import java.util.UUID;

final class SmsNotifications {
    static final String CHANNEL = "incoming_sms";
    static final String OPEN = "app.andor.sms.OPEN_SMS";
    private static final String OPEN_KEY = "notification_open_key";
    private static final String MASK_CODES = "mask_codes";

    static boolean maskCodesEnabled(Context context) {
        return context.getSharedPreferences("notifications", Context.MODE_PRIVATE).getBoolean(MASK_CODES, false);
    }

    static void setMaskCodesEnabled(Context context, boolean enabled) {
        context.getSharedPreferences("notifications", Context.MODE_PRIVATE).edit()
                .putBoolean(MASK_CODES, enabled).apply();
    }

    static boolean canOpen(Context context, Intent intent) {
        String key = context.getSharedPreferences("notifications", Context.MODE_PRIVATE)
                .getString(OPEN_KEY, null);
        return OPEN.equals(intent.getAction()) && key != null
                && key.equals(intent.getStringExtra(OPEN_KEY));
    }

    static void ensureChannel(Context context) {
        NotificationChannel channel = new NotificationChannel(CHANNEL, "پیامک‌های دریافتی",
                NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription("اعلان پیامک‌های عادی");
        channel.enableVibration(true);
        context.getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    static void post(Context context, long id, String address, String body) {
        ensureChannel(context);
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        SharedPreferences preferences = context.getSharedPreferences("notifications", Context.MODE_PRIVATE);
        String key = preferences.getString(OPEN_KEY, null);
        if (key == null) {
            key = UUID.randomUUID().toString();
            preferences.edit().putString(OPEN_KEY, key).apply();
        }
        Intent target = new Intent(context, MainActivity.class)
                .setAction(OPEN)
                .putExtra(OPEN_KEY, key)
                .setData(Uri.parse("andorsms://message/" + id))
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent open = PendingIntent.getActivity(context, 0, target, PendingIntent.FLAG_IMMUTABLE);
        String preview = maskCodesEnabled(context) ? NotificationPreview.maskCodes(body) : body;
        Notification notification = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_sms)
                .setLargeIcon(Icon.createWithResource(context, R.mipmap.ic_launcher))
                .setColor(0xff17665b)
                .setContentTitle(ContactsDirectory.displayName(context, address))
                .setContentText(preview)
                .setStyle(new Notification.BigTextStyle().bigText(preview))
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build();
        context.getSystemService(NotificationManager.class).notify(Long.toString(id), 0, notification);
    }

    static void cancel(Context context, long id) {
        context.getSystemService(NotificationManager.class).cancel(Long.toString(id), 0);
    }
}
