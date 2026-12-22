package za.fleetcam.drivelog;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import com.google.android.gms.location.ActivityTransition;
import com.google.android.gms.location.ActivityTransitionEvent;
import com.google.android.gms.location.ActivityTransitionResult;
import com.google.android.gms.location.DetectedActivity;
import com.google.android.gms.location.SleepSegmentEvent;
import org.json.JSONObject;

/** Receives activity transitions and sleep segments, and boot (to register again). */
public class DayReceiver extends BroadcastReceiver {
    static final String ACTION_ACT = "za.fleetcam.drivelog.DAY_ACT";
    static final String ACTION_SLEEP = "za.fleetcam.drivelog.DAY_SLEEP";

    @Override
    public void onReceive(Context c, Intent intent) {
        String a = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(a) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) {
            DayTracker.register(c);
            return;
        }
        final boolean day = DayTracker.on(c);
        if (!day && !DrivePopup.on(c)) return;
        boolean any = false;
        try {
            if (ActivityTransitionResult.hasResult(intent)) {
                ActivityTransitionResult r = ActivityTransitionResult.extractResult(intent);
                if (r != null) for (ActivityTransitionEvent e : r.getTransitionEvents()) {
                    long ms = System.currentTimeMillis() - (SystemClock.elapsedRealtimeNanos() - e.getElapsedRealTimeNanos()) / 1_000_000L;
                    if (e.getTransitionType() == ActivityTransition.ACTIVITY_TRANSITION_ENTER) {
                        if (e.getActivityType() == DetectedActivity.IN_VEHICLE) DrivePopup.vehicleStarted(c, ms);
                        else if (e.getActivityType() == DetectedActivity.WALKING) DrivePopup.walkingStarted(c, ms);
                    }
                    if (!day) continue;
                    JSONObject o = new JSONObject();
                    o.put("type", "act");
                    o.put("act", DayTracker.actName(e.getActivityType()));
                    o.put("tr", e.getTransitionType() == ActivityTransition.ACTIVITY_TRANSITION_ENTER ? "enter" : "exit");
                    o.put("ts", ms / 1000.0);
                    DayTracker.putPos(c, o);
                    TripStore.add(c, o);
                    any = true;
                }
            }
            if (day && SleepSegmentEvent.hasEvents(intent)) {
                for (SleepSegmentEvent s : SleepSegmentEvent.extractEvents(intent)) {
                    JSONObject o = new JSONObject();
                    o.put("type", "sleep");
                    o.put("start", s.getStartTimeMillis() / 1000.0);
                    o.put("end", s.getEndTimeMillis() / 1000.0);
                    o.put("status", s.getStatus() == SleepSegmentEvent.STATUS_SUCCESSFUL ? "ok" : "partial");
                    o.put("ts", s.getEndTimeMillis() / 1000.0);
                    TripStore.add(c, o);
                    any = true;
                }
            }
        } catch (Exception ignored) {}
        if (any) {
            final PendingResult pr = goAsync();
            DayTracker.snapshotSteps(c, pr::finish);
        }
    }
}
