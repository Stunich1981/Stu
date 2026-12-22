package za.fleetcam.drivelog;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.print.PrintAttributes;
import android.print.PrintManager;
import android.provider.Settings;
import android.webkit.WebView;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;
import androidx.activity.result.ActivityResult;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;

@CapacitorPlugin(
    name = "DriveLog",
    permissions = {
        @Permission(alias = "location", strings = { Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION }),
        @Permission(alias = "background", strings = { Manifest.permission.ACCESS_BACKGROUND_LOCATION }),
        @Permission(alias = "notifications", strings = { "android.permission.POST_NOTIFICATIONS" }),
        @Permission(alias = "bluetooth", strings = { "android.permission.BLUETOOTH_CONNECT" }),
        @Permission(alias = "activity", strings = { "android.permission.ACTIVITY_RECOGNITION" })
    }
)
public class DriveLogPlugin extends Plugin {
    private static volatile DriveLogPlugin instance;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    public void load() {
        instance = this;
        TripService.channels(getContext());
        DayTracker.register(getContext());
    }

    /** Tell the page there is something new in the queue. */
    static void ping() {
        DriveLogPlugin p = instance;
        if (p != null) {
            try { p.notifyListeners("queue", new JSObject()); } catch (Exception ignored) {}
        }
    }

    private boolean has(String perm) {
        return ContextCompat.checkSelfPermission(getContext(), perm) == PackageManager.PERMISSION_GRANTED;
    }

