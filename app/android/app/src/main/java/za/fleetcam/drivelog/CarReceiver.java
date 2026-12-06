package za.fleetcam.drivelog;

import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Starts a drive when the chosen car's Bluetooth connects, ends it when it disconnects. */
public class CarReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        String action = intent.getAction();
        BluetoothDevice d;
        if (android.os.Build.VERSION.SDK_INT >= 33) d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
        else d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
        if (d == null || !TripStore.isCar(ctx, d.getAddress())) return;
        if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)) TripService.carConnected(ctx, d.getAddress());
        else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) TripService.carDisconnected(ctx);
    }
}
