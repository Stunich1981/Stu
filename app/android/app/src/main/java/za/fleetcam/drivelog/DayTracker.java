package za.fleetcam.drivelog;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import androidx.core.content.ContextCompat;
import com.google.android.gms.location.ActivityRecognition;
import com.google.android.gms.location.ActivityTransition;
import com.google.android.gms.location.ActivityTransitionRequest;
import com.google.android.gms.location.DetectedActivity;
import com.google.android.gms.location.SleepSegmentRequest;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/**
 * "My day": low-power activity transitions (driving, walking, running, cycling, still), sleep segments
 * and the step counter. No GPS is switched on for this: we only read the last known position.
 * Everything stays on the phone (TripStore queue, then the page's own storage).
 */
public final class DayTracker {
    private DayTracker() {}

    static boolean on(Context c) { return TripStore.prefs(c).getBoolean("dayOn", false); }

    static boolean hasPermission(Context c) {
        return Build.VERSION.SDK_INT < 29 || ContextCompat.checkSelfPermission(c, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED;
    }

    private static PendingIntent pi(Context c, int code, String action) {
        Intent i = new Intent(c, DayReceiver.class).setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
        return PendingIntent.getBroadcast(c, code, i, flags);
    }

    @SuppressLint("MissingPermission")
    static String start(Context c) {
        TripStore.prefs(c).edit().putBoolean("dayOn", true).apply();
        String err = register(c);
        if (err == null) snapshotSteps(c, null);
        return err;
    }

    /** Ask Android for what My day and the driving pop-up need; both use the same transitions. */
    @SuppressLint("MissingPermission")
    static String register(Context c) {
        boolean day = on(c);
        if (!day && !DrivePopup.on(c)) return null;
        if (!hasPermission(c)) return "Allow Physical activity first.";
        List<ActivityTransition> t = new ArrayList<>();
        int[] types = { DetectedActivity.IN_VEHICLE, DetectedActivity.WALKING, DetectedActivity.RUNNING, DetectedActivity.ON_BICYCLE, DetectedActivity.STILL };
        for (int type : types) {
            t.add(new ActivityTransition.Builder().setActivityType(type).setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER).build());
            t.add(new ActivityTransition.Builder().setActivityType(type).setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_EXIT).build());
        }
        try {
            ActivityRecognition.getClient(c).requestActivityTransitionUpdates(new ActivityTransitionRequest(t), pi(c, 21, DayReceiver.ACTION_ACT));
            if (day) ActivityRecognition.getClient(c).requestSleepSegmentUpdates(pi(c, 22, DayReceiver.ACTION_SLEEP), SleepSegmentRequest.getDefaultSleepSegmentRequest());
        } catch (Exception e) {
            return "Couldn't start activity tracking: " + e.getMessage();
        }
        return null;
    }

    /** Stop the transitions if neither My day nor the pop-up needs them. */
    @SuppressLint("MissingPermission")
    static void unregisterIfUnused(Context c) {
        if (on(c) || DrivePopup.on(c)) return;
        try { ActivityRecognition.getClient(c).removeActivityTransitionUpdates(pi(c, 21, DayReceiver.ACTION_ACT)); } catch (Exception ignored) {}
    }

    @SuppressLint("MissingPermission")
    static void stop(Context c) {
        TripStore.prefs(c).edit().putBoolean("dayOn", false).apply();
        try {
            ActivityRecognition.getClient(c).removeSleepSegmentUpdates(pi(c, 22, DayReceiver.ACTION_SLEEP));
        } catch (Exception ignored) {}
        unregisterIfUnused(c);
    }

    static String actName(int type) {
        switch (type) {
            case DetectedActivity.IN_VEHICLE: return "vehicle";
            case DetectedActivity.WALKING: return "walking";
            case DetectedActivity.RUNNING: return "running";
            case DetectedActivity.ON_BICYCLE: return "cycling";
            case DetectedActivity.STILL: return "still";
            default: return "other";
        }
    }

    /** Last known position without switching GPS on. */
    @SuppressLint("MissingPermission")
    static Location lastPos(Context c) {
        if (ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                && ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null;
        LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
        Location best = null;
        for (String p : new String[] { LocationManager.PASSIVE_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER }) {
            try {
                Location l = lm.getLastKnownLocation(p);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            } catch (Exception ignored) {}
        }
        return best != null && System.currentTimeMillis() - best.getTime() < 30 * 60_000 ? best : null;
    }

    static void putPos(Context c, JSONObject o) {
        Location l = lastPos(c);
        if (l == null) return;
        try { o.put("lat", l.getLatitude()); o.put("lng", l.getLongitude()); o.put("acc", Math.round(l.getAccuracy())); } catch (Exception ignored) {}
    }

    /** Read the phone's step counter (steps since the phone started) once, then call done. */
    static void snapshotSteps(Context c, Runnable done) {
        if (Build.VERSION.SDK_INT >= 29 && !hasPermission(c)) { if (done != null) done.run(); return; }
        SensorManager sm = (SensorManager) c.getSystemService(Context.SENSOR_SERVICE);
        Sensor s = sm != null ? sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) : null;
        if (s == null) { if (done != null) done.run(); return; }
        final Handler h = new Handler(Looper.getMainLooper());
        final boolean[] fin = { false };
        final SensorEventListener[] holder = new SensorEventListener[1];
        final Runnable end = () -> {
            if (fin[0]) return;
            fin[0] = true;
            try { sm.unregisterListener(holder[0]); } catch (Exception ignored) {}
            if (done != null) done.run();
        };
        holder[0] = new SensorEventListener() {
            @Override public void onSensorChanged(SensorEvent e) {
                if (fin[0]) return;
                try {
                    JSONObject o = new JSONObject();
                    o.put("type", "steps");
                    o.put("ts", System.currentTimeMillis() / 1000.0);
                    o.put("steps", (long) e.values[0]);
                    TripStore.add(c, o);
                } catch (Exception ignored) {}
                end.run();
            }
            @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}
        };
        sm.registerListener(holder[0], s, SensorManager.SENSOR_DELAY_NORMAL, 0, h);
        h.postDelayed(end, 4000);
    }
}
