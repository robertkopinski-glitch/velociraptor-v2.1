
package com.pluscubed.velociraptor.limit

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.location.Location
import android.location.LocationManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.pluscubed.velociraptor.detection.AppDetectionService
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.location.*
import com.pluscubed.velociraptor.BuildConfig
import com.pluscubed.velociraptor.R
import com.pluscubed.velociraptor.api.LimitFetcher
import com.pluscubed.velociraptor.api.LimitResponse
import com.pluscubed.velociraptor.settings.SettingsActivity
import com.pluscubed.velociraptor.utils.NotificationUtils
import com.pluscubed.velociraptor.utils.PrefUtils
import com.pluscubed.velociraptor.utils.Utils
import com.pluscubed.velociraptor.widget.SpeedLimitWidget
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import com.pluscubed.velociraptor.can.NissanTsrCanSender
import com.pluscubed.velociraptor.can.TsrDisplayState
import kotlinx.coroutines.*
import timber.log.Timber
import java.util.*
import kotlin.math.roundToInt

class LimitService : LifecycleService() {
    private var speedLimitViewType = -1
    private var speedLimitView: LimitView? = null

    private var debuggingRequestInfo: String? = null

    private var fusedLocationClient: FusedLocationProviderClient? = null
    private var locationCallback: LocationCallback? = null

    private var speedLimitJob: Job? = null

    private var currentLimitResponse: LimitResponse? = null
    private var lastLocationWithSpeed: Location? = null
    private var lastLocationWithFetchAttempt: Location? = null

    private val displayWarning = DisplaySpeedWarning()
    private var renderedLimitKmh = -1
    private var limitFetcher: LimitFetcher? = null

