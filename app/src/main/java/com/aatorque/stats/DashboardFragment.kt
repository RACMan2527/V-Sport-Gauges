package com.aatorque.stats

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Matrix
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.GradientDrawable
import android.graphics.RenderEffect
import android.graphics.Shader
import android.media.MediaMetadata
import android.os.Build
import android.os.Bundle
import android.view.GestureDetector
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.os.Handler
import android.os.Looper
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.ImageButton
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.InputDeviceCompat
import androidx.fragment.app.FragmentContainerView
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.aatorque.datastore.UserPreference
import com.aatorque.datastore.Display
import com.aatorque.prefs.SettingsViewModel
import com.aatorque.prefs.dataStore
import com.aatorque.stats.databinding.FragmentDashboardBinding
import com.aatorque.utils.CountDownLatch
import com.google.android.apps.auto.sdk.StatusBarController
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import timber.log.Timber
import kotlin.math.abs


open class DashboardFragment : AlbumArt() {
    private val overlayDimColor = Color.argb(110, 0, 0, 0)

    // Configuration resources can still expose physical display width.
    // The opt-in preview's measured dashboard is the actual overlay boundary.
    private fun overlayWidthPx(): Int =
        if (previewRenderContext() != null && ::rootView.isInitialized && rootView.width > 0)
            rootView.width
        else resources.displayMetrics.widthPixels
    lateinit var rootView: View
    lateinit var mLayoutDashboard: ConstraintLayout

    val torqueRefresher = TorqueRefresher()
    private val torqueService = TorqueService()
    private val fuelTracker by lazy { FuelMonitor.dashboardOpen(requireContext(), torqueService) }
    private var tankSummaryOverlay: View? = null
    private val tankSummaryHandler = Handler(Looper.getMainLooper())
    private val aplIndicatorHandler = Handler(Looper.getMainLooper())
    private val aplIndicatorCheck = object : Runnable {
        override fun run() {
            if (!isAdded || !isResumed || !::binding.isInitialized) return
            torqueRefresher.reconcileStartupConnection(torqueService)
            renderHeaderStatus()
            val sign = SpeedLimitController.signState()
            val limit = sign.reading
            binding.postedSpeedSign.setLimit(limit?.postedMph, sign.dataUnavailable, limit?.source == SpeedLimitController.Source.OSM && limit?.disagreementPending != true,
                limit?.disagreement == true)
            val now = android.os.SystemClock.elapsedRealtime()
            val started = limit?.pulseStartedMs ?: -1L
            binding.postedSpeedSign.alpha = if (started >= 0L && now - started in 0L until 15000L)
                HeaderStatus.pulseAlpha(now - started) else 1f
            aplIndicatorHandler.postDelayed(this, 200L)
        }
    }
    private var displayedHeaderIcon: HeaderStatus.Icon? = null
    private fun renderHeaderStatus() {
        val engine = EngineState.state()
        val broken = (currentConnectionStatus == ConnectStatus.CONNECTING_TORQUE && torqueStartupTimedOut) ||
            (currentConnectionStatus == ConnectStatus.CONNECTED &&
                (communicationFaultActive || (EngineState.connectionKnown() && engine == EngineState.State.DISCONNECTED)))
        val stopped = EngineState.stoppedForDisplay()
        val previewBattery = previewHost()?.startupBatterySession
        val connectingEcu = currentConnectionStatus == ConnectStatus.CONNECTING_ECU
        val now = android.os.SystemClock.elapsedRealtime()
        val connected = currentConnectionStatus == ConnectStatus.CONNECTED
        val batteryWaiting = if (previewBattery != null) previewBattery.waiting(connectingEcu, now, connected)
            else AutoLaunchDisplayHistory.isForeground() && HeaderStatus.batteryWaiting(connectingEcu, now, connected)
        val roadStatus = RoadDataStatus.indicator(now)
        val icon = HeaderStatus.select(broken && !stopped,
            if (stopped) EngineState.State.OFF else engine, AplStatus.enabled(requireContext()), batteryWaiting, roadStatus != RoadDataStatus.Indicator.NONE)
        if (icon == HeaderStatus.Icon.BATTERY) {
            if (previewBattery != null) previewBattery.displayed(now) else HeaderStatus.batteryDisplayed(now)
        }
        val image = binding.statusIndicator
        val visible = if (icon == HeaderStatus.Icon.NONE) View.GONE else View.VISIBLE
        binding.connectionIndicatorSlot.visibility = visible
        binding.connectionIndicatorSeparator.visibility = View.GONE
        image.visibility = visible
        if (displayedHeaderIcon != icon) {
            displayedHeaderIcon = icon
            when (icon) {
                HeaderStatus.Icon.BROKEN_LINK -> image.setImageResource(R.drawable.broken_link)
                HeaderStatus.Icon.ENGINE_OFF, HeaderStatus.Icon.ENGINE_UNKNOWN -> image.setImageResource(R.drawable.engine_status)
                HeaderStatus.Icon.BATTERY -> image.setImageResource(R.drawable.battery_status)
                HeaderStatus.Icon.APL -> image.setImageResource(R.drawable.apl_indicator)
                HeaderStatus.Icon.ROAD_DATABASE -> image.setImageResource(R.drawable.road_database_status)
                HeaderStatus.Icon.NONE -> image.setImageDrawable(null)
            }
            image.contentDescription = when (icon) {
                HeaderStatus.Icon.BROKEN_LINK -> getString(R.string.broken_link_description)
                HeaderStatus.Icon.ENGINE_OFF -> "Engine off (operating status, not a fault)"
                HeaderStatus.Icon.ENGINE_UNKNOWN -> "Engine state unknown"
                else -> null
            }
        }
        image.alpha = if (icon == HeaderStatus.Icon.ENGINE_UNKNOWN || icon == HeaderStatus.Icon.BATTERY ||
            (icon == HeaderStatus.Icon.ROAD_DATABASE && roadStatus == RoadDataStatus.Indicator.ACTIVE)) {
            HeaderStatus.pulseAlpha(now)
        } else 1f
        if (icon == HeaderStatus.Icon.ROAD_DATABASE) {
            image.setColorFilter(when (roadStatus) {
                RoadDataStatus.Indicator.ACTIVE -> Color.rgb(141, 188, 232)
                RoadDataStatus.Indicator.SUCCESS -> Color.GREEN
                RoadDataStatus.Indicator.FAILURE -> Color.RED
                RoadDataStatus.Indicator.NONE -> Color.GRAY
            })
            image.contentDescription = "Road database: " + roadStatus.name
        } else if (icon == HeaderStatus.Icon.BATTERY) {
            val discharge = HeaderStatus.discharge(BatteryStats.qualifiedDischargeRate(requireContext()))
            image.setColorFilter(when (discharge) {
                HeaderStatus.Discharge.ON_TARGET -> Color.GREEN
                HeaderStatus.Discharge.OVER_TARGET -> Color.RED
                HeaderStatus.Discharge.UNKNOWN -> Color.GRAY
            })
            image.contentDescription = when (discharge) {
                HeaderStatus.Discharge.ON_TARGET -> "Phone battery discharge on target"
                HeaderStatus.Discharge.OVER_TARGET -> "Phone battery discharge above target"
                HeaderStatus.Discharge.UNKNOWN -> "Phone battery discharge not yet qualified"
            }
        } else if (icon == HeaderStatus.Icon.APL) {
            val state = AplStatus.state()
            val unread = previewHost() == null && AplStatus.hasUnreadRecording(requireContext())
            val pulse = HeaderStatus.aplSavePulse(state, unread)
            if (pulse) image.alpha = HeaderStatus.pulseAlpha(now)
            image.setColorFilter(if (pulse) Color.GREEN else when (state) {
                AplRecorder.State.WAITING -> Color.GRAY
                AplRecorder.State.INITIALIZING -> Color.YELLOW
                AplRecorder.State.ARMED -> Color.rgb(141, 188, 232)
                AplRecorder.State.RECORDING -> Color.RED
                AplRecorder.State.SAVED -> Color.GREEN
            })
            image.contentDescription = if (pulse) "Automatic Performance Logging: new recording saved"
                else "Automatic Performance Logging: " + state.name
        } else image.clearColorFilter()
        renderPollingPerformance(now, engine, connected && !broken)
    }

