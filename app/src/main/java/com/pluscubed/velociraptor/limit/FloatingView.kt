package com.pluscubed.velociraptor.limit

import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.os.Build
import android.util.TypedValue
import android.view.*
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.content.ContextCompat
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.interpolator.view.animation.LinearOutSlowInInterpolator
import com.pluscubed.velociraptor.R
import com.pluscubed.velociraptor.utils.PrefUtils
import com.pluscubed.velociraptor.utils.Utils
import com.google.android.material.R as MaterialR
import java.util.*
import kotlin.math.abs
import kotlin.math.cos

class FloatingView(
    private val service: LimitService,
    private var agamaForeground: Boolean = false
) : LimitView {
    private lateinit var limitView: View
    private var limitLabelText: TextView? = null
    private lateinit var limitText: TextView
    private lateinit var speedometerView: View
    private lateinit var arcView: ArcProgressView
    private lateinit var speedometerText: TextView
    private lateinit var speedometerUnitsText: TextView

    private val windowManager: WindowManager?
    private var style: Int = 0
    private lateinit var floatingView: LinearLayout
    private lateinit var floatingTouchListener: FloatingOnTouchListener
    private var debuggingText: TextView? = null
    private var hideLimitRequested = false

    private val windowType: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            WindowManager.LayoutParams.TYPE_PHONE

    init {
        windowManager = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        inflateMonitor()
        updatePrefs()
    }

    @SuppressLint("InflateParams")
    private fun inflateDebugging() {
        debuggingText =
                LayoutInflater.from(ContextThemeWrapper(service, R.style.Theme_Velociraptor_Light))
                        .inflate(R.layout.floating_stats, null, false) as TextView

        val debuggingParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        )

        debuggingParams.gravity = Gravity.BOTTOM
        try {
            windowManager!!.addView(debuggingText, debuggingParams)
        } catch (_: Exception) {}
    }

    private fun inflateMonitor() {
        style = PrefUtils.getSignStyle(service)
        val layout = when (style) {
            PrefUtils.STYLE_US -> R.layout.floating_region_us
            PrefUtils.STYLE_INTERNATIONAL -> R.layout.floating_region_international
            else -> R.layout.floating_region_international
        }

        // System.err errors here are printed by the ArcProgressStackView library
        floatingView = LayoutInflater.from(ContextThemeWrapper(service, R.style.Theme_Velociraptor_Light))
                .inflate(layout, null, false) as LinearLayout

        if (layout == R.layout.floating_region_us) {
            limitLabelText = floatingView.findViewById(R.id.limit_label_text)
        }

        limitView = floatingView.findViewById(R.id.limit)
        limitText = floatingView.findViewById(R.id.limit_text)
        speedometerView = floatingView.findViewById(R.id.speedometer)
        arcView = floatingView.findViewById(R.id.arcview)
        speedometerText = floatingView.findViewById(R.id.speed)
        speedometerUnitsText = floatingView.findViewById(R.id.speedUnits)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.TOP or Gravity.START
        params.alpha = PrefUtils.getOpacity(service) / 100.0f
        if (windowManager != null) {
            try {
                windowManager.addView(floatingView, params)
            } catch (_: Exception) {}
        }

        floatingTouchListener = FloatingOnTouchListener()
        floatingView.setOnTouchListener(floatingTouchListener)

        val models = ArrayList<ArcProgressView.Model>()
        models.add(
            ArcProgressView.Model(
                "", 0f,
                ContextCompat.getColor(service, R.color.colorPrimary800),
                ContextCompat.getColor(service, R.color.colorAccent)
            )
        )
        arcView.textColor = ContextCompat.getColor(service, android.R.color.transparent)
        arcView.models = models
    }

    private fun availablePositionRange(): Point {
        val size = Point()
        windowManager!!.defaultDisplay.getSize(size)
        return Point(
            (size.x - floatingView.width).coerceAtLeast(0),
            (size.y - floatingView.height).coerceAtLeast(0)
        )
    }

    private fun initMonitorPosition() {
        val view = floatingView
        view.viewTreeObserver.addOnGlobalLayoutListener(
            object : ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    view.viewTreeObserver.removeOnGlobalLayoutListener(this)
                    if (view !== floatingView) return

                    val params = view.layoutParams as? WindowManager.LayoutParams ?: return
                    val position = if (agamaForeground) {
                        PrefUtils.getAgamaFloatingLocation(service)
                    } else {
                        PrefUtils.getFloatingLocation(service)
                    }
                    val split = position.split(",")
                    val oldPosition = split.getOrNull(0)
                    val xRatio = when (oldPosition) {
                        "true" -> 0f
                        "false" -> 1f
                        else -> oldPosition?.toFloatOrNull() ?: 0f
                    }.let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
                    val yRatio = (split.getOrNull(1)?.toFloatOrNull() ?: 0f)
                        .let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
                    val range = availablePositionRange()
                    val isLegacy = oldPosition == "true" || oldPosition == "false"
                    val legacyScreenHeight = range.y + view.height
                    params.x = (xRatio * range.x + 0.5f).toInt().coerceIn(0, range.x)
                    params.y = (yRatio * (if (isLegacy) legacyScreenHeight else range.y) + 0.5f)
                        .toInt().coerceIn(0, range.y)

                    try {
                        windowManager?.updateViewLayout(view, params)
                    } catch (ignore: IllegalArgumentException) {}

                    view.visibility = View.VISIBLE
                }
            }
        )
        view.requestLayout()
    }

    fun isWindowAttached(): Boolean = floatingView.isAttachedToWindow

    fun setAgamaForeground(isAgama: Boolean) {
        if (agamaForeground == isAgama) return
        floatingTouchListener.cancelGesture()
        agamaForeground = isAgama
        initMonitorPosition()
    }

    private fun isPositionLocked(): Boolean =
        agamaForeground && PrefUtils.isAgamaPositionLocked(service)

    override fun changeConfig() {
        floatingTouchListener.cancelGesture()
        initMonitorPosition()
    }

    override fun stop() {
        floatingTouchListener.cancelGesture()
        removeWindowView(floatingView)
        removeWindowView(debuggingText)
    }

    private fun removeWindowView(view: View?) {
        if (view != null && windowManager != null) {
            try {
                windowManager.removeView(view)
            } catch (ignore: IllegalArgumentException) {}
        }
    }

    private fun saveFloatingPosition() {
        val params = floatingView.layoutParams as WindowManager.LayoutParams
        val range = availablePositionRange()
        val x = params.x.coerceIn(0, range.x)
        val y = params.y.coerceIn(0, range.y)
        val xRatio = if (range.x > 0) x.toFloat() / range.x else 0f
        val yRatio = if (range.y > 0) y.toFloat() / range.y else 0f
        if (agamaForeground) {
            PrefUtils.setAgamaFloatingLocation(service, xRatio, yRatio)
        } else {
            PrefUtils.setFloatingLocation(service, xRatio, yRatio)
        }
    }

    override fun setSpeed(speed: Int, percentOfWarning: Int) {
        if (PrefUtils.getShowSpeedometer(service)) {
            speedometerText.text = String.format("%d", speed)
            arcView.models[0].progress = percentOfWarning.toFloat()
            arcView.animateProgress()
        }
    }

    override fun setSpeeding(speeding: Boolean) {
        val redColor = ContextCompat.getColor(service, R.color.red500)

        val typedValue = TypedValue()
        speedometerText.context?.theme?.resolveAttribute(MaterialR.attr.colorOnBackground, typedValue, true)
        val textColor = speedometerText.context?.let {
            ContextCompat.getColor(it, typedValue.resourceId)
        } ?: Color.BLACK

        val color = if (speeding) redColor else textColor
        speedometerText.setTextColor(color)
        speedometerUnitsText.setTextColor(color)
    }

    override fun setDebuggingText(text: String) {
        if (debuggingText != null) {
            debuggingText?.text = text
        }
    }

    override fun setLimit(limit: String) {
        limitText.text = limit
    }

    private fun updateInstrumentArrangement() {
        floatingView.orientation = if (PrefUtils.isInstrumentsHorizontal(service)) {
            LinearLayout.HORIZONTAL
        } else {
            LinearLayout.VERTICAL
        }
        val first = if (PrefUtils.isInstrumentsReversed(service)) speedometerView else limitView
        if (floatingView.indexOfChild(first) != 0) {
            // Moving existing children preserves their text, custom sizes, and animations.
            val params = first.layoutParams
            floatingView.removeView(first)
            floatingView.addView(first, 0, params)
        }
    }

    override fun updatePrefs() {
        floatingTouchListener.cancelGesture()
        val prefStyle = PrefUtils.getSignStyle(service)
        if (prefStyle != style) {
            removeWindowView(floatingView)
            inflateMonitor()
        }
        style = prefStyle

        val debuggingEnabled = PrefUtils.isDebuggingEnabled(service)
        if (debuggingEnabled && debuggingText == null) {
            inflateDebugging()
        } else if (!debuggingEnabled && debuggingText != null) {
            removeWindowView(debuggingText)
            debuggingText = null
        }

        updateInstrumentArrangement()

        val speedometerShown = PrefUtils.getShowSpeedometer(service)
        speedometerView.visibility = if (speedometerShown) View.VISIBLE else View.GONE

        applyLimitVisibility()

        speedometerUnitsText.text = Utils.getUnitText(service)

        val layoutParams = floatingView.layoutParams as WindowManager.LayoutParams
        layoutParams.alpha = PrefUtils.getOpacity(service) / 100f
        try {
            windowManager!!.updateViewLayout(floatingView, layoutParams)
        } catch (ignore: IllegalArgumentException) {
        }

        // TODO: Remove hard-coded base text sizes
        val speedLimitSize = PrefUtils.getSpeedLimitSize(service)
        var textSize = 0f
        var height = 0f
        var width = 0f

        when (style) {
            PrefUtils.STYLE_US -> {
                val cardSidePadding = (2 + (1 - cos(Math.toRadians(45.0))) * 2).toFloat()
                val cardTopBottomPadding = (2 * 1.5 + (1 - cos(Math.toRadians(45.0))) * 2).toFloat()

                width = speedLimitSize * 56
                height = speedLimitSize * 80

                width += cardSidePadding * 2
                height += cardTopBottomPadding * 2

                textSize = 28f
            }
            PrefUtils.STYLE_INTERNATIONAL -> {
                height = speedLimitSize * 64
                width = speedLimitSize * 64

                textSize = 0f
            }
        }

        val limitLayoutParams = limitView.layoutParams
        limitLayoutParams.width = Utils.convertDpToPx(service, width)
        limitLayoutParams.height = Utils.convertDpToPx(service, height)
        limitView.layoutParams = limitLayoutParams

        if (textSize != 0f) {
            textSize *= speedLimitSize
            limitText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, textSize)
        }

        var labelTextSize = 12 * speedLimitSize
        limitLabelText?.setTextSize(TypedValue.COMPLEX_UNIT_DIP, labelTextSize)

        val speedometerSize = PrefUtils.getSpeedometerSize(service)

        width = 64 * speedometerSize
        height = 64 * speedometerSize

        textSize = 24 * speedometerSize
        speedometerText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, textSize)

        labelTextSize = 12 * speedometerSize
        speedometerUnitsText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, labelTextSize)

        val speedometerlayoutParams = speedometerView.layoutParams
        speedometerlayoutParams.width = Utils.convertDpToPx(service, width)
        speedometerlayoutParams.height = Utils.convertDpToPx(service, height)
        speedometerView.layoutParams = speedometerlayoutParams
        initMonitorPosition()
    }

    override fun hideLimit(hideLimit: Boolean) {
        if (hideLimitRequested == hideLimit) return
        hideLimitRequested = hideLimit
        applyLimitVisibility()
    }

    private fun applyLimitVisibility() {
        limitView.visibility = if (!PrefUtils.getShowLimits(service)) {
            View.GONE
        } else if (hideLimitRequested) {
            View.INVISIBLE
        } else {
            View.VISIBLE
        }

        // An invisible floating overlay must not intercept taps on the launcher.
        val params = floatingView.layoutParams as? WindowManager.LayoutParams ?: return
        val touchable = limitView.visibility == View.VISIBLE ||
            speedometerView.visibility == View.VISIBLE
        val flags = if (touchable) {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        } else {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        if (params.flags != flags) {
            params.flags = flags
            try {
                windowManager?.updateViewLayout(floatingView, params)
            } catch (ignore: IllegalArgumentException) {}
        }
    }

    private inner class FloatingOnTouchListener : View.OnTouchListener {
        private var mInitialTouchX: Float = 0.toFloat()
        private var mInitialTouchY: Float = 0.toFloat()
        private var mInitialX: Int = 0
        private var mInitialY: Int = 0
        private var mStartClickTime: Long = 0
        private var mIsClick: Boolean = false
        private var gestureActive = false

        private var fadeAnimator: AnimatorSet? = null
        private var initialAlpha: Float = 0.toFloat()
        private val fadeOut: ValueAnimator
        private val fadeIn: ValueAnimator

        init {
            val params = floatingView.layoutParams as WindowManager.LayoutParams
            fadeOut = ValueAnimator.ofFloat(params.alpha, 0.1f)
            fadeOut.interpolator = FastOutSlowInInterpolator()
            fadeOut.duration = 100
            fadeOut.addUpdateListener { valueAnimator ->
                params.alpha = valueAnimator.animatedValue as Float
                try {
                    windowManager!!.updateViewLayout(floatingView, params)
                } catch (ignore: IllegalArgumentException) {
                }
            }
            fadeIn = fadeOut.clone()
            fadeIn.setFloatValues(0.1f, params.alpha)
            fadeIn.startDelay = 5000
        }

        fun cancelGesture() {
            gestureActive = false
            fadeAnimator?.cancel()
            fadeAnimator = null
            val params = floatingView.layoutParams as? WindowManager.LayoutParams ?: return
            params.alpha = PrefUtils.getOpacity(service) / 100f
            try {
                windowManager?.updateViewLayout(floatingView, params)
            } catch (ignore: IllegalArgumentException) {}
        }

        override fun onTouch(v: View, event: MotionEvent): Boolean {
            // Consume taps and drags on the locked launcher sign; never fade or move it.
            if (isPositionLocked()) return true
            val params = floatingView.layoutParams as WindowManager.LayoutParams
            if (event.action != MotionEvent.ACTION_DOWN && !gestureActive) return true

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    gestureActive = true
                    mInitialTouchX = event.rawX
                    mInitialTouchY = event.rawY

                    mInitialX = params.x
                    mInitialY = params.y

                    mStartClickTime = System.currentTimeMillis()

                    mIsClick = true
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dX = event.rawX - mInitialTouchX
                    val dY = event.rawY - mInitialTouchY
                    if (mIsClick && (abs(dX) > 10 || abs(dY) > 10) || System.currentTimeMillis() - mStartClickTime > ViewConfiguration.getLongPressTimeout()) {
                        mIsClick = false
                    }

                    if (!mIsClick) {
                        val range = availablePositionRange()
                        params.x = (dX + mInitialX).toInt().coerceIn(0, range.x)
                        params.y = (dY + mInitialY).toInt().coerceIn(0, range.y)

                        try {
                            windowManager!!.updateViewLayout(floatingView, params)
                        } catch (ignore: IllegalArgumentException) {}
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    gestureActive = false
                    if (mIsClick && System.currentTimeMillis() - mStartClickTime <= ViewConfiguration.getLongPressTimeout()) {
                        // AGAMA is adjusted by dragging only. A tap never dims it.
                        if (agamaForeground) return true
                        if (fadeAnimator != null && fadeAnimator!!.isStarted) {
                            fadeAnimator!!.cancel()
                            params.alpha = initialAlpha
                            try {
                                windowManager!!.updateViewLayout(floatingView, params)
                            } catch (ignore: IllegalArgumentException) {}
                        } else {
                            initialAlpha = params.alpha

                            fadeAnimator = AnimatorSet()
                            fadeAnimator!!.play(fadeOut).before(fadeIn)
                            fadeAnimator!!.start()
                        }
                    } else {
                        saveFloatingPosition()
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    gestureActive = false
                    if (!mIsClick) saveFloatingPosition()
                    return true
                }
            }
            return false
        }
    }
}
