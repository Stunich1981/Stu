package za.fleetcam.drivelog;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import org.json.JSONObject;

/**
 * Foreground service that records a GPS point every 10 seconds while a drive is open,
 * also with the screen locked. Points go into TripStore; the page reads them.
 */
public class TripService extends Service implements LocationListener {
    public static final String ACTION_START = "za.fleetcam.drivelog.START";
    public static final String ACTION_END_DRIVE = "za.fleetcam.drivelog.END_DRIVE";
    public static final String ACTION_POPUP_KIND = "za.fleetcam.drivelog.POPUP_KIND";
    static final String CHANNEL = "drive";
    static final String CHANNEL_ALERT = "drive-alert";
    static final int NOTE_ID = 7;
    static final int NOTE_ALERT_ID = 8;
    /** Wait this long after the car disconnects before ending the drive (short Bluetooth drops). */
    static final long END_DELAY_MS = 60_000;

    static volatile TripService inst;
    /** Last GPS speed (km/h, -1 if unknown) and fix time, for the Android Auto screen. */
    static volatile double lastSpeed = -1;
    static volatile long lastFixMs = 0;
    static volatile long startedMs = 0;
    static volatile double lastLat = 0, lastLng = 0;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private LocationManager lm;
    private long lastGpsMs = 0;
    private long disconnectedAt = 0;
    private long startedAt = 0;
    private final Runnable pendingEnd = () -> {
        TripStore.event(this, "carEnd", disconnectedAt);
        disconnectedAt = 0;
        stopNow();
    };

    public static boolean running() { return inst != null; }

    // ---- called from the Bluetooth receiver ----
    static void carConnected(Context ctx, String address) {
        TripService s = inst;
        if (s != null) { s.cancelPendingEnd(); return; }
        TripStore.event(ctx, "carStart", System.currentTimeMillis(), address);
        start(ctx);
        DrivePopup.driveStarted(ctx);
    }

    static void carDisconnected(Context ctx) {
        TripService s = inst;
        if (s != null) s.scheduleEnd();
        else TripStore.event(ctx, "carEnd", System.currentTimeMillis());
    }

    static void start(Context ctx) {
        try {
            ContextCompat.startForegroundService(ctx, new Intent(ctx, TripService.class).setAction(ACTION_START));
        } catch (Exception e) {
            alert(ctx, "Car connected", "Tap to record this drive.");
        }
    }

    /** End the drive now (notification button or Android Auto). */
    static void endDrive(Context ctx) {
        TripService s = inst;
        if (s == null) { TripStore.event(ctx, "carEnd", System.currentTimeMillis()); return; }
        s.handler.removeCallbacks(s.pendingEnd);
        TripStore.event(ctx, "carEnd", s.disconnectedAt != 0 ? s.disconnectedAt : System.currentTimeMillis());
        s.disconnectedAt = 0;
        s.stopNow();
    }

    static void stop(Context ctx) {
        TripService s = inst;
        if (s != null) s.stopNow();
    }

    private void scheduleEnd() {
        disconnectedAt = System.currentTimeMillis();
        handler.removeCallbacks(pendingEnd);
        handler.postDelayed(pendingEnd, END_DELAY_MS);
        updateNote("Car disconnected. Ending the drive in a minute…");
    }

