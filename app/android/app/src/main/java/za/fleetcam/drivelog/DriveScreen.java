package za.fleetcam.drivelog;

import android.os.Handler;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.car.app.CarContext;
import androidx.car.app.CarToast;
import androidx.car.app.Screen;
import androidx.car.app.model.Action;
import androidx.car.app.model.ActionStrip;
import androidx.car.app.model.CarColor;
import androidx.car.app.model.Pane;
import androidx.car.app.model.PaneTemplate;
import androidx.car.app.model.Row;
import androidx.car.app.model.Template;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import org.json.JSONObject;

/** One screen: speed, road limit, trip timer, and Business / Private / End drive buttons. */
public class DriveScreen extends Screen implements DefaultLifecycleObserver {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override public void run() { invalidate(); handler.postDelayed(this, 3000); }
    };

    public DriveScreen(@NonNull CarContext ctx) {
        super(ctx);
        getLifecycle().addObserver(this);
    }

    @Override public void onStart(@NonNull LifecycleOwner owner) {
        CarState.listener = () -> handler.post(this::invalidate);
        handler.post(tick);
    }

    @Override public void onStop(@NonNull LifecycleOwner owner) {
        handler.removeCallbacks(tick);
        CarState.listener = null;
    }

    private boolean driving() { return CarState.open || TripService.running(); }

    @NonNull
    @Override
    public Template onGetTemplate() {
        boolean drv = driving();
        long now = System.currentTimeMillis();
        String speedTxt = "–";
        Integer speed = null;
        if (TripService.lastFixMs > 0 && now - TripService.lastFixMs < 30_000 && TripService.lastSpeed >= 0) {
            speed = (int) Math.round(TripService.lastSpeed);
            speedTxt = speed + " km/h";
        }
        String limTxt = CarState.limit > 0 ? "limit " + CarState.limit + (CarState.limitEst ? " (guessed)" : "") : "limit unknown";
        boolean over = speed != null && CarState.limit > 0 && speed > CarState.limit;
        String speedLine = drv ? speedTxt + " · " + limTxt + (over ? " · OVER THE LIMIT" : "") : "–";

        String driveLine;
        if (drv) {
            long start = CarState.startMs > 0 ? CarState.startMs : TripService.startedMs;
            long mins = start > 0 ? Math.max(0, (now - start) / 60000) : 0;
            driveLine = "Driving for " + (mins / 60) + ":" + String.format(java.util.Locale.US, "%02d", mins % 60)
                    + (CarState.km >= 0 ? " · " + String.format(java.util.Locale.US, "%.1f", CarState.km) + " km" : "");
        } else {
            driveLine = "Not driving. A drive starts by itself when the phone connects to the car.";
        }
        String k = CarState.kind == null ? "" : CarState.kind;
        String tripLine = drv ? (k.isEmpty() ? "Business or private? Tap one." : "This trip is " + k + ".") : "–";

        Row.Builder r1 = new Row.Builder().setTitle("Speed").addText(speedLine);
        Row.Builder r2 = new Row.Builder().setTitle("Drive").addText(driveLine);
        Row.Builder r3 = new Row.Builder().setTitle("Trip").addText(tripLine);
        Pane.Builder pane = new Pane.Builder().addRow(r1.build()).addRow(r2.build()).addRow(r3.build());

        ActionStrip.Builder strip = new ActionStrip.Builder();
        if (drv) {
            pane.addAction(kindAction("Business", k));
            pane.addAction(kindAction("Private", k));
            strip.addAction(new Action.Builder().setTitle("Places").setOnClickListener(this::openPlaces).build());
            strip.addAction(new Action.Builder().setTitle("End drive").setOnClickListener(this::endDrive).build());
        } else {
            pane.addAction(new Action.Builder().setTitle("Start drive").setBackgroundColor(CarColor.GREEN)
                    .setOnClickListener(this::startDrive).build());
            strip.addAction(new Action.Builder().setTitle("Places").setOnClickListener(this::openPlaces).build());
        }
        return new PaneTemplate.Builder(pane.build())
                .setTitle("Drive Log")
                .setHeaderAction(Action.APP_ICON)
                .setActionStrip(strip.build())
                .build();
    }

    private void openPlaces() { getScreenManager().push(new PlacesScreen(getCarContext())); }

    private Action kindAction(String kind, String current) {
        Action.Builder b = new Action.Builder().setTitle(kind).setOnClickListener(() -> setKind(kind));
        if (kind.equals(current)) b.setBackgroundColor(CarColor.BLUE);
        return b.build();
    }

    private void setKind(String kind) {
        CarState.kind = kind;
        try {
            JSONObject o = new JSONObject();
            o.put("type", "kind");
            o.put("kind", kind);
            o.put("ts", System.currentTimeMillis() / 1000.0);
            TripStore.add(getCarContext(), o);
        } catch (Exception ignored) {}
        CarToast.makeText(getCarContext(), kind + " saved" + ("Business".equals(kind) ? ". Add the reason on the phone later." : "."), CarToast.LENGTH_SHORT).show();
        invalidate();
    }

    private void endDrive() {
        if (TripService.running()) TripService.endDrive(getCarContext());
        else TripStore.event(getCarContext(), "carEnd", System.currentTimeMillis());
        CarState.open = false;
        CarToast.makeText(getCarContext(), "Drive ended.", CarToast.LENGTH_SHORT).show();
        invalidate();
    }

    private void startDrive() {
        TripStore.event(getCarContext(), "carStart", System.currentTimeMillis());
        TripService.start(getCarContext());
        CarState.open = true;
        CarState.startMs = System.currentTimeMillis();
        CarState.kind = "";
        CarState.km = -1;
        CarToast.makeText(getCarContext(), "Drive started.", CarToast.LENGTH_SHORT).show();
        invalidate();
    }
}
