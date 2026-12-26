package com.aatorque.stats

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Matrix
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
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
import com.aatorque.prefs.QueenInstaller
import com.aatorque.prefs.dataStore
import com.aatorque.stats.databinding.FragmentDashboardBinding
import com.aatorque.utils.CountDownLatch
import com.google.android.apps.auto.sdk.StatusBarController
import kotlinx.coroutines.flow.collect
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


open class DashboardFragment : CarFragment() {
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
    private var tankSummaryOk: View? = null
    private var tankSummaryToggle: View? = null
    private val tankSummaryHandler = Handler(Looper.getMainLooper())
    private val aplIndicatorHandler = Handler(Looper.getMainLooper())
    private var deltaRoundSlots = emptyList<Boolean>()
    private var deltaViewSlots = emptyList<Boolean>()
    private var deltaBar = false

    private fun limitDeltaVisible(): Boolean {
        val rounds = listOf(binding.gaugeLeft, binding.gaugeCenter, binding.gaugeRight)
        val views = listOf(binding.display1, binding.display2, binding.display3, binding.display4)
        return (binding.chartFrag.isShown && deltaRoundSlots.any { it }) ||
            rounds.indices.any { deltaRoundSlots.getOrNull(it) == true && rounds[it].isShown } ||
            views.indices.any { deltaViewSlots.getOrNull(it) == true && views[it].isShown } ||
            (deltaBar && binding.loadBar.isShown)
    }

    private fun isDelta(display: Display) = !display.disabled && VirtualPid.isSpeedLimitDelta(display.pid)

    private val overspeedDisplayPolicy = OverspeedDisplayPolicy()
    private val aplIndicatorCheck = object : Runnable {
        override fun run() {
            if (!isAdded || !isResumed || !::binding.isInitialized) return
            torqueRefresher.reconcileStartupConnection(torqueService)
            renderHeaderStatus()
            val settings = OverspeedSettings.read(requireContext())
            val sign = SpeedLimitController.signState(settings.assumedLimitEnabled)
            val limit = sign.reading
            binding.postedSpeedSign.visibility = if (settings.displayLimit) View.VISIBLE else View.GONE
            val deltaVisible = limitDeltaVisible()
            val currentMph = overspeedDisplayPolicy.currentMph(
                sign.effectiveLimitMph, sign.currentMph, settings.amount,
                if (settings.displayLimit) settings.displayMode else OverspeedDisplayMode.OFF, deltaVisible,
                session = sign.session
            )
            val animateOverspeed = settings.displayLimit && OverspeedPolicy.valid(sign.effectiveLimitMph, sign.currentMph) &&
                settings.displayMode != OverspeedDisplayMode.OFF &&
                (settings.displayMode != OverspeedDisplayMode.WITHOUT_DELTA || !deltaVisible)
            binding.postedSpeedSign.setLimit(sign.effectiveLimitMph, sign.dataUnavailable, limit?.source == SpeedLimitController.Source.OSM,
                limit?.disagreement == true, currentMph, animateTransition = animateOverspeed,
                assumedLimit = sign.assumedLimitMph != null, sourcesAgree = limit?.sourcesAgree == true)
            val now = android.os.SystemClock.elapsedRealtime()
            val started = limit?.pulseStartedMs ?: -1L
            binding.postedSpeedSign.alpha = if (started >= 0L && now - started in 0L until 15000L)
                HeaderStatus.pulseAlpha(now - started) else 1f
            aplIndicatorHandler.postDelayed(this, 200L)
        }
    }
    private var statusIconManager: StatusIconManager? = null
    private val previewIndicatorAttention = HeaderIndicatorAttention()
    private val headerConnection = HeaderConnectionSession()
    private var lastHeaderConnectionDiagnostic: String? = null
    private fun renderHeaderStatus() {
        val now = android.os.SystemClock.elapsedRealtime()
        val clock = binding.dashboardClock
        val badge = when {
            NativeFeed.fresh(now) != null -> 0xff49dc90.toInt()
            NativeFeed.active -> 0xff8acfff.toInt()
            ObdTrial.nativeDefault(clock.context) -> 0xffffb340.toInt()
            else -> 0
        }
        if ((clock.compoundDrawablesRelative[0]?.level ?: 0) != (badge and 0xffff)) {
            val dot = if (badge == 0) null else android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(badge)
                val size = (9 * clock.resources.displayMetrics.density).toInt()
                setSize(size,size)
                level = badge and 0xffff
            }
            clock.compoundDrawablePadding = (5 * clock.resources.displayMetrics.density).toInt()
            clock.setCompoundDrawablesRelativeWithIntrinsicBounds(dot,null,null,null)
        }
        val engine = EngineState.state(now)
        val accConfirmed = EngineState.accConfirmed()
        val stopped = EngineState.stoppedForDisplay() || accConfirmed
        val connected = currentConnectionStatus == ConnectStatus.CONNECTED
        val eligibility = headerConnection.evaluate(now, connected, engine, stopped,
            EngineState.connectionAgeMs(now),
            currentConnectionStatus == ConnectStatus.CONNECTING_TORQUE && torqueStartupTimedOut,
            communicationFaultActive && (previewHost() != null || !RecoveryLinkStatus.indicator.streamHealthy))
        val intentionalRestart = QueenUpdateShutdown.isPreparing() || QueenPostInstallRestart.suppressesConnectionFault(now)
        val broken = eligibility.rawFault && !intentionalRestart
        val link = if (intentionalRestart) RecoveryLinkState.State.NONE else if (previewHost() != null) {
            if (broken && !stopped) RecoveryLinkState.State.AMBER else RecoveryLinkState.State.NONE
        } else RecoveryLinkStatus.indicator.visible(broken && !stopped,
            stopped)
        val headerEngine = eligibility.engine
        if (previewHost() == null) {
            val diagnostic = "engineIcon=${if (headerEngine == EngineState.State.OFF && accConfirmed) "ACC" else headerEngine} link=$link rawFault=$broken"
            if (diagnostic != lastHeaderConnectionDiagnostic) {
                DiagnosticLog.event("HEADER_CONNECTION_INDICATORS", "$diagnostic engine=$engine connection=$currentConnectionStatus")
                lastHeaderConnectionDiagnostic = diagnostic
            }
        }
        val previewBattery = previewHost()?.startupBatterySession
        val connectingEcu = currentConnectionStatus == ConnectStatus.CONNECTING_ECU
        val batteryWaiting = if (previewBattery != null) previewBattery.waiting(connectingEcu, now, connected)
            else AutoLaunchDisplayHistory.isForeground() && HeaderStatus.batteryWaiting(connectingEcu, now, connected)
        val roadStatus = RoadDataStatus.indicator(now)
        val attention = if (previewHost() != null) previewIndicatorAttention else HeaderStatus.indicatorAttention
        val aplHeader = AplStatus.headerState()
        val state = aplHeader?.state ?: AplRecorder.State.WAITING
        val unread = previewHost() == null && AplStatus.hasUnreadRecording(requireContext())
        val aplVisible = attention.apl.visible(HeaderStatus.aplEligible(headerEngine) &&
            AplStatus.enabled(requireContext()), state, aplHeader?.changedAt ?: 0L, unread, now)
        val icons = HeaderStatus.visibleIcons(link != RecoveryLinkState.State.NONE,
            headerEngine, aplVisible,
            batteryWaiting, roadStatus != RoadDataStatus.Indicator.NONE, StartupReleaseMonitor.visible())

