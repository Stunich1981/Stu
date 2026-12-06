package za.fleetcam.drivelog;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * A small queue of events (car connected, car disconnected, GPS fixes) kept in a file,
 * so nothing is lost when the web page isn't running. The page drains it when it runs.
 */
public final class TripStore {
    private static final Object LOCK = new Object();
    private static final String FILE = "drive-queue.jsonl";
    private static final String PREFS = "drivelog";

    private TripStore() {}

    public static void add(Context ctx, JSONObject ev) {
        synchronized (LOCK) {
            try (FileOutputStream out = new FileOutputStream(new File(ctx.getFilesDir(), FILE), true)) {
                out.write((ev.toString() + "\n").getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) {}
        }
        DriveLogPlugin.ping();
    }

    public static void event(Context ctx, String type, long ms) { event(ctx, type, ms, null); }

    public static void event(Context ctx, String type, long ms, String address) {
        try {
            JSONObject o = new JSONObject();
            o.put("type", type);
            o.put("ts", ms / 1000.0);
            if (address != null) o.put("address", address);
            add(ctx, o);
        } catch (Exception ignored) {}
    }

    public static JSONArray drain(Context ctx) {
        JSONArray arr = new JSONArray();
        synchronized (LOCK) {
            File f = new File(ctx.getFilesDir(), FILE);
            if (!f.exists()) return arr;
            try {
                for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                    line = line.trim();
                    if (line.isEmpty()) continue;
                    try { arr.put(new JSONObject(line)); } catch (Exception ignored) {}
                }
            } catch (Exception ignored) {}
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
        return arr;
    }

    public static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Car Bluetooth devices, stored as a JSON array of {address, name}. */
    public static JSONArray cars(Context ctx) {
        try { return new JSONArray(prefs(ctx).getString("cars", "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    public static void setCars(Context ctx, JSONArray cars) {
        prefs(ctx).edit().putString("cars", cars.toString()).apply();
    }

    public static boolean isCar(Context ctx, String address) {
        if (address == null) return false;
        JSONArray c = cars(ctx);
        for (int i = 0; i < c.length(); i++) {
            JSONObject o = c.optJSONObject(i);
            if (o != null && address.equalsIgnoreCase(o.optString("address"))) return true;
        }
        return false;
    }
}
