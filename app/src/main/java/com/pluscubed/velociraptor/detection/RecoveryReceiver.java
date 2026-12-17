package com.pluscubed.velociraptor.detection;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** Boot/update are hints; the accessibility rebind also independently recovers. */
public class RecoveryReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) return;
        Log.i("VeloRecovery", "System event: " + action);
        // Do not directly start a location foreground service from a receiver:
        // Android may reject it. Wait for the system-bound accessibility service.
        AppDetectionService detection = AppDetectionService.get();
        if (detection != null) detection.requestRecovery(action);
    }
}
