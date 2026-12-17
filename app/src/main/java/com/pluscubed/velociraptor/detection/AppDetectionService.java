package com.pluscubed.velociraptor.detection;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Log;

import androidx.core.util.Pair;

import com.pluscubed.velociraptor.BuildConfig;
import com.pluscubed.velociraptor.limit.LimitService;
import com.pluscubed.velociraptor.utils.LimitedSizeQueue;
import com.pluscubed.velociraptor.utils.PrefUtils;
import com.pluscubed.velociraptor.utils.Utils;

import java.util.ListIterator;
import java.util.Set;

import timber.log.Timber;

public class AppDetectionService extends AccessibilityService {

    public static final String GOOGLE_MAPS_PACKAGE = "com.google.android.apps.maps";
    private static AppDetectionService INSTANCE;

    private static final String TAG = "VeloRecovery";
    private final Handler recoveryHandler = new Handler(Looper.getMainLooper());
    private boolean wakeReceiverRegistered;
    private final BroadcastReceiver wakeReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                recoveryHandler.removeCallbacksAndMessages(null);
            } else {
                requestRecovery(intent.getAction());
            }
        }
    };

    private Set<String> enabledApps;
    private boolean isGmapsNavigating;

    //time and whether opened
    private LimitedSizeQueue<Pair<Long, Boolean>> pastEvents;

    public static AppDetectionService get() {
        return INSTANCE;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        INSTANCE = this;
        isGmapsNavigating = false;
        pastEvents = new LimitedSizeQueue<>(5);
        updateSelectedApps();
        if (!wakeReceiverRegistered) {
            IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_USER_PRESENT);
            filter.addAction(Intent.ACTION_USER_UNLOCKED);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(wakeReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(wakeReceiver, filter);
            }
            wakeReceiverRegistered = true;
        }
        requestRecovery("accessibility connected");
    }

    @Override
    public void onDestroy() {
        recoveryHandler.removeCallbacksAndMessages(null);
        if (wakeReceiverRegistered) {
            unregisterReceiver(wakeReceiver);
            wakeReceiverRegistered = false;
        }
        INSTANCE = null;
        super.onDestroy();
    }

    /**
     * Recover only for a currently visible, selected app. Never resurrect an
     * overlay using a stale package saved before the head unit went to sleep.
     */
    public String recoveryPackage() {
        PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
        if (power == null || !power.isInteractive()
                || !PrefUtils.isTermsAccepted(this)
                || !Utils.INSTANCE.isLocationPermissionGranted(this)
                || !Settings.canDrawOverlays(this)) {
            return null;
        }
        AccessibilityNodeInfo root = null;
        try {
            root = getRootInActiveWindow();
            if (root == null || root.getPackageName() == null) return null;
            String name = root.getPackageName().toString();
            // The settings activity already manages its own service, including
            // deliberately stopping it while importing an offline database.
            if (name.equals(BuildConfig.APPLICATION_ID)) return null;
            if (!PrefUtils.getApps(this).contains(name)) return null;
            if (GOOGLE_MAPS_PACKAGE.equals(name)
                    && PrefUtils.isGmapsOnlyInNavigation(this) && !isGmapsNavigating) return null;
            return name;
        } catch (RuntimeException e) {
            Log.w(TAG, "Active window not ready", e);
            return null;
        } finally {
            if (root != null) root.recycle();
        }
    }

    /** Bounded retries on real wake/rebind events; no alarm or wake lock. */
    public void requestRecovery(String reason) {
        recoveryHandler.removeCallbacksAndMessages(null);
        Log.i(TAG, "Recovery requested: " + reason);
        for (long delay : new long[]{0L, 1000L, 3000L, 8000L, 15000L}) {
            recoveryHandler.postDelayed(this::recoverIfNeeded, delay);
        }
    }

    private void recoverIfNeeded() {
        String name = recoveryPackage();
        if (name == null || LimitService.isHealthyFor(name)) return;
        Intent intent = new Intent(this, LimitService.class);
        intent.putExtra(LimitService.EXTRA_FOREGROUND_PACKAGE, name);
        intent.putExtra(LimitService.EXTRA_RECOVER, true);
        try {
            Log.i(TAG, "Recovering selected app: " + name);
            startService(intent);
        } catch (RuntimeException e) {
            Log.w(TAG, "Recovery start rejected; will retry on next event", e);
        }
    }

    public void updateSelectedApps() {
        enabledApps = PrefUtils.getApps(this);
    }

    public void setGmapsNavigating(boolean gmapsNavigating) {
        this.isGmapsNavigating = gmapsNavigating;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event.getPackageName() == null || event.getClassName() == null) {
            return;
        }

        if (BuildConfig.DEBUG)
            Timber.d(event.toString());

        ComponentName componentName = new ComponentName(
                event.getPackageName().toString(),
                event.getClassName().toString()
        );

        long eventTime = event.getEventTime();
        try {
            event.recycle();
        } catch (Exception ignored) {
        }

        boolean isActivity = componentName.getPackageName().toLowerCase().contains("activity")
                || tryGetActivity(componentName) != null;

        if (!isActivity && !componentName.getPackageName().equals(GOOGLE_MAPS_PACKAGE)) {
            if (PrefUtils.getApps(this).contains(componentName.getPackageName())
                    && !LimitService.isHealthyFor(componentName.getPackageName())) {
                // Some launchers emit only a window event on resume, not a new Activity.
                recoverIfNeeded();
            }
            return;
        }

        Intent intent = new Intent(this, LimitService.class);
        intent.putExtra(LimitService.EXTRA_FOREGROUND_PACKAGE, componentName.getPackageName());

        if (enabledApps == null) {
            updateSelectedApps();
        }
        boolean shouldStartService = enabledApps.contains(componentName.getPackageName());

        if (componentName.getPackageName().equals(GOOGLE_MAPS_PACKAGE) && PrefUtils.isGmapsOnlyInNavigation(this) && !isGmapsNavigating) {
            shouldStartService = false;
        }

        if (componentName.getPackageName().equals(BuildConfig.APPLICATION_ID)) {
            shouldStartService = true;
        }

        // Check 5 previous events - if within 200ms and launched the service, don't close
        ListIterator<Pair<Long, Boolean>> iterator = pastEvents.listIterator(pastEvents.size());
        while (iterator.hasPrevious()) {
            Pair<Long, Boolean> pastEvent = iterator.previous();
            if (pastEvent.second && Math.abs(eventTime - pastEvent.first) < 200) {
                shouldStartService = true;
            }
        }

        if (!shouldStartService) {
            intent.putExtra(LimitService.EXTRA_CLOSE, true);
        } else if (!LimitService.isHealthyFor(componentName.getPackageName())) {
            intent.putExtra(LimitService.EXTRA_RECOVER, true);
        }
        pastEvents.add(new Pair<>(eventTime, shouldStartService));

        try {
            startService(intent);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private ActivityInfo tryGetActivity(ComponentName componentName) {
        try {
            return getPackageManager().getActivityInfo(componentName, 0);
        } catch (PackageManager.NameNotFoundException ignore) {
        } catch (Exception e) {
            e.printStackTrace();
        }
        return null;
    }

    @Override
    public void onInterrupt() {}
}