    private JSObject state() {
        Context c = getContext();
        JSObject o = new JSObject();
        o.put("running", TripService.running());
        o.put("sdk", Build.VERSION.SDK_INT);
        o.put("location", has(Manifest.permission.ACCESS_FINE_LOCATION));
        o.put("background", Build.VERSION.SDK_INT < 29 || has(Manifest.permission.ACCESS_BACKGROUND_LOCATION));
        o.put("notifications", Build.VERSION.SDK_INT < 33 || has("android.permission.POST_NOTIFICATIONS"));
        o.put("bluetooth", Build.VERSION.SDK_INT < 31 || has("android.permission.BLUETOOTH_CONNECT"));
        o.put("activity", DayTracker.hasPermission(c));
        o.put("popup", DrivePopup.on(c));
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        o.put("battery", pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName()));
        LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
        o.put("gpsOn", lm != null && lm.isProviderEnabled(LocationManager.GPS_PROVIDER));
        try { o.put("cars", new JSArray(TripStore.cars(c).toString())); } catch (Exception e) { o.put("cars", new JSArray()); }
        return o;
    }

    @PluginMethod
    public void status(PluginCall call) { call.resolve(state()); }

    @PluginMethod
    public void request(PluginCall call) {
        String which = call.getString("which", "location");
        int sdk = Build.VERSION.SDK_INT;
        if (("background".equals(which) && sdk < 29) || ("notifications".equals(which) && sdk < 33) || ("bluetooth".equals(which) && sdk < 31)) {
            call.resolve(state());
            return;
        }
        if ("background".equals(which) && !has(Manifest.permission.ACCESS_FINE_LOCATION)) which = "location";
        requestPermissionForAlias(which, call, "permDone");
    }

    @PermissionCallback
    private void permDone(PluginCall call) {
        DayTracker.register(getContext());
        call.resolve(state());
    }

    /** Switch the "Are you driving?" pop-up on or off. */
    @PluginMethod
    public void setPopup(PluginCall call) {
        DrivePopup.setOn(getContext(), Boolean.TRUE.equals(call.getBoolean("on", true)));
        if (DrivePopup.on(getContext())) DayTracker.register(getContext());
        else DayTracker.unregisterIfUnused(getContext());
        call.resolve(state());
    }

    @PluginMethod
    public void openSettings(PluginCall call) {
        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getContext().getPackageName()));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        getContext().startActivity(i);
        call.resolve();
    }

    @SuppressLint("BatteryLife")
    @PluginMethod
    public void battery(PluginCall call) {
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getContext().getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
        } catch (Exception e) {
            Intent i = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
        }
        call.resolve();
    }

    @SuppressLint("MissingPermission")
    @PluginMethod
    public void paired(PluginCall call) {
        if (Build.VERSION.SDK_INT >= 31 && !has("android.permission.BLUETOOTH_CONNECT")) {
            call.reject("Allow Nearby devices first.");
            return;
        }
        JSArray list = new JSArray();
        try {
            BluetoothManager bm = (BluetoothManager) getContext().getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter ad = bm != null ? bm.getAdapter() : null;
            if (ad != null) {
                for (BluetoothDevice d : ad.getBondedDevices()) {
                    JSObject o = new JSObject();
                    o.put("address", d.getAddress());
                    o.put("name", d.getName() != null ? d.getName() : d.getAddress());
                    list.put(o);
                }
            }
        } catch (Exception e) {
            call.reject("Couldn't read Bluetooth devices: " + e.getMessage());
            return;
        }
        JSObject r = new JSObject();
        r.put("devices", list);
        call.resolve(r);
    }

    @PluginMethod
    public void setCars(PluginCall call) {
        JSArray cars = call.getArray("cars", new JSArray());
        TripStore.setCars(getContext(), cars);
        call.resolve(state());
    }

    @PluginMethod
    public void start(PluginCall call) {
        if (!TripService.running()) TripService.start(getContext());
        call.resolve();
    }

    @PluginMethod
    public void stop(PluginCall call) {
        TripService.stop(getContext());
        call.resolve();
    }

    /** The page tells the Android Auto screen about the trip and the saved places. */
    @PluginMethod
    public void carState(PluginCall call) {
        CarState.open = Boolean.TRUE.equals(call.getBoolean("open", false));
        Double st = call.getDouble("startMs");
        CarState.startMs = st != null ? st.longValue() : 0;
        CarState.kind = call.getString("kind", "");
        Double km = call.getDouble("km");
        CarState.km = km != null ? km : -1;
        Integer lim = call.getInt("limit");
        CarState.limit = lim != null ? lim : -1;
        CarState.limitEst = Boolean.TRUE.equals(call.getBoolean("limitEst", false));
        CarState.road = call.getString("road", "");
        JSArray pl = call.getArray("places");
        if (pl != null) CarState.places = pl.toString();
        CarState.changed();
        call.resolve();
    }

    // ---- Watch data from Health Connect ----
    private JSObject hcState() {
        JSObject o = new JSObject();
        boolean av = false, upd = false;
        try { av = HealthBridge.available(getContext()); upd = HealthBridge.needsUpdate(getContext()); } catch (Exception ignored) {}
        o.put("available", av);
        o.put("needsUpdate", upd);
        o.put("granted", av && HealthBridge.granted(getContext()));
        return o;
    }

    @PluginMethod
    public void hcStatus(PluginCall call) { call.resolve(hcState()); }

    @PluginMethod
    public void hcConnect(PluginCall call) {
        try {
            if (!HealthBridge.available(getContext())) {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.apps.healthdata&url=healthconnect%3A%2F%2Fonboarding"));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(i);
                call.resolve(hcState());
                return;
            }
            startActivityForResult(call, HealthBridge.permissionIntent(getContext()), "hcDone");
        } catch (Exception e) {
            call.reject("Couldn't open Health Connect: " + e.getMessage());
        }
    }

    @ActivityCallback
    private void hcDone(PluginCall call, ActivityResult result) { call.resolve(hcState()); }

    @PluginMethod
    public void hcSettings(PluginCall call) {
        try {
            Intent i = new Intent("androidx.health.ACTION_HEALTH_CONNECT_SETTINGS");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
        } catch (Exception e) {
            try {
                Intent i = new Intent("android.health.connect.action.HEALTH_HOME_SETTINGS");
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(i);
            } catch (Exception ignored) {}
        }
        call.resolve();
    }

    @PluginMethod
    public void hcRead(PluginCall call) {
        try {
            JSArray d = call.getArray("days", new JSArray());
            long[] days = new long[d.length()];
            for (int i = 0; i < days.length; i++) days[i] = d.getLong(i);
            long sf = call.getLong("sleepFrom", 0L), st = call.getLong("sleepTo", 0L), hf = call.getLong("hrFrom", 0L), ht = call.getLong("hrTo", 0L);
            call.resolve(new JSObject(HealthBridge.read(getContext(), days, sf, st, hf, ht)));
        } catch (Exception e) {
            call.reject("Couldn't read Health Connect: " + e.getMessage());
        }
    }

    // ---- My day ----
    private JSObject dayState() {
        JSObject o = new JSObject();
        o.put("on", DayTracker.on(getContext()));
        o.put("permission", DayTracker.hasPermission(getContext()));
        return o;
    }

    @PluginMethod
    public void dayStatus(PluginCall call) { call.resolve(dayState()); }

    @PluginMethod
    public void dayEnable(PluginCall call) {
        if (!DayTracker.hasPermission(getContext())) { requestPermissionForAlias("activity", call, "dayPermDone"); return; }
        String err = DayTracker.start(getContext());
        JSObject o = dayState();
        if (err != null) o.put("error", err);
        call.resolve(o);
    }

    @PermissionCallback
    private void dayPermDone(PluginCall call) {
        if (!DayTracker.hasPermission(getContext())) { JSObject o = dayState(); o.put("error", "Physical activity permission is off. Allow it in the app's settings."); call.resolve(o); return; }
        String err = DayTracker.start(getContext());
        JSObject o = dayState();
        if (err != null) o.put("error", err);
        call.resolve(o);
    }

    @PluginMethod
    public void dayDisable(PluginCall call) { DayTracker.stop(getContext()); call.resolve(dayState()); }

    @PluginMethod
    public void daySteps(PluginCall call) { DayTracker.snapshotSteps(getContext(), () -> call.resolve(dayState())); }

    @PluginMethod
    public void drain(PluginCall call) {
        JSONArray a = TripStore.drain(getContext());
        JSObject r = new JSObject();
        try { r.put("events", new JSArray(a.toString())); } catch (Exception e) { r.put("events", new JSArray()); }
        r.put("running", TripService.running());
        call.resolve(r);
    }

    /** One GPS position: a fresh last-known fix, else wait up to 15 s for a new one. */
    @SuppressLint("MissingPermission")
    @PluginMethod
    public void getPosition(PluginCall call) {
        if (!has(Manifest.permission.ACCESS_FINE_LOCATION) && !has(Manifest.permission.ACCESS_COARSE_LOCATION)) {
            call.reject("Location permission is off. Open Phone setup in the app.");
            return;
        }
        LocationManager lm = (LocationManager) getContext().getSystemService(Context.LOCATION_SERVICE);
        Location last = null;
        try { last = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER); } catch (Exception ignored) {}
        if (last != null && System.currentTimeMillis() - last.getTime() < 15_000) { call.resolve(pos(last)); return; }
        final boolean[] done = { false };
        final Location fallback = last;
        final LocationListener[] holder = new LocationListener[1];
        holder[0] = new LocationListener() {
            @Override public void onLocationChanged(Location l) {
                if (done[0]) return;
                if (!LocationManager.GPS_PROVIDER.equals(l.getProvider()) && l.getAccuracy() > 100) return;
                done[0] = true;
                try { lm.removeUpdates(this); } catch (Exception ignored) {}
                call.resolve(pos(l));
            }
            @Override public void onProviderEnabled(String p) {}
            @Override public void onProviderDisabled(String p) {}
            @Override public void onStatusChanged(String p, int s, Bundle b) {}
        };
        main.post(() -> {
            try {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0, 0, holder[0], Looper.getMainLooper());
                if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER))
                    lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 0, 0, holder[0], Looper.getMainLooper());
            } catch (Exception e) {
                if (!done[0]) { done[0] = true; call.reject("The phone couldn't find its location."); }
            }
        });
        main.postDelayed(() -> {
            if (done[0]) return;
            done[0] = true;
            try { lm.removeUpdates(holder[0]); } catch (Exception ignored) {}
            if (fallback != null && System.currentTimeMillis() - fallback.getTime() < 300_000) call.resolve(pos(fallback));
            else call.reject("The phone took too long to find a GPS fix.");
        }, 15_000);
    }

    private static JSObject pos(Location l) {
        JSObject o = new JSObject();
        o.put("lat", l.getLatitude());
        o.put("lng", l.getLongitude());
        o.put("acc", Math.round(l.getAccuracy()));
        o.put("ts", l.getTime() / 1000.0);
        return o;
    }

    /** Save text to a file and open the Android share sheet (save to Drive, email, WhatsApp…). */
    @PluginMethod
    public void share(PluginCall call) {
        String name = call.getString("name", "export.csv").replaceAll("[^A-Za-z0-9._ -]", "_");
        String text = call.getString("text", "");
        String mime = call.getString("mime", "text/csv");
        try {
            File dir = new File(getContext().getCacheDir(), "exports");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            File f = new File(dir, name);
            try (FileOutputStream out = new FileOutputStream(f)) { out.write(text.getBytes(StandardCharsets.UTF_8)); }
            Uri uri = FileProvider.getUriForFile(getContext(), getContext().getPackageName() + ".fileprovider", f);
            Intent s = new Intent(Intent.ACTION_SEND);
            s.setType(mime);
            s.putExtra(Intent.EXTRA_STREAM, uri);
            s.putExtra(Intent.EXTRA_SUBJECT, name);
            s.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent chooser = Intent.createChooser(s, "Save or send " + name);
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            getActivity().startActivity(chooser);
            call.resolve();
        } catch (Exception e) {
            call.reject("Couldn't share the file: " + e.getMessage());
        }
    }

    /** Print the page (Report tab) or save it as PDF with Android's print screen. */
    @PluginMethod
    public void print(PluginCall call) {
        String name = call.getString("name", "Drive report");
        getActivity().runOnUiThread(() -> {
            try {
                PrintManager pm = (PrintManager) getActivity().getSystemService(Context.PRINT_SERVICE);
                WebView wv = getBridge().getWebView();
                pm.print(name, wv.createPrintDocumentAdapter(name), new PrintAttributes.Builder().build());
                call.resolve();
            } catch (Exception e) {
                call.reject("Printing isn't available: " + e.getMessage());
            }
        });
    }
}
