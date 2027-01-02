@file:Suppress("MISSING_DEPENDENCY_CLASS", "MISSING_DEPENDENCY_SUPERCLASS")
package com.aatorque.stats

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.aatorque.prefs.dataStore
import com.aatorque.prefs.mapTheme
import com.aatorque.stats.ListMenuAdapter.MenuCallbacks
import com.google.android.apps.auto.sdk.CarActivity
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import timber.log.Timber


class MainCarActivity : CarActivity() {
    private var mCurrentFragmentTag: String? = null
    private val autoLaunchDisplayToken = Any()
    private val mMenuCallbacks: MenuCallbacks = object : MenuCallbacks {
        override fun onMenuItemClicked(name: String) {
            when (name) {
                MENU_DASHBOARD -> switchToFragment(FRAGMENT_CAR)
                MENU_STOPWATCH -> switchToFragment(FRAGMENT_STOPWATCH)
                MENU_CREDITS -> switchToFragment(FRAGMENT_CREDITS)
            }
        }

        override fun onEnter() {}
        override fun onExit() {
            updateStatusBarTitle()
        }
    }
    private var inBg = false
    private var awaitingTheme: String? = null
    private var lastTheme: String? = null

    // A held dial selection must not repeat into a newly opened Quick Controls page.
    private var quickSelectHeld = false
    private val playbackDirectionHeld = mutableSetOf<Int>()
    private fun isDirectionalKey(keyCode: Int): Boolean = keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
        keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (event?.action == KeyEvent.ACTION_DOWN &&
            (keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
             keyCode == KeyEvent.KEYCODE_ENTER ||
             keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)) {
            if (quickSelectHeld || event.repeatCount > 0) return true
            val dashboard = supportFragmentManager.findFragmentByTag(FRAGMENT_CAR) as? DashboardFragment
            if (dashboard?.handleQuickKey(keyCode) == true) {
                quickSelectHeld = true
                return true
            }
        }
        if (event?.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_BACK) {
            val dashboard = supportFragmentManager.findFragmentByTag(FRAGMENT_CAR) as? DashboardFragment
            if (dashboard?.handleQuickKey(keyCode) == true) return true
        }
        // Playback alone may consume four-way input. All other screens leave
        // directional navigation to Android Auto, exactly as before.
        if (event?.action == KeyEvent.ACTION_DOWN && isDirectionalKey(keyCode)) {
            if (keyCode in playbackDirectionHeld) return true
            val dashboard = supportFragmentManager.findFragmentByTag(FRAGMENT_CAR) as? DashboardFragment
            if (dashboard?.handleQuickKey(keyCode) == true) {
                playbackDirectionHeld.add(keyCode)
                return true
            }
        }
        // Legacy rotary events are forwarded; ACTION_SCROLL is handled by DashboardFragment.
        if (event?.action == KeyEvent.ACTION_DOWN && keyCode == 281) {
            val intent = Intent("KEY_DOWN").apply {
                Timber.i("Key down $keyCode")
                putExtra("KEY_CODE", keyCode)
            }
            LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (playbackDirectionHeld.remove(keyCode)) return true
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            quickSelectHeld = false
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    @OptIn(DelicateCoroutinesApi::class)
    override fun onCreate(bundle: Bundle?) {
        super.onCreate(bundle)
        val data = runBlocking {
            dataStore.data.first()
        }
        GlobalScope.launch {
            dataStore.data.map {
                it.selectedTheme
            }.distinctUntilChanged().drop(1).collect(
                this@MainCarActivity::recreateWithTheme
            )
        }
        setLocalTheme(data.selectedTheme)
        setContentView(R.layout.activity_car_main)
        // Measure the actual Android Auto app viewport, excluding the host's
        // side/bottom navigation. Only the car activity writes these dimensions.
        (findViewById(R.id.fragment_container) as android.view.View).addOnLayoutChangeListener {
                view, _, _, _, _, _, _, _, _ ->
            val width = view.width
            val height = view.height
            if (AaViewport.validSize(width, height)) {
                val prefs = getSharedPreferences(AaViewport.PREFS, MODE_PRIVATE)
                val metrics = view.resources.displayMetrics
                val dpi = metrics.densityDpi
                val density = if (AaViewport.validDensity(dpi)) dpi else 0
                val configScale = view.resources.configuration.fontScale
                val fontScale = if (AaViewport.validFontScale(configScale)) configScale else 0f
                val scaledDensity = metrics.scaledDensity.takeIf {
                    AaViewport.validScaledDensity(it)
                } ?: 0f
                if (prefs.getInt("width_px", 0) != width ||
                    prefs.getInt("height_px", 0) != height ||
                    prefs.getInt("density_dpi", 0) != density ||
                    prefs.getFloat("font_scale", 0f) != fontScale ||
                    prefs.getFloat("scaled_density", 0f) != scaledDensity ||
                    prefs.getBoolean("reset_pending_capture", false)) {
                    prefs.edit().putInt("width_px", width)
                        .putInt("height_px", height)
                        .putInt("density_dpi", density)
                        .putFloat("font_scale", fontScale)
                        .putFloat("scaled_density", scaledDensity)
                        .remove("reset_pending_capture").apply()
                    AppStateStore.changed(applicationContext)
                    DiagnosticLog.event("AA_CONTENT_SIZE",
                        "widthPx=$width heightPx=$height densityDpi=$density " +
                            "fontScale=$fontScale scaledDensity=$scaledDensity")
                }
            }
        }
        /*
        CarUiController carUiController = getCarUiController();
        //force night mode
        carUiController.getStatusBarController().setDayNightStyle(DayNightStyle.FORCE_NIGHT);
*/
        val fragmentManager = supportFragmentManager

        //set fragments:
        val carfragment: CarFragment = DashboardFragment()
        fragmentManager.beginTransaction()
            .add(R.id.fragment_container, carfragment, FRAGMENT_CAR)
            .detach(carfragment)
            .commitNow()
        var initialFragmentTag: String? = FRAGMENT_CAR
        if (bundle != null && bundle.containsKey(CURRENT_FRAGMENT_KEY)) {
            initialFragmentTag = bundle.getString(CURRENT_FRAGMENT_KEY)
        }
        switchToFragment(initialFragmentTag)
        /* todo: maybe restore this
        MenuController menuController = getCarUiController().getMenuController();
        if (!preferences.getBoolean("rotaryInput", false)) {
            menuController.showMenuButton();
        } */
        val statusBarController = carUiController.statusBarController
        carfragment.setupStatusBar(statusBarController)
        setIgnoreConfigChanges(0xFFFF)
    }


    override fun onSaveInstanceState(bundle: Bundle) {
        bundle.putString(CURRENT_FRAGMENT_KEY, mCurrentFragmentTag)
        inBg = true
        super.onSaveInstanceState(bundle)
    }

    override fun onStart() {
        super.onStart()
        switchToFragment(mCurrentFragmentTag)
    }

    fun recreateWithTheme(selectedTheme: String) {
        if (inBg) {
            awaitingTheme = selectedTheme
            return
        }
        if (!setLocalTheme(selectedTheme)) return

        val manager = supportFragmentManager
        val currentFragment =
            if (mCurrentFragmentTag == null) null else manager.findFragmentByTag(
                mCurrentFragmentTag
            )
        if (currentFragment != null) {
            val trans = manager.beginTransaction().detach(currentFragment)
            if (mCurrentFragmentTag == MENU_DASHBOARD) {
                trans.remove(currentFragment)
                    .add(R.id.fragment_container, DashboardFragment(), FRAGMENT_CAR)
            } else {
                trans.detach(currentFragment).attach(currentFragment)
            }
            trans.commit()
        }
    }

    private fun setLocalTheme(theme: String?): Boolean {
        if (lastTheme != theme) {
            lastTheme = theme
            setTheme(mapTheme(this, theme))
            return true
        }
        return false
    }

    private fun switchToFragment(tag: String?) {
        if (tag == mCurrentFragmentTag) {
            return
        }
        val manager = supportFragmentManager
        val currentFragment =
            if (mCurrentFragmentTag == null) null else manager.findFragmentByTag(mCurrentFragmentTag)
        val newFragment = manager.findFragmentByTag(tag)
        val transaction = supportFragmentManager.beginTransaction()
        if (currentFragment != null) {
            transaction.detach(currentFragment)
        }
        if (newFragment != null) {
            transaction.attach(newFragment)
            transaction.commitAllowingStateLoss()
            mCurrentFragmentTag = tag
        }
    }

    private fun updateStatusBarTitle() {
        val fragment = supportFragmentManager.findFragmentByTag(mCurrentFragmentTag) as CarFragment?
        if (fragment != null) carUiController.statusBarController.setTitle(fragment.title)
    }

    override fun onResume() {
        super.onResume()
        TireLincForeground.enter(this, applicationContext)
        LevelMateForeground.enter(this, applicationContext)
        AutoLaunchDisplayHistory.activityResumed(applicationContext, autoLaunchDisplayToken)
        inBg = false
        awaitingTheme?.let(this::recreateWithTheme)
        awaitingTheme = null
    }

    override fun onPause() {
        TireLincForeground.leave(this)
        LevelMateForeground.leave(this)
        AutoLaunchDisplayHistory.activityPaused(applicationContext, autoLaunchDisplayToken)
        super.onPause()
    }

    companion object {
        //menu stuff//
        const val MENU_DASHBOARD = "dashboard"
        const val MENU_CREDITS = "credits"
        const val MENU_STOPWATCH = "stopwatch"
        private const val FRAGMENT_CAR = "dashboard"
        private const val FRAGMENT_CREDITS = "credits"
        private const val FRAGMENT_STOPWATCH = "stopwatch"
        private const val CURRENT_FRAGMENT_KEY = "app_current_fragment"
    }
}