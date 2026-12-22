package za.fleetcam.drivelog;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import androidx.core.app.NotificationCompat;

/**
 * Pop-ups for drives. When the phone notices it is in a moving vehicle and nothing is recording:
 * "Are you driving?" with Business / Private, which starts the drive. When the car's Bluetooth has
 * already started the drive, the same buttons only set the kind. When walking starts during a drive:
 * "Finished driving?" with End drive.
 */
final class DrivePopup {
    static final int NOTE_POPUP_ID = 9;
    static final String EXTRA_KIND = "kind";
    /** Don't ask again within this time (stop-start traffic). */
    static final long QUIET_MS = 5 * 60_000;
    /** Ignore transitions that reach us late. */
    static final long STALE_MS = 10 * 60_000;

    private DrivePopup() {}

    static boolean on(Context c) { return TripStore.prefs(c).getBoolean("popupOn", true); }

    static void setOn(Context c, boolean on) {
        TripStore.prefs(c).edit().putBoolean("popupOn", on).apply();
        if (!on) clear(c);
    }

    static void vehicleStarted(Context c, long ms) {
        long now = System.currentTimeMillis();
        if (!on(c) || TripService.running() || now - ms > STALE_MS || quiet(c, "popupStartAt", now)) return;
        show(c, "Are you driving?", "Tap Business or Private to start recording.", true);
    }

    static void walkingStarted(Context c, long ms) {
        long now = System.currentTimeMillis();
        if (!on(c) || !TripService.running() || now - ms > STALE_MS || ms < TripService.startedMs || quiet(c, "popupEndAt", now)) return;
        show(c, "Finished driving?", "Kilometa is still recording. Tap End drive if you've arrived.", false);
    }

    /** The car's Bluetooth started this drive: ask only what kind it is. */
    static void driveStarted(Context c) {
        if (on(c)) show(c, "Drive started", "Is this trip Business or Private?", true);
    }

    static void clear(Context c) {
        try { c.getSystemService(NotificationManager.class).cancel(NOTE_POPUP_ID); } catch (Exception ignored) {}
    }

    private static boolean quiet(Context c, String key, long now) {
        long last = TripStore.prefs(c).getLong(key, 0);
        if (now >= last && now - last < QUIET_MS) return true;
        TripStore.prefs(c).edit().putLong(key, now).apply();
        return false;
    }

    private static PendingIntent kind(Context c, int code, String kind) {
        Intent i = new Intent(c, TripService.class).setAction(TripService.ACTION_POPUP_KIND).putExtra(EXTRA_KIND, kind);
        return PendingIntent.getForegroundService(c, code, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static void show(Context c, String title, String text, boolean askKind) {
        try {
            TripService.channels(c);
            NotificationCompat.Builder b = new NotificationCompat.Builder(c, TripService.CHANNEL_ALERT)
                    .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setCategory(NotificationCompat.CATEGORY_REMINDER)
                    .setDefaults(Notification.DEFAULT_ALL)
                    .setTimeoutAfter(15 * 60_000)
                    .setContentIntent(TripService.openApp(c));
            if (askKind) {
                b.addAction(0, "Business", kind(c, 31, "Business"));
                b.addAction(0, "Private", kind(c, 32, "Private"));
            } else {
                b.addAction(0, "End drive", PendingIntent.getService(c, 33,
                        new Intent(c, TripService.class).setAction(TripService.ACTION_END_DRIVE), PendingIntent.FLAG_IMMUTABLE));
            }
            c.getSystemService(NotificationManager.class).notify(NOTE_POPUP_ID, b.build());
        } catch (Exception ignored) {}
    }
}
