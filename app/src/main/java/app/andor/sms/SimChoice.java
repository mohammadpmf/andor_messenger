package app.andor.sms;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;

import java.util.ArrayList;
import java.util.List;

final class SimChoice {
    static final int SYSTEM = SubscriptionManager.INVALID_SUBSCRIPTION_ID;
    record Line(int id, String label) {}

    static final class Unavailable extends IllegalStateException {
        Unavailable() {
            super("Select an active SMS subscription");
        }
    }

    static int slotForSubscription(Context context, int id) {
        if (id < 0) {
            return -1;
        }
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                int slot = SubscriptionManager.getSlotIndex(id);
                if (slot >= 0) {
                    return slot;
                }
            }
            SubscriptionManager manager = context.getSystemService(SubscriptionManager.class);
            SubscriptionInfo info = manager == null ? null : manager.getActiveSubscriptionInfo(id);
            return info == null ? -1 : info.getSimSlotIndex();
        } catch (SecurityException | UnsupportedOperationException | IllegalStateException unavailable) {
            return -1;
        }
    }

    static List<Line> active(Context context) {
        List<Line> lines = new ArrayList<>();
        SubscriptionManager manager = context.getSystemService(SubscriptionManager.class);
        if (manager == null) {
            return lines;
        }
        List<SubscriptionInfo> subscriptions = manager.getActiveSubscriptionInfoList();
        if (subscriptions != null) {
            for (SubscriptionInfo info : subscriptions) {
                String label = "سیم‌کارت " + (info.getSimSlotIndex() + 1);
                CharSequence name = info.getDisplayName();
                if (name != null && name.length() > 0) {
                    label += " · " + PhoneNumbers.display(name.toString());
                }
                if (context.checkSelfPermission(android.Manifest.permission.READ_PHONE_NUMBERS)
                        == PackageManager.PERMISSION_GRANTED) {
                    try {
                        String number = Build.VERSION.SDK_INT >= 33
                                ? manager.getPhoneNumber(info.getSubscriptionId()) : info.getNumber();
                        if (number != null && !number.isEmpty()) {
                            label += " · \u2066" + PhoneNumbers.display(number) + "\u2069";
                        }
                    } catch (SecurityException | UnsupportedOperationException unavailable) {
                        // The slot and carrier are still available.
                    }
                }
                lines.add(new Line(info.getSubscriptionId(), label));
            }
        }
        return lines;
    }

    static int selected(Context context) {
        return context.getSharedPreferences("appearance", Context.MODE_PRIVATE).getInt("sms_sim", SYSTEM);
    }

    static void select(Context context, int id) {
        context.getSharedPreferences("appearance", Context.MODE_PRIVATE).edit().putInt("sms_sim", id).apply();
    }

    static int forSending(Context context) {
        int selected = selected(context);
        if (selected == SYSTEM) {
            int system = SubscriptionManager.getDefaultSmsSubscriptionId();
            if (SubscriptionManager.isValidSubscriptionId(system)) {
                return system;
            }
            try {
                List<Line> lines = active(context);
                if (lines.size() == 1) {
                    return lines.get(0).id();
                }
            } catch (SecurityException | UnsupportedOperationException unavailable) {
                // Ask the user to select when the default cannot be determined.
            }
        } else {
            try {
                for (Line line : active(context)) {
                    if (line.id() == selected) {
                        return selected;
                    }
                }
            } catch (SecurityException | UnsupportedOperationException unavailable) {
                // An explicit choice requires an active and accessible subscription.
            }
        }
        throw new Unavailable();
    }
}