    private fun renderPollingPerformance(now: Long, engine: EngineState.State, connected: Boolean) {
        val snapshot = torqueRefresher.performanceSnapshot()
        val indicator = binding.pollPerformanceIndicator
        val mode = snapshot.mode
        val show = connected && engine == EngineState.State.RUNNING && mode != PollingPerformanceMonitor.Mode.HIDDEN
        indicator.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) return
        indicator.setColorFilter(when (mode) {
            PollingPerformanceMonitor.Mode.BLUE -> Color.rgb(141, 188, 232)
            PollingPerformanceMonitor.Mode.YELLOW -> Color.rgb(255, 211, 78)
            PollingPerformanceMonitor.Mode.RED -> Color.rgb(255, 69, 69)
            else -> Color.TRANSPARENT
        })
        indicator.alpha = if (mode != PollingPerformanceMonitor.Mode.BLUE && now - snapshot.changedAt in 0L until 15_000L)
            HeaderStatus.pulseAlpha(now - snapshot.changedAt) else 1f
        indicator.contentDescription = "Polling performance: " + mode.name
    }

    private val tankSummaryCheck = object : Runnable {
        override fun run() {
            if (isResumed && tankSummaryOverlay == null && quickOverlay == null) {
                val tank = fuelTracker.pendingSummary()
                if (tank != null) showTankSummary(tank)
                else if (previewHost() == null) fuelTracker.pendingRemoteSummary()?.let { remote ->
                    if (AppStateStore.remoteStartPopupEnabled(requireContext()))
                        showTankSummary(fuelTracker.previewSummary(), remote = remote)
                    else fuelTracker.acknowledgeRemote(remote.id)
                }
            }
            tankSummaryHandler.postDelayed(this, 2_000L)
        }
    }

    private fun showTankSummary(summary: FuelTracker.Summary, preview: Boolean = false,
                                remote: FuelTracker.RemoteSummary? = null) {
        if (!isAdded || !isResumed || tankSummaryOverlay != null) return
        val ctx = requireContext()
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density + 0.5f).toInt()
        val overlay = FrameLayout(ctx).apply {
            setBackgroundColor(overlayDimColor)
            elevation = dp(120).toFloat()
            isClickable = true
            isFocusable = true
        }
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.rgb(32, 37, 44))
                cornerRadius = dp(12).toFloat()
            }
        }
        fun row(label: String, value: String, large: Boolean = false) {
            val line = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            line.addView(TextView(ctx).apply {
                text = label
                textSize = if (large) 22f else 16f
                setTextColor(if (large) Color.rgb(232, 61, 61) else Color.WHITE)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            line.addView(TextView(ctx).apply {
                text = value
                textSize = if (large) 27f else 17f
                setTextColor(Color.WHITE)
            })
            panel.addView(line)
        }
        val hours = summary.seconds / 3600
        val minutes = (summary.seconds % 3600) / 60
        val heading = TextView(ctx).apply {
            text = if (remote != null) "REMOTE START COMPLETED" else if (preview) "FUEL SUMMARY PREVIEW" else "LAST TANK"
            textSize = 17f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(9), dp(14), dp(9))
            background = GradientDrawable().apply {
                setColor(Color.rgb(40, 46, 54))
                cornerRadius = dp(5).toFloat()
            }
        }
        panel.addView(heading, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(4)
        })
        fun duration(ms: Long): String = "${ms / 60000}m ${ms / 1000 % 60}s"
        if (remote != null) {
            row("Remote starts", remote.count.toString())
            row("Estimated runtime", duration(remote.durationMs))
            row("Additional tank fuel", String.format(java.util.Locale.US, "%.3f gal", remote.gallons))
            row("Accounting", "Tank / Daily / Trip 3")
        } else {
        row("Tank MPG", summary.mpg?.let { String.format(java.util.Locale.US, "%.1f MPG", it) } ?: "Unavailable", true)
        row("Distance", String.format(java.util.Locale.US, "%.1f mi", summary.miles))
        row("Fuel Consumed", summary.gallons?.let { String.format(java.util.Locale.US, "%.1f gal", it) } ?: "Unavailable")
        row("Driving Time", "${hours}h ${minutes}m")
        if (preview) {
            val stats = fuelTracker.remoteSummary()
            row("Remote starts: ${stats.count}", "${duration(stats.durationMs)} / " +
                String.format(java.util.Locale.US, "%.3f gal", stats.gallons))
            panel.addView(android.widget.CheckBox(ctx).apply {
                text = "Disable Remote Start Popup"
                textSize = 16f
                setTextColor(Color.WHITE)
                isChecked = !AppStateStore.remoteStartPopupEnabled(ctx)
                isFocusable = true
                setOnCheckedChangeListener { _, checked ->
                    AppStateStore.setRemoteStartPopupEnabled(ctx, !checked)
                }
            })
        }
        }
        val ok = TextView(ctx).apply {
            text = "OK"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(15), dp(12), dp(15), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.rgb(57, 85, 115))
                cornerRadius = dp(6).toFloat()
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (remote != null) fuelTracker.acknowledgeRemote(remote.id)
                else if (!preview) fuelTracker.acknowledge(summary.id)
                (overlay.parent as? ViewGroup)?.removeView(overlay)
                tankSummaryOverlay = null
            }
        }
        panel.addView(ok)
        attachHeightAwarePanel(overlay, panel, minOf(dp(490), overlayWidthPx() - dp(32)), ok)
        mLayoutDashboard.addView(overlay, ConstraintLayout.LayoutParams(-1, -1).apply {
            startToStart = ConstraintLayout.LayoutParams.PARENT_ID
            endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
            topToTop = ConstraintLayout.LayoutParams.PARENT_ID
            bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
        })
        overlay.bringToFront()
        tankSummaryOverlay = overlay
        ok.requestFocus()
    }


    private lateinit var mBtnNext: ImageButton
    private lateinit var mBtnPrev: ImageButton
    private lateinit var mTitleElement: TextView
    private lateinit var mWrapper: RelativeLayout
    lateinit var mConStatus: TextView

    var guages = arrayOfNulls<TorqueGauge>(3)
    var displays = arrayOfNulls<TorqueDisplay>(4)
    var gaugeViews = arrayOfNulls<FragmentContainerView>(3)

    private var screensAnimating = false
    private var quickOverlay: View? = null
    private var quickPage = "main"
    private var aplPlayback: AplPlaybackView? = null
    private var aplFiles = emptyList<PlaybackFile>()
    private var aplFileMessage = ""
    private var aplFileJob: Job? = null
    private var quickUpdateJob: Job? = null
    private var quickUpdateRelease: AppUpdateManager.Release? = null
    private var quickUpdatePendingSession: Int? = null
    private var quickUpdateMessage = ""
    private var quickUpdateBusy = false
    private var quickUpdateSubmitted = false
    private val quickUpdateRefresh = object : Runnable {
        override fun run() {
            if (!isResumed || quickPage != "update" || quickOverlay == null || !quickUpdateSubmitted) return
            val status = AppUpdateManager.status(requireContext())
            if (status != quickUpdateMessage) {
                quickUpdateMessage = status
                renderQuickControls()
            }
            quickHandler.postDelayed(this, 1000L)
        }
    }
    private data class PlaybackFile(val file: PublicDocuments.PerformanceRecording, val label: String)
    private var quickIndex = 0
    private val quickHandler = Handler(Looper.getMainLooper())
    private val quickTimeout = Runnable {
        if (quickPage != "diagnostics" && quickPage != "battery" && quickPage != "apl" && quickPage != "aplLive" && quickPage != "aplStats" && quickPage != "aplFiles" && quickPage != "update") closeQuickControls()
    }
    private val quickMain = listOf("Reset Records", "Gauge Sizes", "Polling & Refresh",
        "Live Diagnostics", "Battery Stats", "Fuel Summary Preview", "APL", "Update", "Close Menu")
    private val quickTiming = listOf("PID Polling", "Screen Refresh", "Back")
    private val quickReset = listOf("Reset TRIP 3", "Reset MIN/MAX", "Back")
    private val quickDailyReset = listOf("Reset Daily MAX", "Reset Daily MIN", "Reset Both", "Back")
    private val quickSizes = listOf("All Round Gauges", "Center Gauge", "Gauge Fonts", "Back")
    private val quickFonts = listOf("Round Font", "Round Tick Offset", "Horizontal Font", "View 1–4 Font", "Back")
    private val quickFontLevels = listOf("Low", "Medium", "High", "Back")
    private var quickFontTarget = "round_font"
    private val typographyPrefs by lazy { requireContext().getSharedPreferences("gauge_typography", Context.MODE_PRIVATE) }
    private var quickResetSelection = 0
    private val diagnosticsHandler = Handler(Looper.getMainLooper())
    private var diagnosticsValueViews: List<TextView> = emptyList()
    private var aplLiveText: TextView? = null
    private var aplBufferBar: DiagnosticBar? = null
    private var aplBufferHeading: TextView? = null
    private var expiredBar: DiagnosticBar? = null
    private var suspectBar: DiagnosticBar? = null
    private var cachedBar: DiagnosticBar? = null
    private var diagnosticConnection: TextView? = null
    private var diagnosticStream: TextView? = null
    private val torqueReadSpeed = TorqueReadSpeedMonitor()
    private var torqueReadSpeedJob: Job? = null
    private var torqueReadSpeedApi: org.prowl.torque.remote.ITorqueService? = null
    private fun resetTorqueReadSpeed() {
        torqueReadSpeedJob?.cancel()
        torqueReadSpeedJob = null
        torqueReadSpeedApi = null
        torqueReadSpeed.clear()
    }
    private fun sampleTorqueReadSpeed(connected: Boolean) {
        val api = if (connected) torqueService.torqueService else null
        if (api !== torqueReadSpeedApi) {
            resetTorqueReadSpeed()
            torqueReadSpeedApi = api
        }
        if (api == null || torqueReadSpeedJob?.isActive == true) return
        torqueReadSpeedJob = lifecycleScope.launch {
            val speed = withContext(Dispatchers.IO) {
                runCatching { if (api.isConnectedToECU) api.getPIDReadSpeed() else null }.getOrNull()
            }
            if (quickPage == "diagnostics" && quickOverlay != null && api === torqueReadSpeedApi) {
                torqueReadSpeed.record(android.os.SystemClock.elapsedRealtime(), speed)
            }
        }
    }
    private var diagnosticSource: TextView? = null
    private var diagnosticSourceBar: DiagnosticBar? = null
    private var diagnosticSourceScale: List<TextView> = emptyList()

    // Passive drawing only; no additional polling or animation.
    private class DiagnosticBar(context: Context) : View(context) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private var fraction = 0f
        private var tint = Color.GRAY
        private var available = false
        fun update(percent: Double?, color: Int) {
            available = percent != null && percent.isFinite()
            fraction = ((percent?.takeIf { it.isFinite() } ?: 0.0) / 100.0).coerceIn(0.0, 1.0).toFloat()
            tint = color
            invalidate()
        }
        override fun onDraw(canvas: android.graphics.Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            paint.color = if (available) Color.rgb(72, 81, 91) else Color.DKGRAY
            canvas.drawRoundRect(0f, 0f, w, h, h / 2, h / 2, paint)
            if (fraction > 0f) {
                paint.color = tint
                canvas.save()
                canvas.clipRect(0f, 0f, w * fraction, h)
                canvas.drawRoundRect(0f, 0f, w, h, h / 2, h / 2, paint)
                canvas.restore()
            }
        }
    }
    private fun qualifiedPercent(): Double? {
        if (!AplStatus.enabled(requireContext()) || AplStatus.engineStandby) return null
        return AplStatus.recorderStats()?.qualifiedRows?.let { (it * 2.0).coerceIn(0.0, 100.0) }
    }
    private fun percent(count: Number, total: Number): Double? =
        if (total.toDouble() > 0.0) 100.0 * count.toDouble() / total.toDouble() else null
    private fun percentText(value: Double?): String =
        value?.let { if (it > 0.0 && it < 0.1) "<0.1%" else String.format(java.util.Locale.US, "%.1f%%", it) } ?: "—"
    private fun updateAplBar() {
        val value = qualifiedPercent()
        val color = if (value == null) Color.GRAY else if (value == 100.0) Color.rgb(84, 216, 121) else Color.rgb(255, 204, 80)
        aplBufferBar?.update(value, color)
        aplBufferHeading?.apply {
            text = value?.let { "${it.toInt()}%" } ?: "—"
            setTextColor(color)
        }
    }
    private fun aplStyledSummary(): CharSequence {
        val summary = if (quickPage == "aplStats") aplRecordingSummary() else aplSummary()
        val styled = android.text.SpannableString(summary)
        val blue = Color.rgb(141, 188, 232)
        var offset = 0
        summary.lines().forEach { line ->
            val colon = line.indexOf(':')
            if (colon >= 0) styled.setSpan(android.text.style.ForegroundColorSpan(blue), offset, offset + colon + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (line.startsWith("Qualified buffer:")) {
                val full = line.endsWith("100%")
                styled.setSpan(android.text.style.ForegroundColorSpan(if (line.endsWith("—")) Color.GRAY else if (full) Color.GREEN else Color.rgb(255, 204, 80)), offset + colon + 1, offset + line.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            offset += line.length + 1
        }
        return styled
    }
    private fun aplSummary(): String {
        val stats = AplStatus.recorderStats()
        val acq = AplStatus.acquisitionStats()
        val now = android.os.SystemClock.elapsedRealtime()
        val samples = PidSampleCache.generation()?.let { PidSampleCache.snapshot(it) }.orEmpty()
        val fresh = samples.values.count { it.quality != PidValidator.Quality.SUSPECT &&
            it.value?.isFinite() == true && (it.ageMs(now) ?: Long.MAX_VALUE) <= it.freshnessLimitMs }
        val state = if (!AplStatus.enabled(requireContext())) "OFF" else if (AplStatus.engineStandby) "STANDBY" else AplStatus.state().name
        val hz = stats?.hz?.let { String.format(java.util.Locale.US, "%.1f", it) } ?: "—"
        val rate = acq?.requestsPerSec?.let { String.format(java.util.Locale.US, "%.1f", it) } ?: "—"
        return "Status: $state\n" +
            "Valid PIDs: $fresh/10\n" +
            "Recording frequency: $hz Hz\n" +
            "Acquisition mode: ${acq?.mode ?: "—"}\n" +
            "Supplemental requests: $rate PID/s"
    }
    private fun aplRecordingSummary(): String {
        val live = AplStatus.recorderStats()
        val snapshot = AplRecordingStatsStore.snapshot()
        val stats = snapshot.stats
        val saved = stats?.lastSaved?.let {
            java.text.SimpleDateFormat("MMM d, HH:mm:ss", java.util.Locale.US).format(java.util.Date(it))
        } ?: "—"
        val count = stats?.count?.toString()?.let { if (snapshot.verified) it else "$it (cached)" } ?: "—"
        val lastDuration = stats?.durationMs?.let {
            String.format(java.util.Locale.US, "%.1f sec", it / 1000.0)
        } ?: "—"
        return "Recording duration: ${live?.durationMs?.let { "${it / 1000}s" } ?: "—"}\n" +
            "Saved recordings: $count\n" +
            "Last saved: $saved\n" +
            "Last recording duration: $lastDuration\n" +
            "Last recording samples: ${stats?.samples ?: "—"}"
    }
    private fun aplLive(): String {
        val now = android.os.SystemClock.elapsedRealtime()
        val samples = PidSampleCache.generation()?.let { PidSampleCache.snapshot(it) }.orEmpty()
        return String.format(java.util.Locale.US, "%-14s %10s %-19s %8s %8s", "PID", "VALUE", "QUALITY", "AGE", "CADENCE") + "\n" + AplPidInventory.requirements.joinToString("\n") { pid ->
            val s = samples[pid.id]
            val age = s?.ageMs(now)
            val value = s?.value?.takeIf { it.isFinite() && kotlin.math.abs(it) < Float.MAX_VALUE.toDouble() }
                ?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "—"
            val metadata = AplStatus.acquisitionStats()?.inventory?.get(pid.key)
            val quality = when {
                metadata != null && metadata != "metadata_present" -> metadata.uppercase(java.util.Locale.US)
                s == null -> "MISSING"
                s.quality == PidValidator.Quality.SUSPECT -> "SUSPECT"
                age == null -> "UNKNOWN AGE"
                age > s.freshnessLimitMs -> "EXPIRED"
                else -> if (s.quality == PidValidator.Quality.STALE) "CACHED" else s.quality.name
            }
            val cadence = s?.sourceIntervalMs?.let { String.format(java.util.Locale.US, "%.1fHz", 1000.0 / it) } ?: "—"
            String.format(java.util.Locale.US, "%-14s %10s %-19s %8s %8s", pid.key, value, quality, age?.let { "${it}ms" } ?: "—", cadence)
        }
    }
    private val diagnosticsRefresh = object : Runnable {
        override fun run() {
            if (quickOverlay == null || !isAdded) return
            if (quickPage == "apl" || quickPage == "aplLive" || quickPage == "aplStats") {
                aplLiveText?.text = if (quickPage == "aplLive") aplLive() else aplStyledSummary()
                if (quickPage == "apl") updateAplBar()
                diagnosticsHandler.postDelayed(this, 1000L)
                return
            }
            if (quickPage != "diagnostics") return
            val now = android.os.SystemClock.elapsedRealtime()
            val connected = currentConnectionStatus == ConnectStatus.CONNECTED &&
                (!EngineState.connectionKnown() || EngineState.state(now) != EngineState.State.DISCONNECTED)
            val requests = if (connected) torqueRefresher.combinedRequestDiagnostics(now)
                else GaugeRequestDiagnostics.Summary(null, null, null)
            val target = TorqueRefresher.SAMPLE_INTERVAL
            sampleTorqueReadSpeed(connected)
            val source = torqueReadSpeed.intervalMs(now)
            diagnosticSource?.text = "Torque Max PID Interval: " +
                (source?.let { String.format(java.util.Locale.US, "%.0f ms", it) } ?: "—")
            diagnosticSourceBar?.update(source?.let { 100.0 * it / target }, Color.rgb(141, 188, 232))
            diagnosticSourceScale.getOrNull(1)?.text = "${target / 2} ms"
            diagnosticSourceScale.getOrNull(2)?.text = "$target ms"
            val quality = PidValidator.rollingSnapshot()
            val expired = PidValidator.expiredSnapshot()
            val total = quality.total
            val expiredPercent = percent(expired.expired, expired.total)
            val suspectPercent = percent(quality.suspect, total)
            val values = listOf(
                requests.responseMs?.let { String.format(java.util.Locale.US, "%.1f ms", it) } ?: "—",
                requests.rate?.let { rate -> String.format(java.util.Locale.US, "%.1f / %s", rate, requests.freshRate?.let { String.format(java.util.Locale.US, "%.1f", it) } ?: "—") } ?: "—",
                percentText(percent(quality.stale, total)),
                percentText(expiredPercent),
                percentText(suspectPercent)
            )
            diagnosticsValueViews.forEachIndexed { index, view -> view.text = values[index] }
            expiredBar?.update(expiredPercent, Color.rgb(255, 204, 80))
            suspectBar?.update(suspectPercent, Color.rgb(232, 92, 92))
            cachedBar?.update(percent(quality.stale, total), Color.rgb(141, 188, 232))
            diagnosticConnection?.apply {
                text = "ECU: " + currentConnectionStatus.name
                setTextColor(if (currentConnectionStatus == ConnectStatus.CONNECTED) Color.rgb(83, 220, 143) else Color.rgb(255, 204, 80))
            }
            val polling = if (connected) torqueRefresher.performanceSnapshot().percent else null
            val status = "Data Stream: " + (if (communicationFaultActive) "Fault" else "Monitoring")
            val detail = "Polling: " + (polling?.let {
                String.format(java.util.Locale.US, "%.1f%%", it)
            } ?: "—") + " · Roads agree: " + SpeedLimitController.sourceAgreement()
            diagnosticStream?.text = android.text.SpannableString("$status\n$detail").apply {
                setSpan(android.text.style.RelativeSizeSpan(1.2f), 0, status.length,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            diagnosticsHandler.postDelayed(this, 1_000L)
        }
    }
    private var quickSliderMode = ""
    private var quickSliderControl: SeekBar? = null
    private var quickSliderSave: View? = null
    private var allRoundGaugesLarge = false
    private var centerGaugeLarge = false
    private val logoLongPressHandler = Handler(Looper.getMainLooper())
    private var refreshIntervalOverlay: View? = null
    private var pollingIntervalOverlay: View? = null
    private var pollingIntervalInitialValue = 200
    private var refreshIntervalInitialValue = 300
    private var dashboardTitle: String = ""
    private var currentConnectionStatus = ConnectStatus.CONNECTING_TORQUE
    private var loggedDashboardIndex: Int? = null
    private var communicationFaultActive = false
    private var torqueStartupTimedOut = false
    private val connectionLogStartMs = android.os.SystemClock.elapsedRealtime()
    private val torqueStartupHandler = Handler(Looper.getMainLooper())
    private val torqueStartupTimeout = Runnable {
        if (currentConnectionStatus == ConnectStatus.CONNECTING_TORQUE) {
            torqueStartupTimedOut = true
            DiagnosticLog.event("TORQUE_CONNECT_TIMEOUT", "elapsedMs=${android.os.SystemClock.elapsedRealtime() - connectionLogStartMs} timeoutMs=5000")
            updateConnectionIndicators()
        }
    }

    private fun updateConnectionIndicators() {
        binding.lowBattery = BatteryStats.warning(requireContext())
        binding.connectingEcu = currentConnectionStatus == ConnectStatus.CONNECTING_ECU
        binding.brokenLink = (currentConnectionStatus == ConnectStatus.CONNECTING_TORQUE &&
            torqueStartupTimedOut) ||
            (currentConnectionStatus == ConnectStatus.CONNECTED && communicationFaultActive)
    }
    private var mStarted = false
    lateinit var binding: FragmentDashboardBinding
    lateinit var torqueChart: TorqueChart
    private lateinit var loadBar: TorqueLoadBar

    lateinit var settingsViewModel: SettingsViewModel

    val viewReady = CountDownLatch(1)
    private var lastBackground: Int = 0
    val albumArtReady = CountDownLatch(2)
    var shouldDisplayArtwork = false
    var displayingArtwork = false
    var albumBlurEffect: RenderEffect? = null
        set(value) {
            if (Build.VERSION.SDK_INT >= 31) {
                if (displayingArtwork) {
                    binding.blurEffect = value
                }
                field = value
            }
        }
        get() {
            return if (Build.VERSION.SDK_INT >= 31) field else null
        }
    var albumColorFilter: PorterDuffColorFilter? = null
        set(value) {
            field = value
            if (displayingArtwork) {
                binding.colorFilter = value
            }
        }

    companion object {
        const val DISPLAY_OFFSET = 3
    }


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settingsViewModel = ViewModelProvider(this)[SettingsViewModel::class.java]
        val context = requireContext()
        torqueRefresher.initialize(context)
        // The virtual context is for drawing only; use the real phone host
        // for Android receiver and service lifecycle ownership.
        torqueService.startTorque(if (previewRenderContext() != null) requireActivity() else context)
        fuelTracker.start()
        val registerWithView = { call: suspend (Flow<UserPreference>) -> Unit ->
            lifecycleScope.launch {
                viewReady.await()
                call(context.dataStore.data)
            }
        }
        registerWithView {
            data -> data.map {
                it.selectedBackground
            }.distinctUntilChanged().collect {
                setupBackground(it)
                albumArtReady.countDown()
            }
        }
        registerWithView {
            data -> data.collect {
                TorqueRefresher.REFRESH_INTERVAL = (if (it.refreshIntervalMs == 0) 300 else it.refreshIntervalMs).toLong()
                val screenIndex = abs(it.currentScreen) % it.screensCount
                if (loggedDashboardIndex != screenIndex) {
                    DiagnosticLog.flushRecords()
                    DiagnosticLog.event("DASHBOARD_CHANGE", "old=$loggedDashboardIndex new=$screenIndex")
                    loggedDashboardIndex = screenIndex
                }
                val screens = it.screensList[screenIndex]
                val showChartChanged = binding.showChart != it.showChart
                dashboardTitle = screens.title
                binding.title = screens.title
            binding.showBtns = false
            settingsViewModel.chartVisible.value = it.showChart
                settingsViewModel.minMaxBelow.value = it.minMaxBelow
                shouldDisplayArtwork = it.albumArt

                albumArtReady.countDown()

                if (it.showChart) {
                    torqueChart.setupItems(
                        screens.gaugesList.mapIndexed { index, display ->
                            torqueRefresher.updateIfNeeded(index, screenIndex, display)
                        }.toTypedArray()
                    )
                } else {
                    screens.gaugesList.forEachIndexed { index, display ->
                        if (showChartChanged || torqueRefresher.hasChanged(index, display, screenIndex)) {
                            val clock = torqueRefresher.populateQuery(index, screenIndex, display)
                            guages[index]?.setupClock(clock)
                        }
                    }
                }
                setupConfiguredBar(screenIndex, it)
                screens.displaysList.forEachIndexed { index, display ->
                    if (torqueRefresher.hasChanged(index + DISPLAY_OFFSET, display, screenIndex)) {
                        val td = torqueRefresher.populateQuery(
                            index + DISPLAY_OFFSET,
                            screenIndex,
                            display
                        )
                        displays[index]?.setupElement(td)
                    }
                }
                PerformancePollingOwnership.foregroundDashboardChanged(screenIndex)
                if (isResumed) {
                    PerformancePollingOwnership.foregroundPollingStarting()
                    torqueRefresher.makeExecutors(torqueService)
                }
            }
        }
        registerWithView {
            data -> data.map {
                it.opacity
            }.distinctUntilChanged().collect {
                binding.gaugeAlpha = if (it == 0) 1f else 0.01f * it
            }
        }
        registerWithView {
            data -> data.map {
                it.darkenArt
            }.distinctUntilChanged().collect {
                albumColorFilter = if (it != 0) {
                    PorterDuffColorFilter(
                        Color.valueOf(0f, 0f, 0f, it * 0.01f).toArgb(),
                        PorterDuff.Mode.DARKEN,
                    )
                } else null
            }
        }
        if (Build.VERSION.SDK_INT >= 31) {
            registerWithView {
                data -> data.map {
                    it.blurArt
                }.distinctUntilChanged().collect {
                    albumBlurEffect = if (it != 0) {
                        val blurFloat = it.toFloat()
                        RenderEffect.createBlurEffect(
                            blurFloat, blurFloat,
                            Shader.TileMode.MIRROR
                        )
                    } else null
                }
            }
        }
        registerWithView {
            data -> data.map {
                it.selectedTheme
            }.distinctUntilChanged().collect { selectedTheme ->
                binding.cadillacVSeriesBadge.visibility =
                    if (selectedTheme == "Cadillac V-Sport") View.VISIBLE else View.GONE
            }
        }
        registerWithView {
            data -> data.map {
                it.selectedFont
            }.distinctUntilChanged().collect(
                this@DashboardFragment::setupTypeface
            )
        }
        registerWithView {
            data -> data.map {
                it.centerGaugeLarge
            }.distinctUntilChanged().collect(
                this@DashboardFragment::updateScale
            )
        }
        registerWithView{
            torqueRefresher.connectStatus.collect {
                if (currentConnectionStatus != it) {
                    val elapsed = android.os.SystemClock.elapsedRealtime() - connectionLogStartMs
                    DiagnosticLog.event("CONNECTION_STATE", "old=$currentConnectionStatus new=$it elapsedMs=$elapsed")
                    if (it == ConnectStatus.CONNECTING_ECU) DiagnosticLog.event("ECU_CONNECT_WAIT", "elapsedMs=$elapsed")
                    if (it == ConnectStatus.CONNECTED) DiagnosticLog.event("GAUGE_DATA_CONNECTED", "elapsedMs=$elapsed")
                    if (currentConnectionStatus == ConnectStatus.CONNECTED && it != ConnectStatus.CONNECTED) DiagnosticLog.event("GAUGE_DATA_DISCONNECTED", "elapsedMs=$elapsed new=$it")
                }
                currentConnectionStatus = it
                if (it != ConnectStatus.CONNECTING_TORQUE) {
                    torqueStartupHandler.removeCallbacks(torqueStartupTimeout)
                    torqueStartupTimedOut = false
                }
                binding.status = when (it) {
                    ConnectStatus.CONNECTING_TORQUE -> R.string.status_connecting_torque
                    ConnectStatus.CONNECTING_ECU -> R.string.status_connecting_to_ecu
                    ConnectStatus.SETUP_GAUGE -> R.string.status_setup_gauges
                    ConnectStatus.CONNECTED -> 0
                }
                updateConnectionIndicators()
                binding.executePendingBindings()
                renderHeaderStatus()
            }
        }
        registerWithView {
            torqueRefresher.communicationFault.collect {
                communicationFaultActive = it
                updateConnectionIndicators()
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        Timber.i("onCreateView")
        binding = FragmentDashboardBinding.inflate(inflater, container, false)
        displayedHeaderIcon = null
        binding.connectingEcu = false
        binding.brokenLink = false
        torqueStartupTimedOut = false
        torqueStartupHandler.removeCallbacks(torqueStartupTimeout)
        torqueStartupHandler.postDelayed(torqueStartupTimeout, 5_000L)

        settingsViewModel.typefaceLiveData.observe(viewLifecycleOwner) {
            binding.font = it
        }
        settingsViewModel.chartVisible.observe(viewLifecycleOwner) {
            binding.showChart = it
            binding.dashContent.translationY = if (it) 0f else -10f * resources.displayMetrics.density
            scheduleDisplayAlignment()
        }
        settingsViewModel.minMaxBelow.observe(viewLifecycleOwner) {
            binding.minMaxBelow = it
        }

        rootView = binding.root

        mLayoutDashboard = rootView.findViewById(R.id.layoutDashboard)
        mBtnNext = binding.nextBtn
        mBtnPrev = binding.prevButton
        mBtnNext.setOnClickListener { setScreen(1) }
        mBtnPrev.setOnClickListener  { setScreen(-1) }
        binding.chartBtn.setOnClickListener { toggleShowChart(binding.showChart != true)  }
        configureQuickClockHold()
        mTitleElement = binding.textTitle
        mWrapper = binding.includeWrap
        mConStatus = binding.conStatus
        gaugeViews[0] = binding.gaugeLeft
        gaugeViews[1] = binding.gaugeCenter
        gaugeViews[2] = binding.gaugeRight
        allRoundGaugesLarge = requireContext().getSharedPreferences("round_gauge_display", Context.MODE_PRIVATE)
            .getBoolean("all_round_gauges_large", false)
        applyRoundGaugeScale()
        // Gauge sizes are adjusted through Quick Controls.

        guages[0] = childFragmentManager.findFragmentById(R.id.gaugeLeft)!! as TorqueGauge
        guages[1] = childFragmentManager.findFragmentById(R.id.gaugeCenter)!! as TorqueGauge
        guages[2] = childFragmentManager.findFragmentById(R.id.gaugeRight)!! as TorqueGauge
        displays[0] = childFragmentManager.findFragmentById(R.id.display1)!! as TorqueDisplay
        displays[1] = childFragmentManager.findFragmentById(R.id.display2)!! as TorqueDisplay
        displays[2] = childFragmentManager.findFragmentById(R.id.display3)!! as TorqueDisplay
        displays[3] = childFragmentManager.findFragmentById(R.id.display4)!! as TorqueDisplay
        displays[2]!!.isBottomDisplay = true
        displays[3]!!.isBottomDisplay = true
        torqueChart = childFragmentManager.findFragmentById(R.id.chartFrag)!! as TorqueChart
        loadBar = childFragmentManager.findFragmentById(R.id.loadBar)!! as TorqueLoadBar
        // Reposition the small displays whenever the measured dial geometry changes.
        val geometryListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            scheduleDisplayAlignment()
        }
        listOf(binding.dashContent, binding.gaugeLeft, binding.gaugeCenter, binding.gaugeRight).forEach {
            it.addOnLayoutChangeListener(geometryListener)
        }
        listOf(binding.gaugeLeft, binding.gaugeCenter, binding.gaugeRight).forEach { gauge ->
            gauge.findViewById<View>(R.id.dial)?.addOnLayoutChangeListener(geometryListener)
        }
        scheduleDisplayAlignment()
        val filter = IntentFilter().apply { addAction("KEY_DOWN") }
        LocalBroadcastManager.getInstance(requireContext())
            .registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(p0: Context?, intent: Intent?) {
                    when (intent?.getIntExtra("KEY_CODE", 0)) {
                        // Four-way DPAD toggles belong to Android Auto, not V-Sport Gauges.
                        // Physical wheel rotation is handled by ACTION_SCROLL below.
                        281 -> handleRotaryStep(1) // Legacy rotary key event
                    }
                }
            }, filter)
        val gestureDetector =
            GestureDetector(rootView.context, object : GestureDetector.SimpleOnGestureListener() {
                override fun onFling(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    velocityX: Float,
                    velocityY: Float
                ): Boolean {
                    if (e1 != null) {
                        val diffX = e2.x - e1.x
                        val diffY = e2.y - e1.y

                        // Set a minimum swipe distance threshold (e.g., 100 pixels)
                        if (abs(diffX) > abs(diffY) && abs(diffX) > 100) {
                            if (diffX > 0) {
                                // Swipe Right
                                setScreen(-1)
                            } else {
                                // Swipe Left
                                setScreen(1)
                            }
                            return true
                        } else if (abs(diffY) > abs(diffX) && abs(diffY) > 100) {
                            toggleShowChart(binding.showChart != true)
                        }
                    }
                    return false
                }
            })
        rootView.setOnTouchListener { v, event ->
            gestureDetector.onTouchEvent(event)
            if (event.action == MotionEvent.ACTION_UP) {
                v.performClick() // Handle accessibility
            }
            true
        }
        configureRotaryInput()
        return rootView
    }


    private var alignmentPreDrawListener: ViewTreeObserver.OnPreDrawListener? = null

    private fun scheduleDisplayAlignment() {
        if (!::binding.isInitialized || alignmentPreDrawListener != null) return
        val container = binding.dashContent
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (alignDisplaysBetweenDials()) {
                    if (container.viewTreeObserver.isAlive) {
                        container.viewTreeObserver.removeOnPreDrawListener(this)
                    }
                    alignmentPreDrawListener = null
                }
                return true
            }
        }
        alignmentPreDrawListener = listener
        container.viewTreeObserver.addOnPreDrawListener(listener)
    }

    private fun applyRoundGaugeScale() {
        // Keep the outer edges of the side gauge views on the dashboard boundaries.
        // Scaling around the default center pivot pushes those edges offscreen.
        binding.gaugeLeft.pivotX = 0f
        binding.gaugeCenter.pivotX = binding.gaugeCenter.width / 2f
        binding.gaugeCenter.post { binding.gaugeCenter.pivotX = binding.gaugeCenter.width / 2f }
        binding.gaugeRight.pivotX = binding.gaugeRight.width.toFloat()
        binding.gaugeRight.post { binding.gaugeRight.pivotX = binding.gaugeRight.width.toFloat() }
        // Scale all three gauges vertically about the center of their containers.
        // Keep the side gauges' horizontal pivots at the dashboard edges.
        listOf(binding.gaugeLeft, binding.gaugeCenter, binding.gaugeRight).forEach { gauge ->
            gauge.pivotY = gauge.height / 2f
            gauge.post { gauge.pivotY = gauge.height / 2f }
        }
        // The center remains controlled by the existing persisted centerGaugeLarge setting.
        binding.largeCenter = allRoundGaugesLarge || centerGaugeLarge
        binding.allRoundLarge = allRoundGaugesLarge
        // Wait until the scaled dial geometry has been laid out.
        scheduleDisplayAlignment()
    }

    /**
     * Center both pairs of trip displays in the actual horizontal space between
     * the rendered dial circles, accounting for each dial's scale and pivot.
     * Do not infer dial edges from the FragmentContainerView thirds.
     */
    /**
     * Match View.transformMatrixToGlobal on API 28 without calling its API 29 method.
     * Parent scrolling, view position and the view's own transform are applied in
     * the same order as Android's View implementation.
     */
    private fun transformToGlobalCompat(view: View, out: Matrix) {
        if (Build.VERSION.SDK_INT >= 29) {
            view.transformMatrixToGlobal(out)
            return
        }
        val parent = view.parent
        if (parent is View) {
            transformToGlobalCompat(parent, out)
            out.preTranslate(-parent.scrollX.toFloat(), -parent.scrollY.toFloat())
        }
        out.preTranslate(view.left.toFloat(), view.top.toFloat())
        if (!view.matrix.isIdentity) out.preConcat(view.matrix)
    }

    private fun alignDisplaysBetweenDials(): Boolean {
        if (::binding.isInitialized && binding.showChart == true) return true
        if (!isAdded || !::binding.isInitialized || binding.dashContent.width <= 0) return false
        val container = binding.dashContent
        val toGlobal = Matrix()
        transformToGlobalCompat(container, toGlobal)
        val fromGlobal = Matrix()
        if (!toGlobal.invert(fromGlobal)) return false

        fun dialEdges(gauge: View): Pair<Float, Float>? {
            val dial = gauge.findViewById<View>(R.id.dial) ?: return null
            if (dial.width <= 0 || dial.height <= 0) return null
            val radius = minOf(dial.width, dial.height) / 2f
            val cx = dial.width / 2f
            val cy = dial.height / 2f
            val edges = floatArrayOf(cx - radius, cy, cx + radius, cy)
            val matrix = Matrix()
            transformToGlobalCompat(dial, matrix)
            matrix.mapPoints(edges)
            fromGlobal.mapPoints(edges)
            return minOf(edges[0], edges[2]) to maxOf(edges[0], edges[2])
        }

        // The edge pivots keep the containers onscreen, but enlarge their
        // centered dials inward. Use the actual spare outer space to move the
        // enlarged side dials outward before centering the four Views.
        binding.executePendingBindings()
        val leftMeasured = dialEdges(binding.gaugeLeft) ?: return false
        val middle = dialEdges(binding.gaugeCenter) ?: return false
        val rightMeasured = dialEdges(binding.gaugeRight) ?: return false
        val leftGauge = binding.gaugeLeft
        val rightGauge = binding.gaugeRight
        val leftBase = leftMeasured.first - leftGauge.translationX
        val rightBase = rightMeasured.second - rightGauge.translationX
        val leftShift = if (allRoundGaugesLarge) -leftBase.coerceAtLeast(0f) else 0f
        val rightShift = if (allRoundGaugesLarge)
            (container.width - rightBase).coerceAtLeast(0f) else 0f
        leftGauge.translationX = leftShift
        rightGauge.translationX = rightShift
        val left = dialEdges(leftGauge) ?: return false
        val right = dialEdges(rightGauge) ?: return false
        val leftGapCenter = (left.second + middle.first) / 2f
        val rightGapCenter = (middle.second + right.first) / 2f

        // Each display is constrained between a movable guideline and the
        // fixed 50% guideline, so its CENTER is the average of those positions.
        val width = container.width.toFloat()
        fun setGuide(guide: View, displayCenter: Float) {
            val percent = (2f * displayCenter / width - 0.5f).coerceIn(0f, 1f)
            val params = guide.layoutParams as ConstraintLayout.LayoutParams
            if (kotlin.math.abs(params.guidePercent - percent) > 0.0001f) {
                params.guidePercent = percent
                guide.layoutParams = params
            }
        }
        setGuide(binding.line25, leftGapCenter)
        setGuide(binding.line75, rightGapCenter)
        return true
    }

    private fun showRefreshIntervalSlider() {
        if (!isAdded || refreshIntervalOverlay != null) return

        val context = requireContext()
        val initialValue = TorqueRefresher.REFRESH_INTERVAL.toInt().coerceIn(50, 500)
        refreshIntervalInitialValue = initialValue
        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val overlay = FrameLayout(context).apply {
            setBackgroundColor(overlayDimColor)
            elevation = dp(20).toFloat()
            isClickable = true
            isFocusable = true
            contentDescription = "Gauge refresh interval controls"
            setOnClickListener { dismissRefreshIntervalOverlay(restore = true) }
        }

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), dp(22), dp(28), dp(20))
            background = GradientDrawable().apply {
                setColor(Color.rgb(34, 34, 34))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.LTGRAY)
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { }
        }

        val title = TextView(context).apply {
            text = "Gauge Refresh Interval"
            textSize = 21f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        val valueLabel = TextView(context).apply {
            text = "Gauge refresh: $initialValue ms"
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        val slider = SeekBar(context).apply {
            max = 450
            progress = initialValue - 50
            contentDescription = "Gauge refresh interval, 50 to 500 milliseconds"
        }

        panel.addView(title, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })
        panel.addView(valueLabel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })
        panel.addView(slider, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(18) })

        val buttonRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val cancelButton = TextView(context).apply {
            text = "CANCEL"
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.DKGRAY)
                cornerRadius = dp(6).toFloat()
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { dismissRefreshIntervalOverlay(restore = true) }
        }
        val saveButton = TextView(context).apply {
            text = "SAVE"
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.rgb(40, 95, 145))
                cornerRadius = dp(6).toFloat()
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val value = 50 + slider.progress
                TorqueRefresher.REFRESH_INTERVAL = value.toLong()
                DiagnosticLog.event("REFRESH_INTERVAL", "old=$refreshIntervalInitialValue new=$value")
                val appContext = context.applicationContext
                lifecycleScope.launch {
                    appContext.dataStore.updateData { current ->
                        current.toBuilder().setRefreshIntervalMs(value).build()
                    }
                }
                dismissRefreshIntervalOverlay(restore = false)
            }
        }
        buttonRow.addView(cancelButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginEnd = dp(10)
        })
        buttonRow.addView(saveButton, LinearLayout.LayoutParams(0, dp(48), 1f))
        panel.addView(buttonRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val value = 50 + progress
                valueLabel.text = "Gauge refresh: $value ms"
                if (quickSliderMode == "refresh") quickTouch()
                TorqueRefresher.REFRESH_INTERVAL = value.toLong()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        val panelWidth = minOf(dp(520), overlayWidthPx() - dp(40))
        overlay.addView(panel, FrameLayout.LayoutParams(
            panelWidth, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        ))
        val overlayParams = ConstraintLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ).apply {
            startToStart = ConstraintLayout.LayoutParams.PARENT_ID
            endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
            topToTop = ConstraintLayout.LayoutParams.PARENT_ID
            bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
        }
        mLayoutDashboard.addView(overlay, overlayParams)
        refreshIntervalOverlay = overlay
        if (quickSliderMode == "refresh") { quickSliderControl = slider; quickSliderSave = saveButton }
    }

    private fun dismissRefreshIntervalOverlay(restore: Boolean) {
        val overlay = refreshIntervalOverlay ?: return
        if (restore) {
            TorqueRefresher.REFRESH_INTERVAL = refreshIntervalInitialValue.toLong()
        }
        (overlay.parent as? ViewGroup)?.removeView(overlay)
        refreshIntervalOverlay = null
        if (quickSliderMode == "refresh") openQuickControls()
    }
    private fun showPollingIntervalSlider() {
        if (!isAdded || pollingIntervalOverlay != null || refreshIntervalOverlay != null) return
        val context = requireContext()
        val initialValue = TorqueRefresher.SAMPLE_INTERVAL.toInt().coerceIn(50, 500)
        pollingIntervalInitialValue = initialValue
        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()
        val overlay = FrameLayout(context).apply {
            setBackgroundColor(overlayDimColor)
            elevation = dp(20).toFloat()
            isClickable = true
            isFocusable = true
            setOnClickListener { dismissPollingIntervalOverlay(restore = true) }
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), dp(22), dp(28), dp(20))
            background = GradientDrawable().apply {
                setColor(Color.rgb(34, 34, 34))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.LTGRAY)
            }
            isClickable = true
            setOnClickListener { }
        }
        val title = TextView(context).apply {
            text = "PID Polling Interval"
            textSize = 21f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        val valueLabel = TextView(context).apply {
            text = "PID polling: $initialValue ms"
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        val slider = SeekBar(context).apply {
            max = 450
            progress = initialValue - 50
            contentDescription = "PID polling interval, 50 to 500 milliseconds"
        }
        panel.addView(title, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        panel.addView(valueLabel, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        panel.addView(slider, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(18) })
        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val cancel = TextView(context).apply {
            text = "CANCEL"
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.DKGRAY)
                cornerRadius = dp(6).toFloat()
            }
            isClickable = true
            setOnClickListener { dismissPollingIntervalOverlay(restore = true) }
        }
        val save = TextView(context).apply {
            text = "SAVE"
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.rgb(40, 95, 145))
                cornerRadius = dp(6).toFloat()
            }
            isClickable = true
            setOnClickListener { dismissPollingIntervalOverlay(restore = false) }
        }
        buttons.addView(cancel, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(10) })
        buttons.addView(save, LinearLayout.LayoutParams(0, dp(48), 1f))
        panel.addView(buttons, LinearLayout.LayoutParams(-1, -2))
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser && quickSliderMode != "poll") return
                if (quickSliderMode == "poll") quickTouch()
                val value = 50 + progress
                valueLabel.text = "PID polling: $value ms"
                TorqueRefresher.setGlobalPollingInterval(context, value.toLong())
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        val panelWidth = minOf(dp(520), overlayWidthPx() - dp(40))
        overlay.addView(panel, FrameLayout.LayoutParams(panelWidth, -2, Gravity.CENTER))
        mLayoutDashboard.addView(overlay, ConstraintLayout.LayoutParams(-1, -1).apply {
            startToStart = ConstraintLayout.LayoutParams.PARENT_ID
            endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
            topToTop = ConstraintLayout.LayoutParams.PARENT_ID
            bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
        })
        pollingIntervalOverlay = overlay
        if (quickSliderMode == "poll") { quickSliderControl = slider; quickSliderSave = save }
    }

    private fun dismissPollingIntervalOverlay(restore: Boolean) {
        val overlay = pollingIntervalOverlay ?: return
        if (restore) {
            TorqueRefresher.setGlobalPollingInterval(requireContext(), pollingIntervalInitialValue.toLong())
        }
        (overlay.parent as? ViewGroup)?.removeView(overlay)
        pollingIntervalOverlay = null
        if (quickSliderMode == "poll") openQuickControls()
    }

    private fun setupConfiguredBar(screenIndex: Int, settings: UserPreference) {
        // The horizontal bar uses the same persisted Display configuration as
        // a round gauge. Only its renderer is different.
        val barDisplay = settings.screensList[screenIndex].horizontalGauge
        val showBar = !barDisplay.disabled && barDisplay.pid.isNotBlank()
        loadBar.view?.visibility = if (showBar) View.VISIBLE else View.GONE
        if (!showBar) {
            torqueRefresher.removeQuery(7)
            return
        }
        // Match the round gauges: pass the saved Display, including its exact
        // Torque PID identifier, straight through to TorqueRefresher.
        // The horizontal bar changes only the renderer, not PID construction.
        val configuredDisplay = barDisplay
        val barPid = configuredDisplay.pid.removePrefix("torque_")
        val barData = if (torqueRefresher.hasChanged(7, configuredDisplay, screenIndex)) {
            torqueRefresher.populateQuery(7, screenIndex, configuredDisplay)
        } else torqueRefresher.data[7]!!
        barData.allowInitialZeroUpdates = true
        loadBar.setupBar(
            barData,
            if (configuredDisplay.hasHorizontalMinValue()) configuredDisplay.horizontalMinValue else configuredDisplay.minValue.toDouble(),
            if (configuredDisplay.hasHorizontalMaxValue()) configuredDisplay.horizontalMaxValue else configuredDisplay.maxValue.toDouble(),
            configuredDisplay.label.ifBlank { "PID $barPid" },
            configuredDisplay.showLabel,
            configuredDisplay.wholeNumbers,
            configuredDisplay.ticksActive,
            configuredDisplay.allTimePeakActive,
            configuredDisplay.unit
        )
    }

    fun setScreen(direction: Int) {
        if (screensAnimating) return
        screensAnimating = true
        val duration = resources.getInteger(android.R.integer.config_shortAnimTime).toLong()
        mTitleElement.animate().alpha(0f).duration = duration
        mWrapper.animate()!!.translationX((rootView.width * -direction).toFloat()).setDuration(
            duration
        ).alpha(0f).setListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                lifecycleScope.launch {
                    requireContext().dataStore.updateData {
                            currentSettings ->
                        currentSettings.toBuilder().setCurrentScreen(
                            (currentSettings.screensCount +
                                    currentSettings.currentScreen +
                                    direction
                                    ) % currentSettings.screensCount
                        ).build()
                    }
                    mWrapper.translationX = (rootView.width * direction).toFloat()
                    mWrapper.alpha = 1f
                    mWrapper.animate().setListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            screensAnimating = false
                        }
                    }).translationX(0f).duration = duration
                    mTitleElement.animate().alpha(1f).duration = duration
                }
            }
        })
    }

    fun toggleShowChart(showChart: Boolean) {
        if (screensAnimating) return
        screensAnimating = true
        mWrapper.animate()!!.alpha(0f).setDuration(
            300
        ).setListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                mWrapper.animate()!!.alpha(1f).setDuration(300).setListener(
                    object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            screensAnimating = false
                        }
                    }
                )
                lifecycleScope.launch {
                    context?.dataStore?.updateData { currentSettings ->
                        currentSettings.toBuilder().setShowChart(showChart).build()
                    }
                }
            }
        })
    }

    override fun setupStatusBar(sc: StatusBarController) {
        sc.hideTitle()
    }

    override fun onResume() {
        PerformancePollingOwnership.foregroundOpened()
        Timber.d("onResume")
        super.onResume()
        AplStatus.requestService(requireContext())
        aplIndicatorHandler.removeCallbacks(aplIndicatorCheck)
        aplIndicatorHandler.post(aplIndicatorCheck)
        tankSummaryHandler.removeCallbacks(tankSummaryCheck)
        tankSummaryHandler.post(tankSummaryCheck)
        if (currentConnectionStatus == ConnectStatus.CONNECTING_TORQUE && !torqueStartupTimedOut) {
            torqueStartupHandler.removeCallbacks(torqueStartupTimeout)
            torqueStartupHandler.postDelayed(torqueStartupTimeout, 5_000L)
        }
        lifecycleScope.launch {
            if (isResumed && PerformancePollingOwnership.isForeground()) {
                loggedDashboardIndex?.let { PerformancePollingOwnership.foregroundDashboardChanged(it) }
                PerformancePollingOwnership.foregroundPollingStarting()
                torqueRefresher.makeExecutors(torqueService)
                torqueRefresher.reconcileStartupConnection(torqueService)
                binding.executePendingBindings()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch {
            viewReady.countDown()
        }
    }

    override fun onStop() {
        super.onStop()
        mStarted = false
    }

    override fun onPause() {
        val previewBattery = previewHost()?.startupBatterySession
        if (previewBattery != null) previewBattery.displayLeft() else HeaderStatus.displayLeft()
        aplIndicatorHandler.removeCallbacks(aplIndicatorCheck)
        tankSummaryHandler.removeCallbacks(tankSummaryCheck)
        tankSummaryOverlay?.let { (it.parent as? ViewGroup)?.removeView(it) }
        tankSummaryOverlay = null
        Timber.d("onPause")
        logoLongPressHandler.removeCallbacksAndMessages(null)
        torqueStartupHandler.removeCallbacks(torqueStartupTimeout)
        dismissAplPlayback(false)
        closeQuickControls()
        dismissRefreshIntervalOverlay(restore = true)
        dismissPollingIntervalOverlay(restore = true)
        super.onPause()
        torqueRefresher.stopExecutors()
        PerformancePollingOwnership.foregroundClosed()
    }

    override fun onDestroy() {
        aplIndicatorHandler.removeCallbacks(aplIndicatorCheck)
        FuelMonitor.dashboardClosed()
        super.onDestroy()
        torqueService.onDestroy(requireContext())
        // Background fuel monitoring may still require Torque; do not request quit.
        DiagnosticLog.endSession()
    }

    override suspend fun onMediaChanged(medadata: MediaMetadata?) {
        Timber.i("Got new metadata $medadata shouldDisplay: $shouldDisplayArtwork")
        albumArtReady.await()
        if (!shouldDisplayArtwork) return
        if (medadata != null) {
            binding.backgroundBitmap = metaDataToArt(medadata)
            if (binding.backgroundBitmap != null) {
                binding.blurEffect = albumBlurEffect
                binding.colorFilter = albumColorFilter
                displayingArtwork = true
                return
            }
        }
        setupBackground(lastBackground)
    }

    private fun updateScale(largeCenter: Boolean) {
        centerGaugeLarge = largeCenter
        applyRoundGaugeScale()
    }

    private fun setupBackground(newBackground: String?) {
        lastBackground = context?.let {
            resources.getIdentifier(
                newBackground ?: "background_incar_black",
                "drawable",
                it.packageName
            )
        } ?: lastBackground
        setupBackground(lastBackground)
    }

    private fun setupBackground(resource: Int) {
        binding.blurEffect = null
        binding.colorFilter = null
        displayingArtwork = false
        binding.backgroundResource = resource
    }


    fun handleQuickKey(keyCode: Int): Boolean {
        aplPlayback?.let { playback ->
            val direction = when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> AplPlaybackNavigation.Direction.LEFT
                KeyEvent.KEYCODE_DPAD_RIGHT -> AplPlaybackNavigation.Direction.RIGHT
                KeyEvent.KEYCODE_DPAD_UP -> AplPlaybackNavigation.Direction.UP
                KeyEvent.KEYCODE_DPAD_DOWN -> AplPlaybackNavigation.Direction.DOWN
                else -> null
            }
            if (direction != null) {
                playback.directional(direction)
                DiagnosticLog.event("APL_PLAYBACK_DIRECTION", "direction=$direction")
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_BACK) { playback.back(); return true }
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) { playback.select(); return true }
        }
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (quickOverlay == null && quickSliderMode.isEmpty()) return false
            quickBack()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (quickSliderMode.isNotEmpty()) quickSliderSave?.performClick()
            else if (quickOverlay == null) openQuickControls()
            else quickSelect()
            return true
        }
        return false
    }

    private fun configureQuickClockHold() {
        val clock = binding.dashboardClock
        val action = Runnable { openQuickControls() }
        clock.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    logoLongPressHandler.removeCallbacks(action)
                    logoLongPressHandler.postDelayed(action, 3_000L)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    logoLongPressHandler.removeCallbacks(action)
            }
            true
        }
    }

    private fun quickTouch() {
        quickHandler.removeCallbacks(quickTimeout)
        // Keep diagnostics open until the user explicitly exits it.
        if (quickPage != "diagnostics" && quickPage != "battery" && quickPage != "apl" && quickPage != "aplLive" && quickPage != "aplStats" && quickPage != "aplFiles" && quickPage != "update") quickHandler.postDelayed(quickTimeout, 5_000L)
    }

    private fun closeQuickControls() {
        stopQuickUpdate()
        aplFileJob?.cancel(); aplFileJob = null
        resetTorqueReadSpeed()
        diagnosticsHandler.removeCallbacks(diagnosticsRefresh)
        diagnosticsValueViews = emptyList()
        aplLiveText = null
        aplBufferBar = null
        aplBufferHeading = null
        expiredBar = null
        suspectBar = null
        cachedBar = null
        diagnosticConnection = null
        diagnosticStream = null
        diagnosticSource = null
        diagnosticSourceBar = null
        diagnosticSourceScale = emptyList()
        quickHandler.removeCallbacks(quickTimeout)
        quickOverlay?.let { (it.parent as? ViewGroup)?.removeView(it) }
        quickOverlay = null
        quickSliderMode = ""
        quickSliderControl = null
        quickSliderSave = null
        dismissPollingIntervalOverlay(true)
        dismissRefreshIntervalOverlay(true)
    }

    private fun openQuickControls(page: String = "main") {
        if (page != "update") stopQuickUpdate()
        if (page != "aplFiles") { aplFileJob?.cancel(); aplFileJob = null }
        resetTorqueReadSpeed()
        val returning = (quickOverlay != null && quickPage != "main") || quickSliderMode.isNotEmpty()
        diagnosticsHandler.removeCallbacks(diagnosticsRefresh)
        diagnosticsValueViews = emptyList()
        aplLiveText = null
        aplBufferBar = null
        aplBufferHeading = null
        expiredBar = null
        suspectBar = null
        cachedBar = null
        diagnosticConnection = null
        diagnosticStream = null
        diagnosticSource = null
        diagnosticSourceBar = null
        diagnosticSourceScale = emptyList()
        quickOverlay?.let { (it.parent as? ViewGroup)?.removeView(it) }
        quickOverlay = null
        quickPage = page
        quickIndex = QuickMenuNavigation.initialIndex(page, returning, quickMain.size)
        quickSliderMode = ""
        renderQuickControls()
    }

    private fun quickBack() {
        if (quickSliderMode.isNotEmpty()) {
            if (quickSliderMode == "poll") dismissPollingIntervalOverlay(true)
            else dismissRefreshIntervalOverlay(true)
            // The slider dismissal already returns to Quick Controls.
        } else if (quickPage == "main") closeQuickControls()
        else openQuickControls(when (quickPage) {
            "confirm" -> if (quickResetSelection == 3) "reset" else "dailyReset"
            "dailyReset" -> "reset"
            "fontLevels", "fontOffset" -> "fonts"
            "fonts" -> "sizes"
            "aplLive", "aplStats", "aplFiles" -> "apl"
            else -> "main"
        })
    }

    private fun quickRotate(direction: Int) {
        quickTouch()
        if (quickSliderMode.isNotEmpty()) {
            quickSliderControl?.let { it.progress = QuickMenuNavigation.sliderProgress(it.progress, direction, it.max) }
            return
        }
        val count = when (quickPage) {
            "main" -> quickMain.size
            "apl" -> 5
            "aplFiles" -> aplFiles.size + 1
            "reset" -> quickReset.size
            "dailyReset" -> quickDailyReset.size
            "sizes" -> quickSizes.size
            "fonts" -> quickFonts.size
            "fontLevels" -> quickFontLevels.size
            "fontOffset" -> 3
            "timing" -> quickTiming.size
            "confirm", "update" -> 2
            else -> 1
        }
        quickIndex = QuickMenuNavigation.rotate(quickIndex, direction, count)
        renderQuickControls()
    }

    private fun quickSelect() {
        quickTouch()
        when (quickPage) {
            "main" -> when (quickIndex) {
                0 -> openQuickControls("reset")
                1 -> openQuickControls("sizes")
                2 -> openQuickControls("timing")
                3 -> openQuickControls("diagnostics")
                4 -> openQuickControls("battery")
                5 -> {
                    closeQuickControls()
                    showTankSummary(fuelTracker.previewSummary(), preview = true)
                }
                6 -> {
                    if (previewHost() == null) AplStatus.acknowledgeRecording(requireContext())
                    openQuickControls("apl")
                    renderHeaderStatus()
                }
                7 -> openQuickUpdate()
                8 -> closeQuickControls()
                else -> closeQuickControls()
            }
            "update" -> if (quickIndex == 0) selectQuickUpdate() else openQuickControls()
            "timing" -> when (quickIndex) {
                0 -> openQuickSlider(true)
                1 -> openQuickSlider(false)
                else -> openQuickControls()
            }
            "reset" -> when (quickIndex) {
                0 -> { quickResetSelection = 3; openQuickControls("confirm") }
                1 -> openQuickControls("dailyReset")
                else -> openQuickControls()
            }
            "dailyReset" -> if (quickIndex == 3) openQuickControls("reset")
                else { quickResetSelection = quickIndex; openQuickControls("confirm") }
            "confirm" -> {
                if (quickIndex == 0) {
                    if (quickResetSelection == 3) FuelMonitor.resetTrip3()
                    else DailyPeakStore.resetToday(requireContext(),
                        resetMin = quickResetSelection != 0, resetMax = quickResetSelection != 1)
                }
                openQuickControls(if (quickResetSelection == 3) "reset" else "dailyReset")
            }
            "sizes" -> when (quickIndex) {
                0 -> changeQuickSize(true)
                1 -> changeQuickSize(false)
                2 -> openQuickControls("fonts")
                else -> openQuickControls()
            }
            "fonts" -> when (quickIndex) {
                0 -> { quickFontTarget = "round_font"; openQuickControls("fontLevels") }
                1 -> openQuickControls("fontOffset")
                2 -> { quickFontTarget = "horizontal_font"; openQuickControls("fontLevels") }
                3 -> { quickFontTarget = "view_font"; openQuickControls("fontLevels") }
                else -> openQuickControls("sizes")
            }
            "fontLevels" -> if (quickIndex == 3) openQuickControls("fonts") else {
                typographyPrefs.edit().putInt(quickFontTarget, quickIndex).apply()
                refreshGaugeTypography()
                openQuickControls("fonts")
            }
            "fontOffset" -> when (quickIndex) {
                0, 1 -> {
                    val delta = if (quickIndex == 0) -1 else 1
                    typographyPrefs.edit().putInt("round_tick_offset",
                        (typographyPrefs.getInt("round_tick_offset", 0) + delta).coerceIn(-25, 25)).apply()
                    refreshGaugeTypography()
                    renderQuickControls()
                }
                else -> openQuickControls("fonts")
            }
            "apl" -> when (quickIndex) {
                0 -> { AplStatus.setEnabled(requireContext(), !AplStatus.enabled(requireContext())); renderQuickControls() }
                1 -> openQuickControls("aplStats")
                2 -> openQuickControls("aplLive")
                3 -> loadAplFiles()
                else -> openQuickControls()
            }
            "aplLive", "aplStats" -> openQuickControls("apl")
            "aplFiles" -> if (quickIndex in aplFiles.indices) openAplRecording(aplFiles[quickIndex]) else openQuickControls("apl")
            "diagnostics", "battery" -> openQuickControls()
            else -> openQuickControls()
        }
    }

    private fun refreshGaugeTypography() {
        guages.forEach { it?.applyGaugeTypography() }
        if (::loadBar.isInitialized) loadBar.applyGaugeTypography()
        displays.forEach { it?.applyViewTypography() }
        AppStateStore.changed(requireContext())
    }

    private fun changeQuickSize(all: Boolean) {
        val nextAll = if (all) !allRoundGaugesLarge else false
        val nextCenter = if (all) false else !allRoundGaugesLarge && !centerGaugeLarge
        lifecycleScope.launch {
            requireContext().dataStore.updateData { current ->
                current.toBuilder().setCenterGaugeLarge(nextCenter).build()
            }
            requireContext().getSharedPreferences("round_gauge_display", Context.MODE_PRIVATE)
                .edit().putBoolean("all_round_gauges_large", nextAll).apply()
            allRoundGaugesLarge = nextAll
            centerGaugeLarge = nextCenter
            DiagnosticLog.event("GAUGE_SIZE", "source=quick_settings all=$nextAll center=$nextCenter")
            AppStateStore.changed(requireContext())
            applyRoundGaugeScale()
            renderQuickControls()
        }
    }

    private fun openQuickSlider(polling: Boolean) {
        quickOverlay?.let { (it.parent as? ViewGroup)?.removeView(it) }
        quickOverlay = null
        quickSliderMode = if (polling) "poll" else "refresh"
        if (polling) showPollingIntervalSlider() else showRefreshIntervalSlider()
        quickTouch()
    }

    private fun attachHeightAwarePanel(overlay: FrameLayout, panel: LinearLayout,
                                       widthPx: Int, selected: View? = null) {
        val width = widthPx.coerceAtLeast(1)
        val density = resources.displayMetrics.density
        val height = (mLayoutDashboard.height - overlay.paddingTop - overlay.paddingBottom).coerceAtLeast(0)
        fun measureHeight(): Int {
            panel.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            return panel.measuredHeight
        }
        var natural = measureHeight()
        if (height > 0 && natural > height) {
            fun compact(view: View) {
                // Keep typography and minimum action padding intact.
                val floor = if (view.isClickable && view is TextView) (4 * density).toInt() else 0
                fun reduce(value: Int) = if (value <= floor) value else maxOf(floor, value / 2)
                view.setPadding(view.paddingLeft, reduce(view.paddingTop),
                    view.paddingRight, reduce(view.paddingBottom))
                val params = view.layoutParams
                if (params is ViewGroup.MarginLayoutParams) {
                    params.topMargin /= 2
                    params.bottomMargin /= 2
                    view.layoutParams = params
                }
                if (view is ViewGroup) for (i in 0 until view.childCount) compact(view.getChildAt(i))
            }
            compact(panel)
            natural = measureHeight()
        }
        if (height > 0 && natural <= height) {
            overlay.addView(panel, FrameLayout.LayoutParams(width, -2, Gravity.CENTER))
            return
        }
        // The header and BACK/CLOSE/OK remain outside the scrollable region.
        // This is a fallback for unusually small available viewports.
        val body = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL }
        while (panel.childCount > 2) {
            val child = panel.getChildAt(1)
            panel.removeViewAt(1)
            body.addView(child)
        }
        val scroll = android.widget.ScrollView(requireContext()).apply {
            isFillViewport = false
            addView(body)
        }
        if (panel.childCount >= 2)
            panel.addView(scroll, 1, LinearLayout.LayoutParams(-1, 0, 1f))
        overlay.addView(panel, FrameLayout.LayoutParams(width, -1, Gravity.CENTER))
        scroll.post {
            selected?.let { it.requestRectangleOnScreen(android.graphics.Rect(0, 0, it.width, it.height), true) }
        }
    }

    private fun renderQuickControls() {
        if (!isAdded || quickSliderMode.isNotEmpty() || !::binding.isInitialized) return
        val context = requireContext()
        fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
        quickOverlay?.let { (it.parent as? ViewGroup)?.removeView(it) }
        val overlay = FrameLayout(context).apply {
            setBackgroundColor(overlayDimColor)
            setPadding(0, dp(2), 0, dp(2))
            // Gauges can have their own Z elevation; keep the modal above them.
            elevation = dp(100).toFloat()
            isClickable = true
            setOnClickListener { quickBack() }
        }
        val compactApl = quickPage == "apl"
        val panelVerticalPadding = when (quickPage) {
            "main" -> 7
            "apl" -> 8
            else -> 12
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(panelVerticalPadding), dp(18), dp(panelVerticalPadding))
            background = GradientDrawable().apply {
                setColor(Color.rgb(32, 37, 44))
                cornerRadius = dp(12).toFloat()
            }
            isClickable = true
        }
        var selectedView: View? = null
        fun row(label: String, selected: Boolean = false, action: () -> Unit) {
            val view = TextView(context).apply {
                text = label
                textSize = 17f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER_VERTICAL
                val verticalPadding = if (compactApl) 8 else 9
                setPadding(dp(14), dp(verticalPadding), dp(14), dp(verticalPadding))
                background = GradientDrawable().apply {
                    setColor(if (selected) Color.rgb(57, 85, 115) else Color.rgb(40, 46, 54))
                    cornerRadius = dp(5).toFloat()
                }
                isClickable = true
                setOnClickListener { quickTouch(); action() }
            }
            panel.addView(view, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(if (compactApl) 3 else 4) })
            if (selected) selectedView = view
        }
        val heading = when (quickPage) {
            "main" -> "QUICK CONTROLS"
            "reset" -> "RESET RECORDS"
            "dailyReset" -> "RESET MIN/MAX"
            "sizes" -> "GAUGE SIZES"
            "fonts" -> "GAUGE FONTS"
            "fontLevels" -> if (quickFontTarget == "round_font") "ROUND FONT" else "HORIZONTAL FONT"
            "fontOffset" -> "ROUND TICK OFFSET"
            "timing" -> "POLLING & REFRESH"
            "confirm" -> "CONFIRM RESET"
            "update" -> "SOFTWARE UPDATE"
            "battery" -> "BATTERY STATS"
            "apl" -> "APL STATUS"
            "aplStats" -> "RECORDING STATS"
            "aplLive" -> "APL LIVE PIDS"
            "aplFiles" -> "SELECT RECORDING"
            else -> "LIVE DIAGNOSTICS"
        }
        row(heading) { quickTouch() }
        when (quickPage) {
            "main" -> quickMain.forEachIndexed { i, label ->
                row(if (label == "APL") "APL: " + (if (AplStatus.enabled(context)) "ON" else "OFF") else label, i == quickIndex) { quickIndex = i; quickSelect() }
            }
            "update" -> {
                panel.addView(TextView(context).apply {
                    text = "Installed: ${BuildConfig.VERSION_NAME}" +
                        (quickUpdateRelease?.let { "   •   Available: ${it.version}" } ?: "")
                    textSize = 17f
                    setTextColor(Color.rgb(141, 188, 232))
                    setPadding(dp(10), dp(6), dp(10), dp(4))
                })
                panel.addView(TextView(context).apply {
                    text = quickUpdateMessage
                    textSize = 16f
                    setTextColor(Color.WHITE)
                    setPadding(dp(10), dp(5), dp(10), dp(7))
                })
                val action = when {
                    quickUpdateBusy -> "Working…"
                    quickUpdatePendingSession != null -> "Cancel previous & retry"
                    quickUpdateSubmitted -> "Check again"
                    quickUpdateRelease != null -> "Download & Install"
                    else -> "Check for Update"
                }
                row(action, quickIndex == 0) { quickIndex = 0; quickSelect() }
                row(if (quickUpdateBusy) "Cancel / Back" else "BACK", quickIndex == 1) { quickIndex = 1; quickSelect() }
            }
            "apl" -> {
                row("APL: " + (if (AplStatus.enabled(context)) "ON" else "OFF"), quickIndex == 0) { quickIndex = 0; quickSelect() }
                val qualification = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10), dp(2), dp(10), dp(1))
                }
                qualification.addView(TextView(context).apply {
                    text = "Qualified buffer"
                    textSize = 19f
                    setTextColor(Color.rgb(141, 188, 232))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                aplBufferHeading = TextView(context).apply {
                    textSize = 22f
                    qualification.addView(this)
                }
                panel.addView(qualification)
                aplBufferBar = DiagnosticBar(context).also { bar ->
                    panel.addView(bar, LinearLayout.LayoutParams(-1, dp(12)).apply { setMargins(dp(10), 0, dp(10), dp(3)) })
                }
                updateAplBar()
                val stats = TextView(context).apply { textSize = 19f; setTextColor(Color.WHITE); setPadding(dp(10), dp(3), dp(10), dp(3)); setLineSpacing(dp(2).toFloat(), 1f); text = aplStyledSummary() }
                aplLiveText = stats
                panel.addView(stats)
                row("Recording Stats", quickIndex == 1) { quickIndex = 1; quickSelect() }
                row("Live PID Diagnostics", quickIndex == 2) { quickIndex = 2; quickSelect() }
                row("Performance Playback", quickIndex == 3) { quickIndex = 3; quickSelect() }
                row("BACK", quickIndex == 4) { quickIndex = 4; quickSelect() }
            }
            "aplFiles" -> {
                if (aplFileMessage.isNotEmpty()) row(aplFileMessage) { }
                aplFiles.forEachIndexed { i, file -> row(file.label, quickIndex == i) { quickIndex = i; quickSelect() } }
                row("BACK", quickIndex == aplFiles.size) { quickIndex = aplFiles.size; quickSelect() }
            }
            "aplStats" -> {
                AplRecordingStatsStore.refresh(context)
                val stats = TextView(context).apply { textSize = 19f; setTextColor(Color.WHITE); setPadding(dp(10), dp(6), dp(10), dp(6)); setLineSpacing(dp(2).toFloat(), 1f); text = aplStyledSummary() }
                aplLiveText = stats
                panel.addView(stats)
                row("BACK", true) { quickSelect() }
            }
            "aplLive" -> {
                val stats = TextView(context).apply { textSize = 14f; typeface = android.graphics.Typeface.MONOSPACE; setTextColor(Color.WHITE); setPadding(dp(6), dp(4), dp(6), dp(4)); setHorizontallyScrolling(true); text = aplLive() }
                aplLiveText = stats
                panel.addView(android.widget.HorizontalScrollView(context).apply { addView(stats) })
                row("BACK", true) { quickSelect() }
            }
            "reset" -> quickReset.forEachIndexed { i, label ->
                row(label, i == quickIndex) { quickIndex = i; quickSelect() }
            }
            "dailyReset" -> quickDailyReset.forEachIndexed { i, label ->
                row(label, i == quickIndex) { quickIndex = i; quickSelect() }
            }
            "timing" -> quickTiming.forEachIndexed { i, label ->
                row(label, i == quickIndex) { quickIndex = i; quickSelect() }
            }
            "sizes" -> quickSizes.forEachIndexed { i, label ->
                val suffix = when (i) {
                    0 -> if (allRoundGaugesLarge) " - 110%" else " - 100%"
                    1 -> if (centerGaugeLarge) " - 110%" else " - 100%"
                    else -> ""
                }
                row(label + suffix, i == quickIndex) { quickIndex = i; quickSelect() }
            }
            "fonts" -> quickFonts.forEachIndexed { i, label ->
                val suffix = when (i) {
                    0 -> " - " + quickFontLevels[typographyPrefs.getInt("round_font", 1).coerceIn(0, 2)]
                    1 -> " - " + typographyPrefs.getInt("round_tick_offset", 0) + "dp"
                    2 -> " - " + quickFontLevels[typographyPrefs.getInt("horizontal_font", 1).coerceIn(0, 2)]
                    3 -> " - " + quickFontLevels[typographyPrefs.getInt("view_font", 1).coerceIn(0, 2)]
                    else -> ""
                }
                row(label + suffix, i == quickIndex) { quickIndex = i; quickSelect() }
            }
            "fontLevels" -> quickFontLevels.forEachIndexed { i, label ->
                row(label, i == quickIndex) { quickIndex = i; quickSelect() }
            }
            "fontOffset" -> listOf("Decrease (-1dp)", "Increase (+1dp)", "Back").forEachIndexed { i, label ->
                row(label + if (i < 2) " [${typographyPrefs.getInt("round_tick_offset", 0)}dp]" else "", i == quickIndex) { quickIndex = i; quickSelect() }
            }
            "confirm" -> {
                row(if (quickResetSelection == 3) "Clear Trip 3 distance, time, MPG and fuel used?"
                    else "Clear today's " + listOf("MAX", "MIN", "MIN and MAX")[quickResetSelection] + "?") {}
                row("CONFIRM", quickIndex == 0) { quickIndex = 0; quickSelect() }
                row("CANCEL", quickIndex == 1) { quickIndex = 1; quickSelect() }
            }
            "battery" -> {
                val battery = BatteryStats.display(context)
                val headline = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                }
                headline.addView(TextView(context).apply {
                    text = "Discharge Rate"
                    textSize = 22f
                    setTextColor(Color.rgb(232, 61, 61))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                headline.addView(TextView(context).apply {
                    text = battery.rate?.let {
                        String.format(java.util.Locale.US, "%.2f%%/hour", it)
                    } ?: "—"
                    textSize = 27f
                    setTextColor(Color.WHITE)
                })
                panel.addView(headline)
                val rows = listOf(
                    "Battery Level" to (battery.level?.let { "${it}%" } ?: "—"),
                    "Charging" to (if (battery.charging) "Yes" else "No"),
                    "Start / Duration" to (battery.minutes?.let { minutes ->
                        val startTime = battery.startTime?.let { time ->
                            java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).format(java.util.Date(time))
                        } ?: "—"
                        "$startTime · ${minutes / 60}h ${minutes % 60}m"
                    } ?: "—"),
                    "Starting Battery" to (battery.start?.let { "${it}%" } ?: "—"),
                    "Battery Consumed" to (battery.consumed?.let { "${it}%" } ?: "—"),
                    "Est. Time to 20%" to (battery.remainingHours?.let {
                        if (!it.isFinite() || it < 0.0) "—" else {
                            val minutes = kotlin.math.round(it * 60.0).toLong()
                            "${minutes / 1440}d ${minutes % 1440 / 60}h ${minutes % 60}m"
                        }
                    } ?: "—")
                )
                rows.forEach { (label, value) ->
                    val line = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(dp(10), dp(7), dp(10), dp(7))
                        background = GradientDrawable().apply {
                            setColor(Color.rgb(32, 47, 63))
                            cornerRadius = dp(7).toFloat()
                        }
                    }
                    line.addView(TextView(context).apply {
                        text = label
                        textSize = 13f
                        setTextColor(Color.rgb(170, 200, 225))
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    line.addView(TextView(context).apply {
                        text = value
                        textSize = 16f
                        setTextColor(Color.WHITE)
                    })
                    val content = if (label == "Battery Level") LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(0, 0, 0, dp(6))
                        background = line.background
                        line.background = null
                        addView(line)
                        val level = battery.level
                        val color = when {
                            level == null -> Color.GRAY
                            level <= 20 -> Color.rgb(232, 92, 92)
                            level <= 40 -> Color.rgb(255, 204, 80)
                            else -> Color.rgb(84, 216, 121)
                        }
                        addView(DiagnosticBar(context).apply { update(level?.toDouble(), color) },
                            LinearLayout.LayoutParams(-1, dp(8)).apply { setMargins(dp(10), 0, dp(10), 0) })
                    } else line
                    panel.addView(content, LinearLayout.LayoutParams(-1, -2).apply {
                        bottomMargin = dp(3)
                    })
                }
                row("BACK", true) { quickSelect() }
            }
            else -> {
                val sourceHeading = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10), dp(3), dp(10), dp(2))
                }
                diagnosticConnection = TextView(context).apply {
                    textSize = 15f
                    setTextColor(Color.rgb(83, 220, 143))
                    text = "ECU: " + currentConnectionStatus.name
                    sourceHeading.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
                }
                diagnosticSource = TextView(context).apply {
                    textSize = 14f
                    setTextColor(Color.WHITE)
                    gravity = Gravity.END
                    text = "Torque Max PID Interval: —"
                    sourceHeading.addView(this, LinearLayout.LayoutParams(0, -2, 1.25f))
                }
                panel.addView(sourceHeading)
                diagnosticSourceBar = DiagnosticBar(context).also { bar ->
                    panel.addView(bar, LinearLayout.LayoutParams(-1, dp(5)).apply {
                        setMargins(dp(10), 0, dp(10), 0)
                    })
                }
                val scale = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(dp(10), 0, dp(10), dp(2))
                }
                diagnosticSourceScale = (0..2).map { index ->
                    TextView(context).apply {
                        textSize = 12f
                        setTextColor(Color.WHITE)
                        gravity = when (index) { 0 -> Gravity.START; 1 -> Gravity.CENTER; else -> Gravity.END }
                        text = if (index == 0) "0 ms" else "—"
                        scale.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
                    }
                }
                panel.addView(scale)
                diagnosticStream = TextView(context).apply {
                    textSize = 15f
                    setTextColor(Color.WHITE)
                    setPadding(dp(10), dp(5), dp(10), dp(5))
                    background = GradientDrawable().apply {
                        setColor(Color.rgb(32, 47, 63))
                        cornerRadius = dp(7).toFloat()
                        setStroke(dp(1), Color.rgb(57, 85, 115))
                    }
                    panel.addView(this, LinearLayout.LayoutParams(-1, -2).apply {
                        setMargins(dp(3), dp(2), dp(3), dp(3))
                    })
                }
                val labels = listOf("Avg Torque Response", "Read / Fresh PID/s")
                val valueViews = mutableListOf<TextView>()
                labels.chunked(2).forEach { pair ->
                    val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                    pair.forEach { label ->
                        val tile = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(10), dp(8), dp(10), dp(8))
                            background = GradientDrawable().apply {
                                setColor(Color.rgb(32, 47, 63))
                                cornerRadius = dp(7).toFloat()
                            }
                        }
                        tile.addView(TextView(context).apply {
                            text = label
                            textSize = 13f
                            setTextColor(Color.rgb(141, 188, 232))
                        })
                        val value = TextView(context).apply {
                            text = "—"
                            textSize = 22f
                            setTextColor(Color.WHITE)
                        }
                        valueViews.add(value)
                        tile.addView(value)
                        line.addView(tile, LinearLayout.LayoutParams(0, -2, 1f).apply {
                            setMargins(dp(3), dp(3), dp(3), dp(3))
                        })
                    }
                    panel.addView(line)
                }
                fun qualityRow(label: String): DiagnosticBar {
                    val line = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(dp(10), 0, dp(10), 0)
                    }
                    line.addView(TextView(context).apply {
                        text = label
                        textSize = 15f
                        setTextColor(Color.rgb(141, 188, 232))
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    val value = TextView(context).apply {
                        text = "—"
                        textSize = 17f
                        setTextColor(Color.WHITE)
                    }
                    valueViews.add(value)
                    line.addView(value)
                    panel.addView(line)
                    return DiagnosticBar(context).also { bar ->
                        panel.addView(bar, LinearLayout.LayoutParams(-1, dp(5)).apply { setMargins(dp(10), 0, dp(10), dp(1)) })
                    }
                }
                cachedBar = qualityRow("Cached Data")
                expiredBar = qualityRow("Expired Data")
                suspectBar = qualityRow("Suspect Data")
                diagnosticsValueViews = valueViews
                row("BACK", true) { quickSelect() }
                diagnosticsHandler.removeCallbacks(diagnosticsRefresh)
                diagnosticsHandler.post(diagnosticsRefresh)
            }
        }
        val availableHeightAtBuild = mLayoutDashboard.height
        attachHeightAwarePanel(overlay, panel,
            minOf(dp(if (quickPage == "apl" || quickPage == "aplLive" || quickPage == "aplStats" || quickPage == "aplFiles") 700 else 490), overlayWidthPx() - dp(32)),
            selectedView)
        overlay.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            val height = bottom - top
            if (height > 0 && height != availableHeightAtBuild && height != oldBottom - oldTop) {
                overlay.post { if (quickOverlay === overlay) renderQuickControls() }
            }
        }
        mLayoutDashboard.addView(overlay, ConstraintLayout.LayoutParams(-1, -1).apply {
            startToStart = ConstraintLayout.LayoutParams.PARENT_ID
            endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
            topToTop = ConstraintLayout.LayoutParams.PARENT_ID
            bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
        })
        overlay.bringToFront()
        quickOverlay = overlay
        if (quickPage == "diagnostics" || quickPage == "apl" || quickPage == "aplLive" || quickPage == "aplStats") {
            diagnosticsHandler.removeCallbacks(diagnosticsRefresh)
            diagnosticsHandler.post(diagnosticsRefresh)
        }
        quickTouch()
    }

    private fun stopQuickUpdate() {
        quickUpdateJob?.cancel()
        quickUpdateJob = null
        quickHandler.removeCallbacks(quickUpdateRefresh)
        quickUpdateBusy = false
        quickUpdateSubmitted = false
        quickUpdatePendingSession = null
        quickUpdateRelease = null
    }

    // The phone Test Screen does not require live vehicle telemetry. The actual
    // projected dashboard must have stationary evidence, including at commit.
    private fun quickUpdateAllowed(): Boolean =
        isResumed && (previewHost() != null || aplPlaybackStationary())

    private fun openQuickUpdate() {
        stopQuickUpdate()
        quickUpdateMessage = "Checking for update…"
        openQuickControls("update")
        checkQuickUpdate()
    }

    private fun checkQuickUpdate() {
        if (quickUpdateBusy) return
        quickHandler.removeCallbacks(quickUpdateRefresh)
        quickUpdateSubmitted = false
        quickUpdateRelease = null
        quickUpdatePendingSession = null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !quickUpdateAllowed()) {
            quickUpdateMessage = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S)
                "Native update requires Android 12 or later."
            else "Park the vehicle before updating."
            renderQuickControls()
            return
        }
        quickUpdateBusy = true
        quickUpdateMessage = "Checking for update…"
        renderQuickControls()
        quickUpdateJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val release = withContext(Dispatchers.IO) { AppUpdateManager.latestRelease() }
                quickUpdateRelease = release
                quickUpdateMessage = if (release.version == BuildConfig.VERSION_NAME)
                    "Current version is installed. You may reinstall it to test the updater."
                else "Select Download & Install to authorize the signed update. Android may require phone confirmation."
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                quickUpdateMessage = e.message ?: "Update lookup failed"
            } finally {
                if (quickPage == "update" && quickOverlay != null &&
                    coroutineContext[Job]?.isCancelled != true) {
                    quickUpdateBusy = false
                    renderQuickControls()
                }
            }
        }
    }

    private fun selectQuickUpdate() {
        if (quickUpdateBusy) return
        val release = quickUpdateRelease
        if (release == null || quickUpdateSubmitted) { checkQuickUpdate(); return }
        if (!quickUpdateAllowed()) {
            quickUpdateMessage = "Park the vehicle before updating."
            renderQuickControls()
            return
        }
        val cancelSession = quickUpdatePendingSession
        quickUpdatePendingSession = null
        quickUpdateBusy = true
        quickUpdateMessage = "Downloading and verifying signed APK…"
        renderQuickControls()
        val app = requireContext().applicationContext
        quickUpdateJob = viewLifecycleOwner.lifecycleScope.launch {
            val owner = coroutineContext[Job]
            try {
                withContext(Dispatchers.IO) {
                    // Download and stage only after explicit authorization.
                    val apk = AppUpdateManager.downloadRelease(app, release)
                    try {
                        fun stillAuthorized(): Boolean =
                            kotlinx.coroutines.runBlocking(Dispatchers.Main.immediate) {
                                owner?.isActive == true && quickPage == "update" &&
                                    quickOverlay != null && quickUpdateAllowed()
                            }
                        check(stillAuthorized()) { "Update cancelled: park vehicle and retry" }
                        if (cancelSession != null) AppUpdateManager.cancelPendingUpdate(app, cancelSession)
                        AppUpdateManager.installDownloaded(app, android.net.Uri.fromFile(apk), ::stillAuthorized)
                    } finally {
                        apk.delete()
                    }
                }
                quickUpdateSubmitted = true
                quickUpdateMessage = AppUpdateManager.status(app)
                quickHandler.postDelayed(quickUpdateRefresh, 1000L)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: AppUpdateManager.PendingUpdateException) {
                quickUpdatePendingSession = e.sessionId
                quickUpdateMessage = "Previous update pending. Cancel that installation and retry, or go back to keep it."
            } catch (e: Exception) {
                quickUpdateMessage = e.message ?: "Native update failed"
            } finally {
                if (quickPage == "update" && quickOverlay != null &&
                    coroutineContext[Job]?.isCancelled != true) {
                    quickUpdateBusy = false
                    renderQuickControls()
                }
            }
        }
    }

    /** Parked playback uses passive existing observations, never a new PID request. */
    private fun aplPlaybackStationary(): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        val gpsStationary = SharedRoadGps.rollingStationary()
        if (gpsStationary == false) return false
        val speed = PidSampleCache.generation()?.let { PidSampleCache.coreSnapshot(it).latest[CorePidInventory.OBD_SPEED] }
        if (speed != null && speed.quality != PidValidator.Quality.SUSPECT &&
            speed.value?.isFinite() == true && (speed.ageMs(now) ?: Long.MAX_VALUE) in 0L..speed.freshnessLimitMs) {
            return speed.value == 0.0
        }
        return gpsStationary ?: (EngineState.state() == EngineState.State.OFF)
    }

    private fun loadAplFiles() {
        aplFileJob?.cancel()
        aplFiles = emptyList()
        aplFileMessage = "Loading recordings…"
        openQuickControls("aplFiles")
        val app = requireContext().applicationContext
        aplFileJob = viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    PublicDocuments.listPerformanceRecordings(app).sortedByDescending { it.name }.map { file ->
                        val stamp = file.name.removePrefix("APL-")
                        val date = runCatching {
                            java.time.LocalDateTime.parse(stamp.take(19), java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", java.util.Locale.US))
                                .format(java.time.format.DateTimeFormatter.ofPattern("MMM d, yyyy  HH:mm:ss", java.util.Locale.US))
                        }.getOrDefault(file.name)
                        val summary = runCatching {
                            app.contentResolver.openInputStream(file.uri)?.reader(Charsets.UTF_8)?.let(AplRecordingCsv::summarize)
                        }.getOrNull()
                        PlaybackFile(file, date + (summary?.let {
                            String.format(java.util.Locale.US, "   %.1f s · %d samples", it.durationMs/1000.0, it.samples)
                        } ?: "   (metadata unavailable)"))
                    }
                }
            }
            if (!isResumed || quickPage != "aplFiles" || quickOverlay == null) return@launch
            aplFiles = result.getOrDefault(emptyList())
            aplFileMessage = if (result.isFailure) "Performance folder unavailable" else if (aplFiles.isEmpty()) "No saved recordings" else ""
            quickIndex = 0
            aplFileJob = null
            renderQuickControls()
        }
    }

    private fun openAplRecording(file: PlaybackFile) {
        if (aplFileJob?.isActive == true) return
        if (!aplPlaybackStationary()) {
            aplFileMessage = "Playback available only while stationary"
            renderQuickControls()
            return
        }
        aplFileMessage = "Loading recording…"
        renderQuickControls()
        val app = requireContext().applicationContext
        aplFileJob = viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    app.contentResolver.openInputStream(file.file.uri)?.reader(Charsets.UTF_8)
                        ?.let(AplPlayback::parse) ?: error("Recording unavailable")
                }
            }
            aplFileJob = null
            if (!isResumed || quickPage != "aplFiles" || quickOverlay == null) return@launch
            val run = result.getOrNull()
            if (run == null || !aplPlaybackStationary()) {
                aplFileMessage = if (run == null) "Unable to read this recording" else "Playback available only while stationary"
                renderQuickControls()
                return@launch
            }
            aplFileMessage = ""
            closeQuickControls()
            val playback = AplPlaybackView(requireContext(), run, file.label.substringBefore("   "),
                ::aplPlaybackStationary) { dismissAplPlayback(true) }
            aplPlayback = playback
            playback.elevation = 1000f
            mLayoutDashboard.addView(playback, ConstraintLayout.LayoutParams(-1,-1).apply {
                startToStart = ConstraintLayout.LayoutParams.PARENT_ID
                endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
                topToTop = ConstraintLayout.LayoutParams.PARENT_ID
                bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
            })
            playback.bringToFront()
        }
    }

    private fun dismissAplPlayback(returnToList: Boolean) {
        val view = aplPlayback ?: return
        aplPlayback = null
        (view.parent as? ViewGroup)?.removeView(view)
        if (returnToList && isResumed && aplPlaybackStationary()) openQuickControls("aplFiles")
    }

    private fun handleRotaryStep(direction: Int) {
        aplPlayback?.let { it.rotate(direction); return }
        if (quickOverlay != null || quickSliderMode.isNotEmpty()) quickRotate(direction)
        else setScreen(direction)
    }

    fun configureRotaryInput() {
        rootView.setOnGenericMotionListener { _, ev ->
            if (ev.action == MotionEvent.ACTION_SCROLL &&
                (ev.isFromSource(InputDeviceCompat.SOURCE_MOUSE) ||
                    ev.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER))
            ) {
                val delta = ev.getAxisValue(MotionEvent.AXIS_VSCROLL)
                if (delta != 0f) handleRotaryStep(if (delta < 0) 1 else -1)
                true
            } else {
                false
            }
        }
    }

    fun setupTypeface(selectedFont: String) {
        Timber.d("font: $selectedFont")
        val font = when (selectedFont) {
            "segments" -> R.font.digital
            "seat" -> R.font.seat_metastyle_monodigit_regular
            "audi" -> R.font.auditypedisplayhigh
            "vw" -> R.font.vwtextcarui_regular
            "vw2", "cadillac_escalade" -> R.font.vwthesis_mib_regular
            "frutiger" -> R.font.frutiger
            "vw3" -> R.font.vw_digit_reg
            "skoda" -> R.font.skoda
            "larabie" -> R.font.larabie
            "ford" -> R.font.unitedsans
            "ev" -> R.font.ev
            else -> R.font.digital
        }
        settingsViewModel.setFont(font)
    }


}