        val candidates = mutableListOf<StatusIconManager.Item>()
        for (icon in icons) {
            val pulse = when (icon) {
                HeaderStatus.Icon.ENGINE_UNKNOWN, HeaderStatus.Icon.BATTERY -> true
                HeaderStatus.Icon.APL -> HeaderStatus.aplSavePulse(state, unread)
                HeaderStatus.Icon.ROAD_DATABASE -> roadStatus == RoadDataStatus.Indicator.ACTIVE
                HeaderStatus.Icon.UPDATE -> StartupReleaseMonitor.pulsing(now)
                else -> false
            }
            val drawable = when (icon) {
                HeaderStatus.Icon.BROKEN_LINK -> R.drawable.broken_link
                HeaderStatus.Icon.ENGINE_OFF, HeaderStatus.Icon.ENGINE_UNKNOWN -> R.drawable.engine_status
                HeaderStatus.Icon.BATTERY -> R.drawable.battery_status
                HeaderStatus.Icon.APL -> R.drawable.apl_indicator
                HeaderStatus.Icon.ROAD_DATABASE -> R.drawable.road_database_status
                HeaderStatus.Icon.UPDATE -> R.drawable.baseline_file_download_24
                HeaderStatus.Icon.NONE -> continue
            }
            val color = when (icon) {
                HeaderStatus.Icon.BROKEN_LINK -> when (link) {
                    RecoveryLinkState.State.GREEN -> Color.rgb(0, 200, 83)
                    RecoveryLinkState.State.RED -> Color.rgb(255, 69, 69)
                    else -> Color.rgb(255, 191, 71)
                }
                HeaderStatus.Icon.ENGINE_OFF -> if (accConfirmed) Color.GREEN else Color.rgb(255, 191, 71)
                HeaderStatus.Icon.UPDATE -> Color.rgb(141, 188, 232)
                HeaderStatus.Icon.BATTERY -> when (HeaderStatus.discharge(BatteryStats.qualifiedDischargeRate(requireContext()))) {
                    HeaderStatus.Discharge.ON_TARGET -> Color.GREEN
                    HeaderStatus.Discharge.OVER_TARGET -> Color.RED
                    HeaderStatus.Discharge.UNKNOWN -> Color.GRAY
                }
                HeaderStatus.Icon.APL -> if (pulse) Color.GREEN else when (state) {
                    AplRecorder.State.WAITING -> Color.GRAY
                    AplRecorder.State.INITIALIZING -> Color.YELLOW
                    AplRecorder.State.ARMED -> Color.rgb(141, 188, 232)
                    AplRecorder.State.RECORDING -> Color.RED
                    AplRecorder.State.SAVED -> Color.rgb(141, 188, 232)
                }
                HeaderStatus.Icon.ROAD_DATABASE -> when (roadStatus) {
                    RoadDataStatus.Indicator.ACTIVE -> Color.rgb(141, 188, 232)
                    RoadDataStatus.Indicator.SUCCESS -> Color.GREEN
                    RoadDataStatus.Indicator.FAILURE -> Color.RED
                    RoadDataStatus.Indicator.NONE -> Color.GRAY
                }
                else -> null
            }
            val description = if (icon == HeaderStatus.Icon.BROKEN_LINK) when (link) {
                RecoveryLinkState.State.GREEN -> "PID recovery successful"
                RecoveryLinkState.State.RED -> "PID recovery unsuccessful"
                else -> "Torque communication fault or recovery in progress"
            } else if (icon == HeaderStatus.Icon.UPDATE) StartupReleaseMonitor.description() else icon.name
            candidates.add(StatusIconManager.Item(icon.name, drawable, color,
                if (pulse) HeaderStatus.pulseAlpha(now) else 1f, description))
        }
        val snapshot = PidDataManager.process.health.latest()
        val healthAllowed = connected && !broken && !stopped && !intentionalRestart && engine == EngineState.State.RUNNING
        fun health(key: String, drawable: Int, notice: PidRecoveryNotice,
                   confirmedMode: PidHealthMode, changedAt: Long, healthy: Boolean) {
            val mode = notice.displayMode(healthAllowed, confirmedMode, changedAt, healthy, now)
            if (mode == PidHealthMode.HIDDEN) return
            val color = when (mode) {
                PidHealthMode.BLUE -> Color.rgb(141, 188, 232)
                PidHealthMode.YELLOW -> Color.rgb(255, 211, 78)
                PidHealthMode.RED -> Color.rgb(255, 69, 69)
                else -> Color.TRANSPARENT
            }
            val description = if (confirmedMode == PidHealthMode.HIDDEN) "$key: healthy" else "$key: " + mode.name
            candidates.add(StatusIconManager.Item(key, drawable, color,
                if (mode != PidHealthMode.BLUE && now - changedAt in 0L until 15_000L)
                    HeaderStatus.pulseAlpha(now - changedAt) else 1f, description))
        }
        // Scheduler cadence (particularly on a foreground/background handoff)
        // is diagnostic only, not evidence of missing ECU/PID delivery.
        health("Gauge PID delivery", R.drawable.pid_delivery_status, attention.delivery,
            snapshot.mode, snapshot.changedAt,
            snapshot.recovered)
        binding.connectionIndicatorSeparator.visibility = View.GONE
        val manager = statusIconManager ?: StatusIconManager(binding.connectionIndicatorSlot,
            listOf(binding.statusIndicator, binding.statusIndicatorSecond, binding.statusIndicatorThird)).also {
            statusIconManager = it
        }
        manager.update(candidates)
        if (isResumed) {
            if (manager.isVisible(HeaderStatus.Icon.UPDATE.name)) StartupReleaseMonitor.displayed(now)
            if (manager.isVisible(HeaderStatus.Icon.APL.name)) attention.apl.displayed(now)
            if (manager.isVisible("Gauge PID delivery")) attention.delivery.displayed(now)
        }
        if (manager.isDisplayed(HeaderStatus.Icon.BATTERY.name)) {
            if (previewBattery != null) previewBattery.displayed(now) else HeaderStatus.batteryDisplayed(now)
        }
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
            background = QuickControlsTheme.surface(ctx, QuickControlsTheme.PANEL, 12)
        }
        fun row(label: String, value: String, large: Boolean = false) {
            val line = LinearLayout(ctx).apply {
                orientation = if (large) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                gravity = if (large) Gravity.CENTER else Gravity.CENTER_VERTICAL
                if (!large) background = QuickControlsTheme.surface(ctx, QuickControlsTheme.DATA, 7)
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            line.addView(TextView(ctx).apply {
                text = label
                textSize = if (large) 22f else 16f
                setTextColor(QuickControlsTheme.ICE)
                if (large) gravity = Gravity.CENTER
            }, if (large) LinearLayout.LayoutParams(-1, -2) else LinearLayout.LayoutParams(0, -2, 1f))
            line.addView(TextView(ctx).apply {
                text = value
                textSize = if (large) 30f else 17f
                if (large) { gravity = Gravity.CENTER; setTypeface(typeface, android.graphics.Typeface.BOLD) }
                setTextColor(Color.WHITE)
            })
            panel.addView(line, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(3) })
        }
        val hours = summary.seconds / 3600
        val minutes = (summary.seconds % 3600) / 60
        panel.addView(QuickControlsTheme.heading(ctx,
            if (remote != null) "REMOTE START COMPLETED" else if (preview) "FUEL SUMMARY PREVIEW" else "LAST TANK"),
            LinearLayout.LayoutParams(-1, -2))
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
            panel.addView(QuickControlRow(ctx, "Remote Start Popup",
                toggle = AppStateStore.remoteStartPopupEnabled(ctx)).apply {
                isFocusable = true
                isFocusableInTouchMode = true
                setOnFocusChangeListener { _, focused ->
                    background = QuickControlsTheme.surface(ctx,
                        if (focused) QuickControlsTheme.SELECTED else QuickControlsTheme.ROW)
                }
                setOnClickListener {
                    val enabled = !AppStateStore.remoteStartPopupEnabled(ctx)
                    AppStateStore.setRemoteStartPopupEnabled(ctx, enabled)
                    setToggleState(enabled)
                }
                tankSummaryToggle = this
            })
        }
        }
        val ok = TextView(ctx).apply {
            text = "OK"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(15), dp(12), dp(15), dp(12))
            background = QuickControlsTheme.surface(ctx, QuickControlsTheme.SELECTED, 6)
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
            setOnClickListener {
                if (remote != null) fuelTracker.acknowledgeRemote(remote.id)
                else if (!preview) fuelTracker.acknowledge(summary.id)
                (overlay.parent as? ViewGroup)?.removeView(overlay)
                tankSummaryOverlay = null
                tankSummaryOk = null
                tankSummaryToggle = null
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
        tankSummaryOk = ok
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
    private var aplFileRequest = 0L
    private var aplLoadingFile: String? = null
    private var queenRelease: QueenInstaller.ReleaseState.Available? = null
    private var queenMessage = ""
    private var queenBusy = false
    private var queenDownloading = false
    private var queenCancellable = false
    private var queenCheckedAt = -1L
    private var queenCheckFailed = false
    private var queenJob: Job? = null
    private var queenObserver: Job? = null
    private var observedQueenStatus: QueenInstaller.QuickStatus? = null

    private fun cancelAplFileRequest() {
        aplFileRequest++
        aplFileJob?.cancel()
        aplFileJob = null
        aplLoadingFile = null
    }
    private data class PlaybackFile(val file: PublicDocuments.PerformanceRecording, val label: String)
    private var quickIndex = 0
    private val quickHandler = Handler(Looper.getMainLooper())
    private val quickTimeout = Runnable {
        if (quickPage != "obd" && quickPage != "diagnostics" && quickPage != "battery" && quickPage != "apl" && quickPage != "aplLive" && quickPage != "aplStats" && quickPage != "aplFiles" && quickPage != "queen") closeQuickControls()
    }
    private val quickMain = QuickMenuNavigation.MainItem.values().toList()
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
    private var aplLiveText: TextView? = null
    private var aplSummaryValues = emptyList<Pair<TextView, TextView>>()
    private var aplBufferBar: DiagnosticBar? = null
    private var aplBufferHeading: TextView? = null
    private val diagnosticRuntimeOwner = Any()
    private var liveDiagnosticsPanel: LiveDiagnosticsPanel? = null
    private var adapterErrors: Int? = null
    private val torqueReadSpeed = TorqueReadSpeedMonitor()
    private var torqueReadSpeedJob: Job? = null
    private var torqueReadSpeedApi: org.prowl.torque.remote.ITorqueService? = null
    private fun resetTorqueReadSpeed() {
        torqueReadSpeedJob?.cancel()
        torqueReadSpeedJob = null
        torqueReadSpeedApi = null
        torqueReadSpeed.clear()
        adapterErrors = null
    }
    private fun sampleTorqueReadSpeed(connected: Boolean) {
        val api = if (connected) torqueService.torqueService else null
        if (api !== torqueReadSpeedApi) {
            resetTorqueReadSpeed()
            torqueReadSpeedApi = api
        }
        if (api == null || torqueReadSpeedJob?.isActive == true) return
        torqueReadSpeedJob = lifecycleScope.launch {
            val (speed, errors) = withContext(Dispatchers.IO) {
                if (!TorqueRecoveryGate.enter()) return@withContext Pair(null, null)
                try {
                val rate = runCatching { if (api.isConnectedToECU) TorquePidSource.adapterReadRate(api) else null }.getOrNull()
                val count = runCatching { TorquePidSource.adapterErrorCount(api).takeIf { it >= 0 } }.getOrNull()
                rate to count
                } finally { TorqueRecoveryGate.leave() }
            }
            if ((quickPage == "gm" || quickPage == "diagnostics") && quickOverlay != null && api === torqueReadSpeedApi) {
                torqueReadSpeed.record(android.os.SystemClock.elapsedRealtime(), speed)

                adapterErrors = errors
            }
        }
    }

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
        return AplStatus.recorderStats()?.qualifiedRows?.let { AplRecordingTiming.qualifiedPercent(it) }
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
    private fun aplSummaryRows(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val recordingStats = quickPage == "aplStats"
        val lines = (if (recordingStats) aplRecordingSummary() else aplSummary()).lines()
        aplSummaryValues = lines.map {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val vertical = QuickControlsTheme.dp(context, if (recordingStats) 3 else 1)
                setPadding(QuickControlsTheme.dp(context, 10), vertical,
                    QuickControlsTheme.dp(context, 10), vertical)
                if (recordingStats) background = QuickControlsTheme.surface(context, QuickControlsTheme.DATA)
            }
            val label = TextView(context).apply {
                textSize = 17f
                setTextColor(QuickControlsTheme.ICE)
            }
            val value = TextView(context).apply {
                textSize = 17f
                setTextColor(Color.WHITE)
                gravity = Gravity.END
            }
            row.addView(label, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(value, LinearLayout.LayoutParams(0, -2, 1f))
            addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = QuickControlsTheme.dp(context, 2)
            })
            label to value
        }
        refreshAplSummaryRows(lines)
    }

    private fun refreshAplSummaryRows(lines: List<String> =
        (if (quickPage == "aplStats") aplRecordingSummary() else aplSummary()).lines()) {
        aplSummaryValues.zip(lines).forEach { (views, line) ->
            views.first.text = line.substringBefore(':')
            val value = line.substringAfter(':', "").trimStart()
            views.second.text = value
            views.second.setTextColor(if (views.first.text == "Status") when (value) {
                "ARMED" -> QuickControlsTheme.YELLOW
                "RECORDING" -> QuickControlsTheme.GREEN
                "STANDBY" -> QuickControlsTheme.ICE
                "OFF" -> QuickControlsTheme.MUTED
                else -> Color.WHITE
            } else Color.WHITE)
        }
    }

    private fun styledAplLive(): CharSequence {
        val text = aplLive()
        return android.text.SpannableString(text).apply {
            setSpan(android.text.style.ForegroundColorSpan(QuickControlsTheme.ICE), 0,
                text.indexOf('\n').takeIf { it >= 0 } ?: text.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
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
        return String.format(java.util.Locale.US, "%-14s %10s %-19s %8s", "PID", "VALUE", "QUALITY", "AGE") + "\n" + AplPidInventory.requirements.joinToString("\n") { pid ->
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
            String.format(java.util.Locale.US, "%-14s %10s %-19s %8s", pid.key, value, quality, age?.let { "${it}ms" } ?: "—")
        }
    }
    private var obdProgress: TextView? = null
    private var obdActiveAtRender = false
    private fun obdProgressText() = listOf(ObdTrial.progress(),ObdTrial.comparison(),ObdTrial.metrics)
        .joinToString("\n")

    private val diagnosticsRefresh = object : Runnable {
        override fun run() {
            if (quickOverlay == null || !isAdded) return
            if (quickPage == "obd") {
                if (obdActiveAtRender != (ObdTrial.busy || ObdTrial.reserved)) {
                    quickIndex = 0
                    renderQuickControls()
                } else {
                    obdProgress?.text = obdProgressText()
                    diagnosticsHandler.postDelayed(this,500L)
                }
                return
            }
            if (quickPage == "apl" || quickPage == "aplLive" || quickPage == "aplStats") {
                if (quickPage == "aplLive") aplLiveText?.text = styledAplLive() else refreshAplSummaryRows()
                if (quickPage == "apl") updateAplBar()
                diagnosticsHandler.postDelayed(this, 1000L)
                return
            }
            if (quickPage != "gm" && quickPage != "diagnostics") return
            if (isResumed && previewHost() == null) RecoveryLinkStatus.indicator.acknowledge()
            val now = android.os.SystemClock.elapsedRealtime()
            val connected = currentConnectionStatus == ConnectStatus.CONNECTED &&
                (!EngineState.connectionKnown() || EngineState.state(now) != EngineState.State.DISCONNECTED)
            sampleTorqueReadSpeed(connected)
            val source = torqueReadSpeed.intervalMs(now)
            val peak = source?.takeIf { it > 0.0 }?.let { 1000.0 / it }
            val health = if (connected) PidDataManager.process.health.latest() else PidHealthMonitor.Snapshot()
            val transport = if (connected) torqueRefresher.combinedRequestDiagnostics(now) else null
            val reads = transport?.rate
            val roads = SpeedLimitController.roadSourceSnapshot()
            if (isResumed && previewHost() == null) DiagnosticEngineRuntime.open(diagnosticRuntimeOwner)
            else DiagnosticEngineRuntime.close(diagnosticRuntimeOwner)
            val runtime = if (connected)
                DiagnosticEngineRuntime.display(diagnosticRuntimeOwner, EngineState.connectionStartedAt(), now) else ""
            liveDiagnosticsPanel?.update(LiveDiagnosticsPanel.Data(
                ecu = if (connected) "ECU Connected" else when (currentConnectionStatus) {
                    ConnectStatus.CONNECTING_TORQUE -> "Torque Connecting"
                    ConnectStatus.CONNECTING_ECU -> "ECU Connecting"
                    ConnectStatus.SETUP_GAUGE -> "ECU Waiting"
                    else -> "ECU Disconnected"
                },
                connected = connected, runtime = runtime, errors = adapterErrors,
                investigation = quickPage == "gm", ignition = IgnitionDiagnostics.latest.takeIf { connected && it.epoch == EngineState.connectionStartedAt() &&
                    now - it.at in 0L..2000L } ?: IgnitionDiagnostics.Reading(),
                rpm = if (connected) EngineState.diagnosticRpm(now) else null,
                engine = if (!connected) "—" else when (EngineState.state(now)) {
                    EngineState.State.RUNNING -> "Running"
                    EngineState.State.OFF -> if (EngineState.accConfirmed()) "ACC" else "Off"
                    else -> "Unknown"
                },
                remote = if (!connected) "—" else if (IgnitionDiagnostics.appliedEpoch > 0L &&
                    IgnitionDiagnostics.appliedEpoch == EngineState.connectionStartedAt()) "Detected" else "Unknown",
                health = health, reads = reads, ipcMs = transport?.responseMs, pollingMs = TorqueRefresher.SAMPLE_INTERVAL,
                torquePeak = peak, roads = roads, polling = if (connected)
                    PidDataManager.process.pollingEffectiveness.latest() else PollingEffectivenessMonitor.Snapshot()))
            diagnosticsHandler.postDelayed(this, 1_000L)
        }
    }
    private var quickSlider: QuickControlSlider? = null
    private var quickSliderOverlay: View? = null
    private var allRoundGaugesLarge = false
    private var centerGaugeLarge = false
    private val logoLongPressHandler = Handler(Looper.getMainLooper())
    private var dashboardTitle: String = ""
    private var currentConnectionStatus = ConnectStatus.CONNECTING_TORQUE
    private var loggedDashboardIndex: Int? = null
    private var communicationFaultActive = false
    private var torqueStartupTimedOut = false
    private val connectionLogStartMs = android.os.SystemClock.elapsedRealtime()
    private val torqueStartupHandler = Handler(Looper.getMainLooper())
    private val torqueStartupTimeout = object : Runnable {
        override fun run() {
            // A preview can be inflated and destroyed without ever reaching onResume.
            // Never update a detached or non-resumed dashboard from a delayed callback.
            if (isAdded && isResumed && view != null && ::binding.isInitialized &&
                currentConnectionStatus == ConnectStatus.CONNECTING_TORQUE) {
                if (QueenPostInstallRestart.suppressesConnectionFault(android.os.SystemClock.elapsedRealtime())) {
                    torqueStartupHandler.postDelayed(this, 1_000L)
                    return
                }
                torqueStartupTimedOut = true
                DiagnosticLog.event("TORQUE_CONNECT_TIMEOUT", "elapsedMs=${android.os.SystemClock.elapsedRealtime() - connectionLogStartMs} timeoutMs=5000")
                updateConnectionIndicators()
            }
        }
    }

    private fun updateConnectionIndicators() {
        val attachedContext = context ?: return
        if (!isAdded || view == null || !::binding.isInitialized) return
        binding.lowBattery = BatteryStats.warning(attachedContext)
        binding.connectingEcu = currentConnectionStatus == ConnectStatus.CONNECTING_ECU
        binding.brokenLink = !QueenUpdateShutdown.isPreparing() &&
            !QueenPostInstallRestart.suppressesConnectionFault(android.os.SystemClock.elapsedRealtime()) &&
            ((currentConnectionStatus == ConnectStatus.CONNECTING_TORQUE && torqueStartupTimedOut) ||
            (currentConnectionStatus == ConnectStatus.CONNECTED && communicationFaultActive))
    }
    private var mStarted = false
    lateinit var binding: FragmentDashboardBinding
    lateinit var torqueChart: TorqueChart
    private lateinit var loadBar: TorqueLoadBar

    lateinit var settingsViewModel: SettingsViewModel

    val viewReady = CountDownLatch(1)
    private var lastBackground: Int = 0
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
        ObdTrial.restoreSource(context)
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
                deltaRoundSlots = screens.gaugesList.map(::isDelta)
                deltaViewSlots = screens.displaysList.map(::isDelta)
                deltaBar = isDelta(screens.horizontalGauge)
                val showChartChanged = binding.showChart != it.showChart
                dashboardTitle = screens.title
                binding.title = screens.title
            binding.showBtns = false
            settingsViewModel.chartVisible.value = it.showChart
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
        statusIconManager = null
        previewIndicatorAttention.reset()
        headerConnection.reset()
        lastHeaderConnectionDiagnostic = null
        binding.connectingEcu = false
        binding.brokenLink = false
        torqueStartupTimedOut = false
        // Start the timeout only onResume, never during view inflation.
        torqueStartupHandler.removeCallbacks(torqueStartupTimeout)

        settingsViewModel.typefaceLiveData.observe(viewLifecycleOwner) {
            binding.font = it
        }
        settingsViewModel.chartVisible.observe(viewLifecycleOwner) {
            binding.showChart = it
            binding.dashContent.translationY = if (it) 0f else -10f * resources.displayMetrics.density
            scheduleDisplayAlignment()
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
        headerConnection.reset()
        queenObserver?.cancel()
        queenObserver = viewLifecycleOwner.lifecycleScope.launch {
            QueenInstaller.quickStatus.collect { status ->
                if (status != null && status != observedQueenStatus) {
                    observedQueenStatus = status
                    queenBusy = status.busy
                    queenDownloading = status.downloading
                    queenCancellable = status.cancellable
                    queenMessage = status.message
                    refreshQueenMenu()
                }
            }
        }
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
        overspeedDisplayPolicy.reset()
        queenObserver?.cancel()
        queenObserver = null
        val previewBattery = previewHost()?.startupBatterySession
        if (previewBattery != null) previewBattery.displayLeft() else HeaderStatus.displayLeft()
        aplIndicatorHandler.removeCallbacks(aplIndicatorCheck)
        tankSummaryHandler.removeCallbacks(tankSummaryCheck)
        tankSummaryOverlay?.let { (it.parent as? ViewGroup)?.removeView(it) }
        tankSummaryOverlay = null
        tankSummaryOk = null
        tankSummaryToggle = null
        Timber.d("onPause")
        logoLongPressHandler.removeCallbacksAndMessages(null)
        torqueStartupHandler.removeCallbacks(torqueStartupTimeout)
        dismissAplPlayback(false)
        closeQuickControls()
        super.onPause()
        torqueRefresher.stopExecutors()
        PerformancePollingOwnership.foregroundClosed()
    }

    override fun onDestroyView() {
        statusIconManager?.close()
        statusIconManager = null
        torqueStartupHandler.removeCallbacks(torqueStartupTimeout)
        queenObserver?.cancel()
        queenObserver = null
        queenJob?.cancel()
        if (!queenDownloading) queenBusy = false
        super.onDestroyView()
    }

    override fun onDestroy() {
        torqueStartupHandler.removeCallbacks(torqueStartupTimeout)
        DiagnosticEngineRuntime.close(diagnosticRuntimeOwner)
        aplIndicatorHandler.removeCallbacks(aplIndicatorCheck)
        FuelMonitor.dashboardClosed()
        super.onDestroy()
        torqueService.onDestroy(requireContext())
        // Background fuel monitoring may still require Torque; do not request quit.
        DiagnosticLog.endSession()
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
        binding.backgroundResource = resource
    }


    fun handleQuickKey(keyCode: Int): Boolean {
        val fuelAction = FuelPopupNavigation.select(tankSummaryOverlay != null,
            tankSummaryToggle?.hasFocus() == true, keyCode)
        if (fuelAction != null) {
            val target = if (fuelAction == FuelPopupNavigation.Target.TOGGLE) tankSummaryToggle else tankSummaryOk
            target?.performClick()
            return true
        }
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
            if (quickOverlay == null && quickSlider == null) return false
            quickBack()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (quickSlider != null) dismissQuickSlider(save = true)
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
        if (quickPage != "obd" && quickPage != "diagnostics" && quickPage != "battery" && quickPage != "apl" && quickPage != "aplLive" && quickPage != "aplStats" && quickPage != "aplFiles" && quickPage != "queen") quickHandler.postDelayed(quickTimeout, 5_000L)
    }

    private fun closeQuickControls() {
        if (quickPage == "obd" && !ObdTrial.driving) ObdTrial.stop()
        DiagnosticEngineRuntime.close(diagnosticRuntimeOwner)
        cancelAplFileRequest()
        resetTorqueReadSpeed()
        diagnosticsHandler.removeCallbacks(diagnosticsRefresh)
        liveDiagnosticsPanel = null
        obdProgress = null
        aplLiveText = null
        aplSummaryValues = emptyList()
        aplBufferBar = null
        aplBufferHeading = null
        quickHandler.removeCallbacks(quickTimeout)
        quickOverlay?.let { (it.parent as? ViewGroup)?.removeView(it) }
        quickOverlay = null
        dismissQuickSlider(save = false, returnToParent = false)
    }

    private fun openQuickControls(page: String = "main") {
        if (quickPage == "obd" && page != "obd" && !ObdTrial.driving) ObdTrial.stop()
        DiagnosticEngineRuntime.close(diagnosticRuntimeOwner)
        if (page != "aplFiles") cancelAplFileRequest()
        resetTorqueReadSpeed()
        val returning = (quickOverlay != null && quickPage != "main") || quickSlider != null
        dismissQuickSlider(save = false, returnToParent = false)
        diagnosticsHandler.removeCallbacks(diagnosticsRefresh)
        liveDiagnosticsPanel = null
        obdProgress = null
        aplLiveText = null
        aplSummaryValues = emptyList()
        aplBufferBar = null
        aplBufferHeading = null
        quickOverlay?.let { (it.parent as? ViewGroup)?.removeView(it) }
        quickOverlay = null
        quickPage = page
        quickIndex = QuickMenuNavigation.initialIndex(page, returning, quickMain.size)
        if (page == "fontLevels") quickIndex = typographyPrefs.getInt(quickFontTarget, 1).coerceIn(0, 2)
        renderQuickControls()
        if (page == "main" && !queenBusy && (queenCheckedAt < 0L ||
                android.os.SystemClock.elapsedRealtime() - queenCheckedAt >= 60_000L)) {
            checkQueenRelease()
        }
    }

    private fun quickBack() {
        if (quickSlider != null) {
            dismissQuickSlider(save = false)
        } else if (quickPage == "main") closeQuickControls()
        else if (quickPage == "queen" && queenCancellable) cancelQueenUpdate()
        else openQuickControls(when (quickPage) {
            "confirm" -> if (quickResetSelection == 3) "reset" else "dailyReset"
            "dailyReset" -> "reset"
            "fontLevels" -> "fonts"
            "fonts" -> "sizes"
            "aplLive", "aplStats", "aplFiles" -> "apl"
            else -> "main"
        })
    }

    private fun quickRotate(direction: Int) {
        quickTouch()
        quickSlider?.let { it.rotate(direction); return }
        val count = when (quickPage) {
            "main" -> quickMain.size
            "apl" -> 5
            "queen" -> 2
            "aplFiles" -> aplFiles.size + 1
            "reset" -> quickReset.size
            "dailyReset" -> quickDailyReset.size
            "sizes" -> quickSizes.size
            "fonts" -> quickFonts.size
            "fontLevels" -> quickFontLevels.size
            "speedLimit" -> QuickMenuNavigation.speedItems(
                OverspeedSettings.read(requireContext()).displayMode != OverspeedDisplayMode.OFF).size
            "obd" -> if (obdActiveAtRender) 1 else 6
            "timing" -> quickTiming.size
            "confirm" -> 2
            else -> 1
        }
        quickIndex = QuickMenuNavigation.rotate(quickIndex, direction, count)
        renderQuickControls()
    }

    private fun quickSelect() {
        quickTouch()
        when (quickPage) {
            "main" -> when (quickMain.getOrNull(quickIndex)) {
                QuickMenuNavigation.MainItem.RESET -> openQuickControls("reset")
                QuickMenuNavigation.MainItem.FUEL_SUMMARY -> {
                    closeQuickControls()
                    showTankSummary(fuelTracker.previewSummary(), preview = true)
                }
                QuickMenuNavigation.MainItem.APL -> {
                    if (previewHost() == null) AplStatus.acknowledgeRecording(requireContext())
                    openQuickControls("apl")
                    renderHeaderStatus()
                }
                QuickMenuNavigation.MainItem.SPEED_LIMIT -> openQuickControls("speedLimit")
                QuickMenuNavigation.MainItem.SIZES -> openQuickControls("sizes")
                QuickMenuNavigation.MainItem.TIMING -> openQuickControls("timing")
                QuickMenuNavigation.MainItem.BATTERY -> openQuickControls("battery")
                QuickMenuNavigation.MainItem.OBD -> openQuickControls("obd")
                QuickMenuNavigation.MainItem.DIAGNOSTICS -> openQuickControls("diagnostics")
                QuickMenuNavigation.MainItem.CLOSE -> closeQuickControls()
                QuickMenuNavigation.MainItem.VERSION -> {
                    openQuickControls("queen")
                    if (!queenBusy && queenRelease?.reinstall != false) checkQueenRelease()
                }
                null -> closeQuickControls()
            }
            "speedLimit" -> {
                val current = OverspeedSettings.read(requireContext())
                val mode = current.displayMode
                val item = QuickMenuNavigation.speedItems(mode != OverspeedDisplayMode.OFF).getOrNull(quickIndex)
                when (item) {
                    QuickMenuNavigation.SpeedItem.DISPLAY -> updateOverspeed(current.copy(displayLimit = !current.displayLimit))
                    QuickMenuNavigation.SpeedItem.FALLBACK -> updateOverspeed(current.copy(assumedLimitEnabled = !current.assumedLimitEnabled))
                    QuickMenuNavigation.SpeedItem.SOUND -> updateOverspeed(current.copy(notification = !current.notification))
                    QuickMenuNavigation.SpeedItem.AMOUNT -> openQuickSlider(QuickSliderSpec.AMOUNT)
                    QuickMenuNavigation.SpeedItem.CURRENT -> updateOverspeed(current.copy(displayMode =
                        mode.toggleEnabled()))
                    QuickMenuNavigation.SpeedItem.HIDE_DELTA -> updateOverspeed(current.copy(displayMode =
                        mode.toggleHideDelta()))
                    QuickMenuNavigation.SpeedItem.TONE -> updateOverspeed(current.copy(tone = current.tone.next()))
                    QuickMenuNavigation.SpeedItem.VOLUME -> openQuickSlider(QuickSliderSpec.VOLUME)
                    QuickMenuNavigation.SpeedItem.TEST -> OverspeedAudio.play(requireContext(), current, source = "quick_test")
                    QuickMenuNavigation.SpeedItem.BACK, null -> openQuickControls()
                }
            }
            "obd" -> {
                when (quickIndex) {
                    0 -> ObdTrial.torque(requireContext())
                    1 -> ObdTrial.start(requireContext(), false)
                    4 -> ObdTrial.start(requireContext(), true, drive = true)
                    2, 3 -> ObdTrial.start(requireContext(), true, coolant = quickIndex == 3)
                    else -> { ObdTrial.stop(); openQuickControls(); return }
                }
                renderQuickControls()
            }
            "timing" -> when (quickIndex) {
                0 -> openQuickSlider(QuickSliderSpec.POLLING)
                1 -> openQuickSlider(QuickSliderSpec.REFRESH)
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
                1 -> openQuickSlider(QuickSliderSpec.TICK_OFFSET)
                2 -> { quickFontTarget = "horizontal_font"; openQuickControls("fontLevels") }
                3 -> { quickFontTarget = "view_font"; openQuickControls("fontLevels") }
                else -> openQuickControls("sizes")
            }
            "fontLevels" -> if (quickIndex == 3) openQuickControls("fonts") else {
                typographyPrefs.edit().putInt(quickFontTarget, quickIndex).apply()
                refreshGaugeTypography()
                openQuickControls("fonts")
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
            "queen" -> when (quickIndex) {
                0 -> queenPrimaryAction()
                else -> if (queenCancellable) cancelQueenUpdate() else openQuickControls()
            }
            "gm", "diagnostics", "battery" -> openQuickControls()
            else -> openQuickControls()
        }
    }

    private fun updateOverspeed(settings: OverspeedSettings) {
        OverspeedSettings.save(requireContext(), settings)
        renderQuickControls()
    }

    private fun queenPrimaryAction() {
        if (queenBusy) return
        val context = QueenInstaller.phoneContext()
        if (!QueenInstaller.isHandsFreeServiceEnabled(context)) {
            queenMessage = "Enable Queen Hands-Free Updates on the S10, then return"
            QueenInstaller.openHandsFreeSetup(context)
            renderQuickControls()
            return
        }
        val release = queenRelease
        if (release != null) {
            downloadAndInstallQueenUpdate(release)
            return
        }
        checkQueenRelease()
    }

    private fun checkQueenRelease() {
        if (queenBusy) return
        queenBusy = true
        queenMessage = "Checking for update…"
        queenCheckFailed = false
        queenRelease = null
        renderQuickControls()
        queenJob?.cancel()
        queenJob = viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { QueenInstaller.checkLatestRelease() }
            StartupReleaseMonitor.manualResult(result)
            queenBusy = false
            queenCheckedAt = android.os.SystemClock.elapsedRealtime()
            when (result) {
                is QueenInstaller.ReleaseState.Available -> {
                    queenRelease = result
                    queenMessage = if (result.reinstall) "Version ${result.versionName} is current.\nReinstall the current version?" else "Version ${result.versionName} is available.\nInstall the update?"
                    DiagnosticLog.event("QUEEN_AA_CHECK", "state=${if (result.reinstall) "current" else "available"} version=${result.versionName}")
                }
                is QueenInstaller.ReleaseState.NoUpdate -> {
                    queenRelease = null
                    queenCheckFailed = false
                    queenMessage = "No newer release available."
                    DiagnosticLog.event("QUEEN_AA_CHECK", "state=no_update version=${result.versionName}")
                }
                is QueenInstaller.ReleaseState.Failed -> {
                    queenRelease = null
                    queenCheckFailed = true
                    queenMessage = "Check failed: ${result.reason}"
                    DiagnosticLog.event("QUEEN_AA_CHECK", "state=failed reason=${result.reason}")
                }
            }
            refreshQueenMenu()
        }
    }

    private fun refreshQueenMenu() {
        if (isAdded && view != null && quickOverlay != null && (quickPage == "queen" || quickPage == "main")) renderQuickControls()
    }

    private fun cancelQueenUpdate() {
        QueenInstaller.cancelQuickUpdate()
    }

    private fun downloadAndInstallQueenUpdate(release: QueenInstaller.ReleaseState.Available) {
        // The transaction begins before rendering; projection is only an observer.
        QueenInstaller.startQuickUpdate(release)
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

    private fun openQuickSlider(spec: QuickSliderSpec) {
        if (!isAdded || quickSlider != null) return
        val context = requireContext()
        val initial = when (spec) {
            QuickSliderSpec.POLLING -> TorqueRefresher.SAMPLE_INTERVAL.toInt()
            QuickSliderSpec.REFRESH -> TorqueRefresher.REFRESH_INTERVAL.toInt()
            QuickSliderSpec.AMOUNT -> OverspeedSettings.read(context).amount
            QuickSliderSpec.VOLUME -> OverspeedSettings.read(context).volume
            QuickSliderSpec.TICK_OFFSET -> typographyPrefs.getInt("round_tick_offset", 0)
        }
        quickOverlay?.let { (it.parent as? ViewGroup)?.removeView(it) }
        quickOverlay = null
        val overlay = FrameLayout(context).apply {
            setBackgroundColor(overlayDimColor)
            elevation = QuickControlsTheme.dp(context, 100).toFloat()
            isClickable = true
            setOnClickListener { dismissQuickSlider(save = false) }
        }
        val panel = QuickControlSlider(context, spec, initial, onPreview = { value ->
            quickTouch()
            when (spec) {
                QuickSliderSpec.POLLING -> TorqueRefresher.setGlobalPollingInterval(context, value.toLong(), persist = false)
                QuickSliderSpec.REFRESH -> TorqueRefresher.REFRESH_INTERVAL = value.toLong()
                QuickSliderSpec.TICK_OFFSET -> guages.forEach { it?.applyGaugeTypography(value) }
                else -> Unit // Amount and volume become effective only on Save.
            }
        }, onSave = { dismissQuickSlider(save = true) }, onCancel = { dismissQuickSlider(save = false) })
        quickSlider = panel
        quickSliderOverlay = overlay
        attachHeightAwarePanel(overlay, panel,
            minOf(QuickControlsTheme.dp(context, 520), overlayWidthPx() - QuickControlsTheme.dp(context, 40)))
        mLayoutDashboard.addView(overlay, ConstraintLayout.LayoutParams(-1, -1).apply {
            startToStart = ConstraintLayout.LayoutParams.PARENT_ID
            endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
            topToTop = ConstraintLayout.LayoutParams.PARENT_ID
            bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
        })
        overlay.bringToFront()
        quickTouch()
    }

    private fun dismissQuickSlider(save: Boolean, returnToParent: Boolean = true) {
        val slider = quickSlider ?: return
        val spec = slider.spec
        val value = if (save) slider.value else slider.original
        quickSlider = null
        quickSliderOverlay?.let { (it.parent as? ViewGroup)?.removeView(it) }
        quickSliderOverlay = null
        val context = context ?: return
        when (spec) {
            QuickSliderSpec.POLLING ->
                TorqueRefresher.setGlobalPollingInterval(context, value.toLong(), persist = save)
            QuickSliderSpec.REFRESH -> {
                TorqueRefresher.REFRESH_INTERVAL = value.toLong()
                if (save) {
                    DiagnosticLog.event("REFRESH_INTERVAL", "old=${slider.original} new=$value")
                    val appContext = context.applicationContext
                    lifecycleScope.launch {
                        appContext.dataStore.updateData { current ->
                            current.toBuilder().setRefreshIntervalMs(value).build()
                        }
                    }
                }
            }
            QuickSliderSpec.TICK_OFFSET -> {
                if (save) {
                    typographyPrefs.edit().putInt("round_tick_offset", value).apply()
                    refreshGaugeTypography()
                } else guages.forEach { it?.applyGaugeTypography() }
            }
            QuickSliderSpec.AMOUNT -> if (save) OverspeedSettings.save(context, OverspeedSettings.read(context).copy(amount = value))
            QuickSliderSpec.VOLUME -> if (save) OverspeedSettings.save(context, OverspeedSettings.read(context).copy(volume = value))
        }
        if (returnToParent) openQuickControls(spec.parentPage)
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
                val floor = if (view.isClickable && (view is TextView || view is QuickControlRow)) (4 * density).toInt() else 0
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
        if (!isAdded || quickSlider != null || !::binding.isInitialized) return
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
        if (quickPage == "gm" || quickPage == "diagnostics") {
            val screen = LiveDiagnosticsPanel(context) { quickSelect() }
            liveDiagnosticsPanel = screen
            overlay.addView(screen, FrameLayout.LayoutParams(-1, -1))
            mLayoutDashboard.addView(overlay, ConstraintLayout.LayoutParams(-1, -1).apply {
                startToStart = ConstraintLayout.LayoutParams.PARENT_ID
                endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
                topToTop = ConstraintLayout.LayoutParams.PARENT_ID
                bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
            })
            overlay.bringToFront()
            quickOverlay = overlay
            diagnosticsHandler.removeCallbacks(diagnosticsRefresh)
            diagnosticsHandler.post(diagnosticsRefresh)
            quickTouch()
            return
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
            background = QuickControlsTheme.surface(context, QuickControlsTheme.PANEL, 12)
            isClickable = true
        }
        var selectedView: View? = null
        fun row(label: String, selected: Boolean = false, parent: LinearLayout = panel,
                weight: Float = 0f, tint: Int = Color.WHITE, value: String? = null,
                toggle: Boolean? = null, submenu: Boolean = false, action: () -> Unit) {
            val view = QuickControlRow(context, label, selected, value, toggle, submenu,
                centered = weight > 0f || label.equals("Back", ignoreCase = true),
                tint = tint, verticalPadding = if (compactApl) 8 else 9).apply {
                setOnClickListener { quickTouch(); action() }
            }
            parent.addView(view, if (weight > 0f) LinearLayout.LayoutParams(0, -2, weight).apply {
                if (parent.childCount > 0) marginStart = dp(4)
            } else LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(if (compactApl) 3 else 4) })
            if (selected) selectedView = view
        }
        val heading = when (quickPage) {
            "main" -> "QUICK CONTROLS"
            "reset" -> "RESET RECORDS"
            "dailyReset" -> "RESET MIN/MAX"
            "sizes" -> "GAUGE SIZES"
            "fonts" -> "GAUGE FONTS"
            "fontLevels" -> when (quickFontTarget) {
                "round_font" -> "ROUND FONT"
                "view_font" -> "VIEW 1–4 FONT"
                else -> "HORIZONTAL FONT"
            }
            "speedLimit" -> "SPEED LIMIT"
            "obd" -> "OBD INTERFACE  ·  DATA SOURCE"
            "timing" -> "POLLING & REFRESH"
            "confirm" -> "CONFIRM RESET"
            "battery" -> "BATTERY STATS"
            "apl" -> "APL STATUS"
            "aplStats" -> "RECORDING STATS"
            "aplLive" -> "APL LIVE PIDS"
            "aplFiles" -> "SELECT RECORDING"
            "queen" -> "QueenInstaller"
            else -> "LIVE DIAGNOSTICS"
        }
        panel.addView(QuickControlsTheme.heading(context, heading), LinearLayout.LayoutParams(-1, -2))
        when (quickPage) {
            "main" -> {
                quickMain.dropLast(2).forEachIndexed { i, item ->
                    row(item.label, i == quickIndex,
                        value = if (item == QuickMenuNavigation.MainItem.APL)
                            if (AplStatus.enabled(context)) "ON" else "OFF" else null,
                        submenu = true) { quickIndex = i; quickSelect() }
                }
                val footer = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                val available = queenRelease?.takeUnless { it.reinstall }
                val versionText = when {
                    queenDownloading -> "Downloading…"
                    queenBusy -> if (queenMessage.startsWith("Checking")) "Checking…" else "Updating…"
                    queenCheckFailed -> "Check Failed"
                    available != null -> "Ver ${available.versionName} Available"
                    else -> "Ver ${BuildConfig.VERSION_NAME}"
                }
                val closeIndex = quickMain.size - 2
                val versionIndex = quickMain.lastIndex
                row("Close Menu", quickIndex == closeIndex, footer, 0.4f) { quickIndex = closeIndex; quickSelect() }
                row(versionText, quickIndex == versionIndex, footer, 0.6f,
                    if (available != null) QuickControlsTheme.GREEN else QuickControlsTheme.ICE) { quickIndex = versionIndex; quickSelect() }
                panel.addView(footer, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
            }
            "speedLimit" -> {
                val settings = OverspeedSettings.read(context)
                val mode = settings.displayMode
                QuickMenuNavigation.speedItems(mode != OverspeedDisplayMode.OFF).forEachIndexed { i, item ->
                    val toggle = when (item) {
                        QuickMenuNavigation.SpeedItem.DISPLAY -> settings.displayLimit
                        QuickMenuNavigation.SpeedItem.FALLBACK -> settings.assumedLimitEnabled
                        QuickMenuNavigation.SpeedItem.SOUND -> settings.notification
                        QuickMenuNavigation.SpeedItem.CURRENT -> mode != OverspeedDisplayMode.OFF
                        QuickMenuNavigation.SpeedItem.HIDE_DELTA -> mode == OverspeedDisplayMode.WITHOUT_DELTA
                        else -> null
                    }
                    val value = when (item) {
                        QuickMenuNavigation.SpeedItem.AMOUNT -> "${settings.amount} mph"
                        QuickMenuNavigation.SpeedItem.VOLUME -> "${settings.volume}%"
                        QuickMenuNavigation.SpeedItem.TONE -> settings.tone.label
                        else -> null
                    }
                    row(item.label, quickIndex == i, value = value, toggle = toggle,
                        submenu = item == QuickMenuNavigation.SpeedItem.AMOUNT || item == QuickMenuNavigation.SpeedItem.VOLUME) {
                        quickIndex = i; quickSelect()
                    }
                }
            }
            "apl" -> {
                row("APL", quickIndex == 0, toggle = AplStatus.enabled(context)) { quickIndex = 0; quickSelect() }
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
                panel.addView(aplSummaryRows(context))
                row("Recording Stats", quickIndex == 1, submenu = true) { quickIndex = 1; quickSelect() }
                row("Live PID Diagnostics", quickIndex == 2, submenu = true) { quickIndex = 2; quickSelect() }
                row("Performance Playback", quickIndex == 3, submenu = true) { quickIndex = 3; quickSelect() }
                row("Back", quickIndex == 4) { quickIndex = 4; quickSelect() }
            }
            "queen" -> {
                val enabled = QueenInstaller.isHandsFreeServiceEnabled(QueenInstaller.phoneContext())
                val release = queenRelease
                if (queenMessage.isNotBlank()) {
                    panel.addView(TextView(context).apply {
                        text = queenMessage
                        textSize = 17f
                        gravity = Gravity.CENTER
                        setTextColor(Color.rgb(141, 188, 232))
                        setPadding(dp(8), dp(8), dp(8), dp(8))
                    }, LinearLayout.LayoutParams(-1, -2))
                }
                val action = when {
                    queenBusy -> if (queenMessage.startsWith("Checking")) "Checking…" else "Please wait…"
                    !enabled -> "Enable hands-free service on S10"
                    release != null -> if (release.reinstall) "Reinstall ${release.versionName}" else "Install ${release.versionName}"
                    else -> "Check for Update"
                }
                row(action, quickIndex == 0) { quickIndex = 0; quickSelect() }
                row("Cancel", quickIndex == 1) { quickIndex = 1; quickSelect() }
            }
            "aplFiles" -> {
                if (aplFileMessage.isNotEmpty()) panel.addView(TextView(context).apply {
                    text = aplFileMessage
                    textSize = 17f
                    setTextColor(QuickControlsTheme.ICE)
                    setPadding(dp(10), dp(4), dp(10), dp(4))
                })
                aplFiles.forEachIndexed { i, file -> row(file.label, quickIndex == i) { quickIndex = i; quickSelect() } }
                row("Back", quickIndex == aplFiles.size) { quickIndex = aplFiles.size; quickSelect() }
            }
            "aplStats" -> {
                AplRecordingStatsStore.refresh(context)
                panel.addView(aplSummaryRows(context))
                row("Back", true) { quickSelect() }
            }
            "aplLive" -> {
                val stats = TextView(context).apply { textSize = 14f; typeface = android.graphics.Typeface.MONOSPACE; setTextColor(Color.WHITE); setPadding(dp(6), dp(4), dp(6), dp(4)); setHorizontallyScrolling(true); text = styledAplLive() }
                aplLiveText = stats
                panel.addView(android.widget.HorizontalScrollView(context).apply { addView(stats) })
                row("Back", true) { quickSelect() }
            }
            "reset" -> quickReset.forEachIndexed { i, label ->
                row(label, i == quickIndex, submenu = i < 2) { quickIndex = i; quickSelect() }
            }
            "dailyReset" -> quickDailyReset.forEachIndexed { i, label ->
                row(label, i == quickIndex, submenu = i < 3) { quickIndex = i; quickSelect() }
            }
            "obd" -> {
                obdActiveAtRender = ObdTrial.busy || ObdTrial.reserved
                if (obdActiveAtRender) quickIndex = 0
                val progress = TextView(context).apply {
                    gravity = Gravity.CENTER
                    setTextColor(QuickControlsTheme.ICE)
                    textSize = 16f
                    minLines = 3
                    text = obdProgressText()
                }
                obdProgress = progress
                panel.addView(progress)
                if (obdActiveAtRender) {
                    row("Stop and return to Torque",true) { quickIndex=0; quickSelect() }
                } else {
                    row("Torque Pro",quickIndex == 0,value=if (ObdTrial.nativeDefault(context)) "Select" else "Default") { quickIndex=0; quickSelect() }
                    row("Offline test",quickIndex == 1,value="Simulator") { quickIndex=1; quickSelect() }
                    row("Parked test",quickIndex == 2,value=ObdTrial.adapter(context)) { quickIndex=2; quickSelect() }
                    row("ACC coolant test",quickIndex == 3,value="RPM + 0105") { quickIndex=3; quickSelect() }
                    row("Native OBD",quickIndex == 4,value="Live gauges") { quickIndex=4; quickSelect() }
                    row("Back",quickIndex == 5) { quickIndex=5; quickSelect() }
                    if (ObdTrial.status != "Ready" && quickIndex in 2..4) selectedView = progress
                }
            }
            "timing" -> quickTiming.forEachIndexed { i, label ->
                val value = when (i) {
                    0 -> "${TorqueRefresher.SAMPLE_INTERVAL} ms"
                    1 -> "${TorqueRefresher.REFRESH_INTERVAL} ms"
                    else -> null
                }
                row(label, i == quickIndex, value = value, submenu = i < 2) { quickIndex = i; quickSelect() }
            }
            "sizes" -> quickSizes.forEachIndexed { i, label ->
                val value = when (i) {
                    0 -> if (allRoundGaugesLarge) "110%" else "100%"
                    1 -> if (centerGaugeLarge) "110%" else "100%"
                    else -> null
                }
                row(label, i == quickIndex, value = value, submenu = i == 2) { quickIndex = i; quickSelect() }
            }
            "fonts" -> quickFonts.forEachIndexed { i, label ->
                val value = when (i) {
                    0 -> quickFontLevels[typographyPrefs.getInt("round_font", 1).coerceIn(0, 2)]
                    1 -> typographyPrefs.getInt("round_tick_offset", 0).toString() + " dp"
                    2 -> quickFontLevels[typographyPrefs.getInt("horizontal_font", 1).coerceIn(0, 2)]
                    3 -> quickFontLevels[typographyPrefs.getInt("view_font", 1).coerceIn(0, 2)]
                    else -> null
                }
                row(label, i == quickIndex, value = value, submenu = i < 4) { quickIndex = i; quickSelect() }
            }
            "fontLevels" -> quickFontLevels.forEachIndexed { i, label ->
                val current = typographyPrefs.getInt(quickFontTarget, 1).coerceIn(0, 2)
                row(label, i == quickIndex, value = if (i == current) "✓" else null) { quickIndex = i; quickSelect() }
            }
            "confirm" -> {
                panel.addView(TextView(context).apply {
                    text = if (quickResetSelection == 3) "Clear Trip 3 distance, time, MPG and fuel used?"
                        else "Clear today's " + listOf("MAX", "MIN", "MIN and MAX")[quickResetSelection] + "?"
                    textSize = 17f
                    setTextColor(Color.WHITE)
                    setPadding(dp(10), dp(6), dp(10), dp(6))
                })
                row("CONFIRM", quickIndex == 0) { quickIndex = 0; quickSelect() }
                row("CANCEL", quickIndex == 1) { quickIndex = 1; quickSelect() }
            }
            "battery" -> {
                val battery = BatteryStats.display(context)
                val headline = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(12), dp(4), dp(12), dp(6))
                }
                headline.addView(TextView(context).apply {
                    text = "Discharge Rate"
                    gravity = Gravity.CENTER
                    textSize = 17f
                    setTextColor(QuickControlsTheme.ICE)
                }, LinearLayout.LayoutParams(-1, -2).apply { gravity = Gravity.CENTER })
                headline.addView(TextView(context).apply {
                    text = battery.rate?.let {
                        String.format(java.util.Locale.US, "%.2f%%/hour", it)
                    } ?: "—"
                    textSize = 30f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(QuickControlsTheme.dischargeColor(battery.rate))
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
                        background = QuickControlsTheme.surface(context, QuickControlsTheme.DATA, 7)
                    }
                    line.addView(TextView(context).apply {
                        text = label
                        textSize = 13f
                        setTextColor(QuickControlsTheme.ICE)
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
                row("Back", true) { quickSelect() }
            }
            else -> row("Back", true) { quickSelect() }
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
        if (quickPage == "obd") {
            diagnosticsHandler.removeCallbacks(diagnosticsRefresh)
            diagnosticsHandler.postDelayed(diagnosticsRefresh, 500L)
        } else if (quickPage == "diagnostics" || quickPage == "apl" || quickPage == "aplLive" || quickPage == "aplStats") {
            diagnosticsHandler.removeCallbacks(diagnosticsRefresh)
            diagnosticsHandler.post(diagnosticsRefresh)
        }
        quickTouch()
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
        cancelAplFileRequest()
        val request = aplFileRequest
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
            if (request != aplFileRequest) return@launch
            aplFileJob = null
            if (!isResumed || quickPage != "aplFiles" || quickOverlay == null) return@launch
            aplFiles = result.getOrDefault(emptyList())
            aplFileMessage = if (result.isFailure) "Performance folder unavailable" else if (aplFiles.isEmpty()) "No saved recordings" else ""
            quickIndex = 0
            aplFileJob = null
            renderQuickControls()
        }
    }

    private fun openAplRecording(file: PlaybackFile) {
        val name = file.file.name
        DiagnosticLog.event("APL_PLAYBACK_SELECT", "file=$name")
        if (aplLoadingFile == name && aplFileJob?.isActive == true) {
            DiagnosticLog.event("APL_PLAYBACK_LOAD", "file=$name state=already_loading")
            return
        }
        cancelAplFileRequest()
        val request = aplFileRequest
        if (!aplPlaybackStationary()) {
            DiagnosticLog.event("APL_PLAYBACK_BLOCKED", "file=$name stage=selection reason=stationary_unconfirmed")
            aplFileMessage = "Playback available only while stationary"
            renderQuickControls()
            return
        }
        aplLoadingFile = name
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
            if (request != aplFileRequest) return@launch
            aplFileJob = null
            aplLoadingFile = null
            if (!isResumed || quickPage != "aplFiles" || quickOverlay == null) return@launch
            val run = result.getOrNull()
            if (run == null || !aplPlaybackStationary()) {
                val reason = if (run == null) "read_failed:" + result.exceptionOrNull()?.javaClass?.simpleName else "stationary_unconfirmed"
                DiagnosticLog.event("APL_PLAYBACK_BLOCKED", "file=$name stage=load_complete reason=$reason")
                aplFileMessage = if (run == null) "Unable to read this recording" else "Playback available only while stationary"
                renderQuickControls()
                return@launch
            }
            DiagnosticLog.event("APL_PLAYBACK_OPEN", "file=$name samples=${run.rows.size}")
            aplFileMessage = ""
            closeQuickControls()
            val playback = AplPlaybackView(requireContext(), run, file.label.substringBefore("   "),
                ::aplPlaybackStationary) { stationaryLost ->
                    if (stationaryLost) DiagnosticLog.event("APL_PLAYBACK_BLOCKED", "file=$name stage=viewer reason=stationary_unconfirmed")
                    dismissAplPlayback(true, stationaryLost)
                }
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

    private fun dismissAplPlayback(returnToList: Boolean, stationaryLost: Boolean = false) {
        val view = aplPlayback ?: return
        aplPlayback = null
        (view.parent as? ViewGroup)?.removeView(view)
        if (returnToList && isResumed) {
            aplFileMessage = if (stationaryLost) "Playback available only while stationary" else ""
            openQuickControls("aplFiles")
        }
    }

    private fun handleRotaryStep(direction: Int) {
        if (tankSummaryOverlay != null) {
            val toggle = tankSummaryToggle
            val ok = tankSummaryOk
            if (toggle != null && ok != null) {
                if (direction < 0) toggle.requestFocus() else ok.requestFocus()
            }
            return
        }
        aplPlayback?.let { it.rotate(direction); return }
        if (quickOverlay != null || quickSlider != null) quickRotate(direction)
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