    private void cancelPendingEnd() {
        if (disconnectedAt != 0) {
            handler.removeCallbacks(pendingEnd);
            disconnectedAt = 0;
            updateNote(null);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_END_DRIVE.equals(action)) {
            if (inst == null) { stopSelf(); return START_NOT_STICKY; }
            handler.removeCallbacks(pendingEnd);
            TripStore.event(this, "carEnd", disconnectedAt != 0 ? disconnectedAt : System.currentTimeMillis());
            disconnectedAt = 0;
            stopNow();
            return START_NOT_STICKY;
        }
        try {
            if (startedAt == 0) { startedAt = System.currentTimeMillis(); startedMs = startedAt; }
            Notification n = buildNote(null);
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            else startForeground(NOTE_ID, n);
        } catch (Exception e) {
            alert(this, "Kilometa can't record in the background", "Tap to open the app and keep recording.");
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_POPUP_KIND.equals(action)) {
            // Button on the pop-up. The page ignores carStart when a trip is already open.
            if (inst == null) TripStore.event(this, "carStart", System.currentTimeMillis());
            String kind = intent.getStringExtra(DrivePopup.EXTRA_KIND);
            if (kind != null) {
                CarState.kind = kind;
                try { TripStore.add(this, new JSONObject().put("type", "kind").put("kind", kind).put("ts", System.currentTimeMillis() / 1000.0)); } catch (Exception ignored) {}
            }
            DrivePopup.clear(this);
        }
        inst = this;
        startGps();
        return START_STICKY;
    }

    private void startGps() {
        if (lm != null) return;
        lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 10_000, 0, this, Looper.getMainLooper());
        } catch (SecurityException e) {
            alert(this, "Location permission is off", "Open Kilometa and allow location all the time.");
        } catch (Exception ignored) {}
    }

    @Override
    public void onLocationChanged(Location l) {
        long t = l.getTime() > 0 ? l.getTime() : System.currentTimeMillis();
        if (t - lastGpsMs < 8_000) return;
        lastGpsMs = t;
        lastFixMs = System.currentTimeMillis();
        lastSpeed = l.hasSpeed() ? l.getSpeed() * 3.6 : -1;
        lastLat = l.getLatitude();
        lastLng = l.getLongitude();
        CarState.changed();
        try {
            JSONObject o = new JSONObject();
            o.put("type", "fix");
            o.put("lat", l.getLatitude());
            o.put("lng", l.getLongitude());
            o.put("acc", Math.round(l.getAccuracy()));
            o.put("ts", t / 1000.0);
            if (l.hasSpeed()) o.put("spd", l.getSpeed() * 3.6);
            TripStore.add(this, o);
        } catch (Exception ignored) {}
    }

    @Override public void onProviderEnabled(String provider) {}
    @Override public void onProviderDisabled(String provider) {}
    @Override public void onStatusChanged(String provider, int status, Bundle extras) {}

    void stopNow() {
        DrivePopup.clear(this);
        handler.removeCallbacks(pendingEnd);
        if (lm != null) { try { lm.removeUpdates(this); } catch (Exception ignored) {} lm = null; }
        inst = null;
        try {
            if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
            else stopForeground(true);
        } catch (Exception ignored) {}
        stopSelf();
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(pendingEnd);
        if (lm != null) { try { lm.removeUpdates(this); } catch (Exception ignored) {} lm = null; }
        if (inst == this) inst = null;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    // ---- notifications ----
    static void channels(Context ctx) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Recording a drive", NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel(CHANNEL_ALERT, "Drive alerts", NotificationManager.IMPORTANCE_HIGH));
    }

    static PendingIntent openApp(Context ctx) {
        Intent i = new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(ctx, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification buildNote(String text) {
        channels(this);
        String since = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(startedAt));
        PendingIntent end = PendingIntent.getService(this, 1,
                new Intent(this, TripService.class).setAction(ACTION_END_DRIVE), PendingIntent.FLAG_IMMUTABLE);
        return new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle("Recording your drive since " + since)
                .setContentText(text != null ? text : "GPS point every 10 seconds. You can lock the phone.")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openApp(this))
                .addAction(0, "End drive", end)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .build();
    }

    private void updateNote(String text) {
        try { getSystemService(NotificationManager.class).notify(NOTE_ID, buildNote(text)); } catch (Exception ignored) {}
    }

    static void alert(Context ctx, String title, String text) {
        try {
            channels(ctx);
            Notification n = new NotificationCompat.Builder(ctx, CHANNEL_ALERT)
                    .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setContentIntent(openApp(ctx))
                    .build();
            ctx.getSystemService(NotificationManager.class).notify(NOTE_ALERT_ID, n);
        } catch (Exception ignored) {}
    }
}
