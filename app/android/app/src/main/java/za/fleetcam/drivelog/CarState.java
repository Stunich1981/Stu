package za.fleetcam.drivelog;

/** What the page last told us about the trip, for the Android Auto screen. */
public final class CarState {
    private CarState() {}
    public static volatile boolean open = false;
    public static volatile long startMs = 0;
    public static volatile String kind = "";
    public static volatile double km = -1;
    public static volatile int limit = -1;
    public static volatile boolean limitEst = false;
    public static volatile String road = "";
    /** Saved places as JSON [{name,type,lat,lng}]. */
    public static volatile String places = "[]";
    public static volatile Runnable listener;

    public static void changed() {
        Runnable r = listener;
        if (r != null) r.run();
    }
}