    private var isRunning: Boolean = false
    private var notificationStarted = false
    private var isStartedFromNotification: Boolean = false
    private var isLimitHidden: Boolean = false
    private var foregroundPackage: String? = null
    private val displayState = LimitDisplayState()
    private val displayHandler = Handler(Looper.getMainLooper())
    private val expireDisplay: Runnable = Runnable { updateLimitView() }
    private var lastRenderedLimitText: String? = null
    // Independent main-thread UI refresh. Does not call updateLimitView or TX.
    private val tsrDisplayRefresh = object : Runnable {
        override fun run() {
            if (!isRunning) return
            renderLimitOnly(force = false)
            displayHandler.postDelayed(this, 250L)
        }
    }
        // --- Nissan Qashqai J11 CAN2 (UCAN) integráció ---
    private val canSender = NissanTsrCanSender()
    private var usbConnection: UsbDeviceConnection? = null
    private var usbInterface: UsbInterface? = null
    private var usbReceiverRegistered = false
    private var lastUcanConnectAttemptMs = 0L

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED,
                ACTION_USB_PERMISSION -> connectUcanIfAvailable()
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val dev = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    }
                    if (dev != null && dev.vendorId == 0x1D50 && dev.productId == 0x606F) {
                        disconnectUcan()
                    }
                }
            }
        }
    }


    override fun onBind(intent: Intent): IBinder? {
        super.onBind(intent)
        return null
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
    }

    @SuppressLint("InflateParams")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val command = intent ?: run {
            val name = AppDetectionService.get()?.recoveryPackage()
            if (name == null) {
                stopSelf()
                return START_NOT_STICKY
            }
            Log.i("VeloRecovery", "Sticky service restart: $name")
            Intent(this, LimitService::class.java)
                .putExtra(EXTRA_FOREGROUND_PACKAGE, name)
                .putExtra(EXTRA_RECOVER, true)
        }
        run {
            if (!isStartedFromNotification && command.getBooleanExtra(EXTRA_CLOSE, false)
                || command.getBooleanExtra(EXTRA_NOTIF_CLOSE, false)
            ) {
                onStop()
                stopSelf()
                return START_NOT_STICKY
            }

            if (!prequisitesMet()) return START_NOT_STICKY
            if (!notificationStarted) {
                try {
                    startNotification()
                    notificationStarted = true
                } catch (e: RuntimeException) {
                    Log.w("VeloRecovery", "Foreground start rejected", e)
                    stopSelf()
                    return START_NOT_STICKY
                }
            }

            if (command.hasExtra(EXTRA_FOREGROUND_PACKAGE)) {
                foregroundPackage = command.getStringExtra(EXTRA_FOREGROUND_PACKAGE)
            }
            val isAgama = foregroundPackage == SpeedLimitWidget.AGAMA_PACKAGE
            val viewType = command.getIntExtra(EXTRA_VIEW, VIEW_FLOATING)
            val recoverDetached = command.getBooleanExtra(EXTRA_RECOVER, false)
                && (speedLimitView as? FloatingView)?.isWindowAttached() != true
            if (speedLimitView == null || viewType != speedLimitViewType || recoverDetached) {
                speedLimitView?.stop()
                speedLimitViewType = viewType

                when (speedLimitViewType) {
                    VIEW_FLOATING -> speedLimitView = FloatingView(this, isAgama)
                }
                if (isRunning) {
                    updateLimitView()
                    updateSpeedometer(lastLocationWithSpeed)
                }
            } else {
                (speedLimitView as? FloatingView)?.setAgamaForeground(isAgama)
            }

            if (command.extras != null && command.extras!!.containsKey(EXTRA_HIDE_LIMIT)) {
                isLimitHidden = command.getBooleanExtra(EXTRA_HIDE_LIMIT, false)
                if (isLimitHidden) {
                    speedLimitJob?.cancel()
                    currentLimitResponse = null
                    displayState.reset()
                    updateLimitView()
                }
            }

            if (command.getBooleanExtra(EXTRA_NOTIF_START, false)) {
                isStartedFromNotification = true
            } else if (command.getBooleanExtra(EXTRA_PREF_CHANGE, false)) {
                speedLimitView?.updatePrefs()

                forceRefetch()
                updateLimitView()
                updateSpeedometer(lastLocationWithSpeed)
            }
        }

        applyLimitVisibility()
        if (speedLimitView == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (isRunning) return START_STICKY

        isRunning = true
        displayHandler.post(tsrDisplayRefresh)

        debuggingRequestInfo = ""

        limitFetcher = LimitFetcher(this)
             registerUsbReceiver()
     connectUcanIfAvailable()

        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)

        val locationRequest = LocationRequest()
        locationRequest.interval = 500L
        locationRequest.fastestInterval = 500L
        locationRequest.priority = LocationRequest.PRIORITY_HIGH_ACCURACY

        locationCallback = object : LocationCallback() {
            override fun onLocationResult(locationResult: LocationResult) {
                super.onLocationResult(locationResult)
                locationResult.lastLocation?.let { onLocationChanged(it) }
            }
        }

        try {
            fusedLocationClient!!.requestLocationUpdates(
                locationRequest,
                locationCallback!!,
                Looper.myLooper()
            ).addOnFailureListener { error ->
                Log.w("VeloRecovery", "Location registration failed", error)
                if (activeInstance === this && isRunning) stopSelf()
            }
        } catch (e: SecurityException) {
            Log.w("VeloRecovery", "Location registration rejected", e)
            stopSelf()
            return START_NOT_STICKY
        }

        return START_STICKY
    }

    private fun forceRefetch() {
        speedLimitJob?.cancel()

        lastLocationWithFetchAttempt = null
    }

    private fun startNotification() {
        val notificationIntent = Intent(this, SettingsActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            PENDING_SETTINGS,
            notificationIntent,
            PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        NotificationUtils.initChannels(this)
        val notification = NotificationCompat.Builder(this, NotificationUtils.CHANNEL_RUNNING)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_content))
            .setPriority(Notification.PRIORITY_MIN)
            .setSmallIcon(R.drawable.ic_speedometer_notif)
            .setContentIntent(pendingIntent)
            .build()

        startForeground(NOTIFICATION_FOREGROUND, notification)
    }

    private fun prequisitesMet(): Boolean {
        if (!PrefUtils.isTermsAccepted(this)) {
            if (BuildConfig.VERSION_CODE > PrefUtils.getVersionCode(this)) {
                showWarningNotification(R.string.terms_warning)
            }
            stopSelf()
            return false
        } else {
            dismissWarningNotification(R.string.terms_warning)
        }

        if (!Utils.isLocationPermissionGranted(this@LimitService)
            || !Settings.canDrawOverlays(this)
        ) {
            showWarningNotification(R.string.permissions_warning)
            stopSelf()
            return false
        } else {
            dismissWarningNotification(R.string.permissions_warning)
        }

        val manager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        if (!manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            showWarningNotification(R.string.location_settings_warning)
        } else {
            dismissWarningNotification(R.string.location_settings_warning)
        }

        // Offline mode does not require an internet connection.
        dismissWarningNotification(R.string.network_warning)

        return true
    }

    @Synchronized
    private fun onLocationChanged(location: Location) {
        updateSpeedometer(location)
        updateDebuggingText(location, null, null)

        val speedLimitInactive =
            speedLimitJob == null || !speedLimitJob!!.isActive

        val showLimits = PrefUtils.getShowLimits(this@LimitService)
        val hasWidget = SpeedLimitWidget.hasWidgets(this)
        applyLimitVisibility()

        val fetcher = limitFetcher
        if (fetcher != null && speedLimitInactive && !isLimitHidden && (showLimits || hasWidget)) {
            speedLimitJob = lifecycleScope.launch {
                try {
                    val limitResponse = withContext(Dispatchers.IO) {
                        fetcher.getSpeedLimit(location)
                    }

                    currentLimitResponse = if (
                        !limitResponse.isEmpty &&
                        limitResponse.speedLimit > 0 &&
                        limitResponse.error == null
                    ) {
                        limitResponse
                    } else {
                        null
                    }

                    // Keep the original offline grace. The warning follows the same
                    // presentation snapshot as the sign, independently of CAN TX.
                    if (limitResponse.error != null) {
                        displayState.reset()
                    } else {
                        displayState.accept(getCurrentSpeedLimit(), SystemClock.elapsedRealtime())
                    }
                    updateLimitView()
                    updateSpeedometer(lastLocationWithSpeed ?: location)

                    updateDebuggingText(location, limitResponse, null)

                    lastLocationWithFetchAttempt = location

                } catch (ignore: CancellationException) {
                    throw ignore

                } catch (e: Exception) {
                    Timber.d(e)

                    currentLimitResponse = null
                    displayState.reset()

                    updateLimitView()
                    updateSpeedometer(lastLocationWithSpeed ?: location)
                    updateDebuggingText(location, null, e)

                    lastLocationWithFetchAttempt = location
                }
            }
        }
    }

    private fun updateDebuggingText(
        location: Location,
        limitResponse: LimitResponse?,
        error: Throwable?
    ) {
        if (!PrefUtils.isDebuggingEnabled(this)) {
            debuggingRequestInfo = ""
            return
        }

        var text = "Location: $location\n"

        if (lastLocationWithFetchAttempt != null) {
            text += "Time since: " +
                (System.currentTimeMillis() - lastLocationWithFetchAttempt!!.time) +
                "\n"
        }

        if (error == null && limitResponse != null) {
            debuggingRequestInfo = limitResponse.debugInfo
        } else if (error != null) {
            debuggingRequestInfo = "Catastrophic error: $error"
        }

        text += debuggingRequestInfo
        text += "\n\nYou can turn off this window in the Velociraptor app"

        speedLimitView?.setDebuggingText(text)
    }

    private fun applyLimitVisibility() {
        speedLimitView?.hideLimit(isLimitHidden)
    }

    private fun updateLimitView() {
        val now = SystemClock.elapsedRealtime()
        if (displayState.expire(now)) {
            currentLimitResponse = null
            updateSpeedometer(lastLocationWithSpeed)
        }
        val speedLimit = displayState.displayedLimit
        renderLimitOnly(force = true)
             val effectiveSpeed = if (speedLimit > 0 && !isLimitHidden) speedLimit else 0
     val debug = currentLimitResponse?.debugInfo ?: ""
     val isUrban = when {
         debug.contains("Belterület", ignoreCase = true) -> true
         debug.contains("Külterület", ignoreCase = true) -> false
         else -> effectiveSpeed in 1..50
     }
             if (!canSender.isRunning) {
            val nowMs = SystemClock.elapsedRealtime()
            if (nowMs - lastUcanConnectAttemptMs > 5000L) {
                lastUcanConnectAttemptMs = nowMs
                connectUcanIfAvailable()
            }
        }

     canSender.updateSpeedLimit(effectiveSpeed, isUrban)

        displayHandler.removeCallbacks(expireDisplay)
        if (!isLimitHidden) {
            displayState.expiresAtMs?.let { deadline ->
                // Repeated unknown matches keep the original absolute deadline.
                displayHandler.postDelayed(expireDisplay,
                    (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            }
        }
    }

    // This is the only TSR consumer. Offline displayState and TX inputs are never changed here.
    private fun renderLimitOnly(force: Boolean) {
        val enabled = PrefUtils.isTsrDisplayEnabled(this)
        val tsrKmh = if (enabled) canSender.getActiveClusterSpeedKmh() else 0
        val speedLimit = TsrDisplayState.selectDisplayLimit(
            enabled, tsrKmh, displayState.displayedLimit
        )
        renderedLimitKmh = if (speedLimit > 0 && !isLimitHidden) speedLimit else -1
        val text = if (renderedLimitKmh > 0) convertToUiSpeed(renderedLimitKmh).toString() else "--"
        if (force || text != lastRenderedLimitText) {
            speedLimitView?.setLimit(text)
            SpeedLimitWidget.publish(this, text)
            lastRenderedLimitText = text
        }
        // Refresh alert even when only the received TSR result changes.
        updateDisplayWarning(lastLocationWithSpeed)
    }

    private fun updateSpeedometer(location: Location?) {
        if (location == null || !location.hasSpeed()) {
            return
        }

        val metersPerSeconds = location.speed

        val kmhSpeed =
            (metersPerSeconds.toDouble() * 60.0 * 60.0 / 1000).roundToInt()

        val speedometerPercentage =
            (kmhSpeed.toFloat() / 240 * 100).roundToInt()

        speedLimitView?.setSpeed(
            convertToUiSpeed(kmhSpeed),
            speedometerPercentage
        )

        lastLocationWithSpeed = location
        updateDisplayWarning(location)
    }

    // Only the rendered limit snapshot is used here, never the CAN TX input.
    private fun updateDisplayWarning(location: Location?) {
        val ageNs = if (location != null) {
            SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos
        } else Long.MAX_VALUE
        val speedKmh = if (location != null && location.hasSpeed()
            && ageNs in 0L..3_000_000_000L && location.speed.isFinite() && location.speed >= 0f) {
            (location.speed.toDouble() * 60.0 * 60.0 / 1000).roundToInt()
        } else -1

        val beep = displayWarning.update(
            renderedLimitKmh,
            speedKmh,
            PrefUtils.getSpeedingPercent(this),
            PrefUtils.getSpeedingConstant(this),
            PrefUtils.getToleranceMode(this),
            PrefUtils.isBeepAlertEnabled(this),
            SystemClock.elapsedRealtime()
        )
        speedLimitView?.setSpeeding(displayWarning.isSpeeding())
        if (beep) Utils.playBeeps()
    }

    private fun getCurrentSpeedLimit() =
        currentLimitResponse?.speedLimit ?: -1

    private fun convertToUiSpeed(kmhSpeed: Int): Int {
        var speed = kmhSpeed

        if (!PrefUtils.getUseMetric(this)) {
            speed = Utils.convertKmhToMph(speed)
        }

        return speed
    }

    private fun showWarningNotification(stringRes: Int) {
        val notificationIntent = Intent(this, SettingsActivity::class.java)

        val pendingIntent = PendingIntent.getActivity(
            this,
            PENDING_SETTINGS,
            notificationIntent,
            PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        NotificationUtils.initChannels(this)

        val notificationText = getString(stringRes)

        val notification = NotificationCompat.Builder(this, NotificationUtils.CHANNEL_WARNINGS)
            .setContentTitle(getString(R.string.warning_notif_title))
            .setContentText(notificationText)
            .setPriority(Notification.PRIORITY_LOW)
            .setSmallIcon(R.drawable.ic_speedometer_notif)
            .setContentIntent(pendingIntent)
            .setStyle(NotificationCompat.BigTextStyle().bigText(notificationText))
            .build()

        val manager =
            getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        manager.notify(stringRes, notification)
    }

    private fun dismissWarningNotification(stringRes: Int) {
        val manager =
            getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        manager.cancel(stringRes)
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        onStop()
        super.onDestroy()
    }

    private fun onStop() {
        displayHandler.removeCallbacks(tsrDisplayRefresh)
        lastRenderedLimitText = null
        renderedLimitKmh = -1
        displayWarning.reset()
        speedLimitJob?.cancel()
        unregisterUsbReceiver()
        disconnectUcan()
        speedLimitJob = null
        currentLimitResponse = null
        displayState.reset()
        displayHandler.removeCallbacks(expireDisplay)
        SpeedLimitWidget.publish(this, "--")

        // Close the old database off the UI thread after any in-flight lookup.
        val oldFetcher = limitFetcher
        limitFetcher = null
        if (oldFetcher != null) {
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    oldFetcher.close()
                } catch (e: Exception) {
                    Timber.d(e)
                }
            }
        }

        if (fusedLocationClient != null) {
            try {
                fusedLocationClient!!.removeLocationUpdates(locationCallback!!)
            } catch (ignore: SecurityException) {}
        }

        if (speedLimitView != null) {
            speedLimitView!!.stop()
        }

        isRunning = false
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)

        if (speedLimitView != null) {
            speedLimitView!!.changeConfig()
        }
    }
 private fun registerUsbReceiver() {
     if (usbReceiverRegistered) return
     val filter = IntentFilter().apply {
         addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
         addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
         addAction(ACTION_USB_PERMISSION)
     }
     if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
         registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
     } else {
         registerReceiver(usbReceiver, filter)
     }
     usbReceiverRegistered = true
 }

 private fun unregisterUsbReceiver() {
     if (!usbReceiverRegistered) return
     try {
         unregisterReceiver(usbReceiver)
     } catch (ignore: Exception) {}
     usbReceiverRegistered = false
 }

 private fun connectUcanIfAvailable() {
     if (canSender.isRunning) return
     val usbManager = getSystemService(Context.USB_SERVICE) as? UsbManager ?: return
     val ucan = usbManager.deviceList.values.firstOrNull {
         it.vendorId == 0x1D50 && it.productId == 0x606F
     } ?: return

     if (!usbManager.hasPermission(ucan)) {
         val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
         val pi = PendingIntent.getBroadcast(this, 0, Intent(ACTION_USB_PERMISSION), flags)
         usbManager.requestPermission(ucan, pi)
         return
     }

     try {
         val iface = ucan.getInterface(0)
         val conn = usbManager.openDevice(ucan) ?: return
         if (!conn.claimInterface(iface, true)) {
             conn.close()
             return
         }
         usbInterface = iface
         usbConnection = conn
         canSender.start(conn, iface)
         Log.i("VeloCAN", "UCAN csatlakoztatva, 0x5C6 adás aktív.")
     } catch (e: Exception) {
         Log.e("VeloCAN", "UCAN indítási hiba", e)
         disconnectUcan()
     }
 }

 private fun disconnectUcan() {
     canSender.stop(usbConnection, usbInterface)
     try {
         usbInterface?.let { usbConnection?.releaseInterface(it) }
         usbConnection?.close()
     } catch (ignore: Exception) {}
     usbInterface = null
     usbConnection = null
 }

    companion object {
        private var activeInstance: LimitService? = null

        @JvmStatic
        fun isHealthyFor(packageName: String): Boolean =
            activeInstance?.let {
                it.isRunning && it.foregroundPackage == packageName &&
                    (it.speedLimitView as? FloatingView)?.isWindowAttached() == true
            } ?: false

        const val EXTRA_RECOVER = "com.pluscubed.velociraptor.EXTRA_RECOVER"
        const val PENDING_SETTINGS = 5

        const val EXTRA_NOTIF_START = "com.pluscubed.velociraptor.EXTRA_NOTIF_START"
        const val EXTRA_NOTIF_CLOSE = "com.pluscubed.velociraptor.EXTRA_NOTIF_CLOSE"
        const val EXTRA_CLOSE = "com.pluscubed.velociraptor.EXTRA_CLOSE"
        const val EXTRA_PREF_CHANGE = "com.pluscubed.velociraptor.EXTRA_PREF_CHANGE"
        const val EXTRA_FOREGROUND_PACKAGE = "com.pluscubed.velociraptor.EXTRA_FOREGROUND_PACKAGE"

        const val EXTRA_VIEW = "com.pluscubed.velociraptor.EXTRA_VIEW"
        const val VIEW_FLOATING = 0

        const val EXTRA_HIDE_LIMIT = "com.pluscubed.velociraptor.HIDE_LIMIT"

        private const val NOTIFICATION_FOREGROUND = 303
             private const val ACTION_USB_PERMISSION = "com.pluscubed.velociraptor.USB_PERMISSION"

    }
}
