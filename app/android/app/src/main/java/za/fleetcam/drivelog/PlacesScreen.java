package za.fleetcam.drivelog;

import android.content.Intent;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.car.app.CarContext;
import androidx.car.app.CarToast;
import androidx.car.app.Screen;
import androidx.car.app.model.Action;
import androidx.car.app.model.ItemList;
import androidx.car.app.model.ListTemplate;
import androidx.car.app.model.Row;
import androidx.car.app.model.Template;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** Saved places; tapping one starts navigation in the car's navigation app (Waze or Google Maps). */
public class PlacesScreen extends Screen {
    public PlacesScreen(@NonNull CarContext ctx) { super(ctx); }

    private static double dist(double a1, double o1, double a2, double o2) {
        double r = Math.PI / 180, dA = (a2 - a1) * r, dO = (o2 - o1) * r;
        double h = Math.sin(dA / 2) * Math.sin(dA / 2) + Math.cos(a1 * r) * Math.cos(a2 * r) * Math.sin(dO / 2) * Math.sin(dO / 2);
        return 12742 * Math.asin(Math.sqrt(h));
    }

    @NonNull
    @Override
    public Template onGetTemplate() {
        List<JSONObject> list = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(CarState.places == null ? "[]" : CarState.places);
            for (int i = 0; i < a.length(); i++) { JSONObject o = a.optJSONObject(i); if (o != null) list.add(o); }
        } catch (Exception ignored) {}
        final boolean here = TripService.lastFixMs > 0;
        if (here) list.sort((x, y) -> Double.compare(
                dist(TripService.lastLat, TripService.lastLng, x.optDouble("lat"), x.optDouble("lng")),
                dist(TripService.lastLat, TripService.lastLng, y.optDouble("lat"), y.optDouble("lng"))));
        ItemList.Builder items = new ItemList.Builder();
        if (list.isEmpty()) items.setNoItemsMessage("No saved places yet. Save places in the app on the phone.");
        int n = 0;
        for (JSONObject p : list) {
            if (n++ >= 6) break;
            final String name = p.optString("name", "Place");
            final double lat = p.optDouble("lat"), lng = p.optDouble("lng");
            String txt = p.optString("type", "");
            if (here) txt = String.format(Locale.US, "%.1f km away", dist(TripService.lastLat, TripService.lastLng, lat, lng)) + (txt.isEmpty() ? "" : " · " + txt);
            Row.Builder r = new Row.Builder().setTitle(name).setOnClickListener(() -> navigate(name, lat, lng));
            if (!txt.isEmpty()) r.addText(txt);
            items.addItem(r.build());
        }
        return new ListTemplate.Builder().setSingleList(items.build()).setTitle("Navigate to")
                .setHeaderAction(Action.BACK).build();
    }

    private void navigate(String name, double lat, double lng) {
        try {
            Uri u = Uri.parse(String.format(Locale.US, "geo:%.6f,%.6f?q=%.6f,%.6f(%s)", lat, lng, lat, lng, Uri.encode(name)));
            getCarContext().startCarApp(new Intent(CarContext.ACTION_NAVIGATE, u));
        } catch (Exception e) {
            CarToast.makeText(getCarContext(), "Couldn't open navigation.", CarToast.LENGTH_LONG).show();
        }
    }
}
