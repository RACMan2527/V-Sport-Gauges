package com.aatorque.prefs

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.view.View
import androidx.fragment.app.FragmentActivity
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.aatorque.stats.R
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], application = Application::class, qualifiers = "w360dp-h760dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhoneSettingsTest {
    @Test fun phonePagesInflateAndBind() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java)
        val host = controller.get()
        host.setTheme(R.style.AppTheme)
        controller.setup()
        host.setContentView(R.layout.activity_settings)
        fun open(page: String, fragment: PreferenceFragmentCompat): PreferenceFragmentCompat {
            fragment.arguments = Bundle().apply {
                putString("prefix",page)
                putBoolean("isClock",page.startsWith("clock_"))
                putInt("screen",0)
                putInt("index",0)
            }
            host.supportFragmentManager.beginTransaction().replace(R.id.settings_fragment,fragment).commitNow()
            val list = fragment.listView
            fragment.setDivider(null)
            list.setBackgroundColor(0xff10161e.toInt())
            list.setPadding(24,0,24,24)
            val w = 720
            val h = 1520
            list.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY))
            list.layout(0,0,w,h)
            assertTrue(page, list.childCount > 0)
            val bitmap = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
            list.draw(Canvas(bitmap))
            val out = File("build/phone-settings").apply { mkdirs() }
            File(out,"$page.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
            bitmap.recycle()
            return fragment
        }
        val home = open("home",SettingsHub())
        for (key in listOf("obd","dash","look","roadData","aa","apl","files","updates","about")) {
            val row = requireNotNull(home.findPreference<Preference>(key))
            assertNotNull(key,row.fragment)
            assertNotNull(key,row.icon)
        }
        for (page in listOf("obd","apl","files","about","updates")) open(page,SettingsHub())
        for (page in listOf("look","aa","dash")) {
            val screen = open(page,SettingsFragment())
            assertNull(screen.findPreference<Preference>("pidPollingIntervalMs"))
            assertEquals(page == "dash",screen.findPreference<Preference>("layoutGroup")!!.isVisible)
        }
        open("dashboard_0",SettingsDashboard())
        for (key in listOf("clock_0_0","display_0_0","horizontal_0_0")) {
            val editor = open(key,SettingsPIDFragment())
            assertNotNull(editor.findPreference<Preference>("allTimePeakActive"))
            assertNull(editor.findPreference<Preference>("maxValuesActive"))
            assertEquals(!key.startsWith("display"), editor.findPreference<Preference>("records")!!.isVisible)
            assertEquals(key.startsWith("clock"), editor.findPreference<Preference>("highVisActive")!!.isVisible)
        }
        controller.pause().stop().destroy()
    }
}
