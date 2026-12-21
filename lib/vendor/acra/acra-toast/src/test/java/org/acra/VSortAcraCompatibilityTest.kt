package org.acra

import org.acra.config.CoreConfigurationBuilder
import org.acra.config.MailSenderConfiguration
import org.acra.config.ToastConfiguration
import org.acra.config.getPluginConfiguration
import org.acra.config.mailSender
import org.acra.config.toast
import org.acra.data.StringFormat
import org.acra.interaction.ReportInteraction
import org.acra.interaction.ToastInteraction
import org.acra.sender.ReportSenderFactory
import org.acra.sender.EmailIntentSenderFactory
import org.acra.collector.Collector
import org.acra.startup.StartupProcessor
import java.util.ServiceLoader
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
class VSportAcraCompatibilityTest {
    private fun config() = CoreConfigurationBuilder().apply {
        reportFormat = StringFormat.KEY_VALUE_LIST
        toast { text = "Test crash" }
        mailSender { mailTo = "test@example.invalid"; reportAsFile = false; reportFileName = "Crash.txt" }
    }.build()
    @Test fun coreFormatMatchesApp() { assertEquals(StringFormat.KEY_VALUE_LIST, config().reportFormat) }
    @Test fun mailSettingsPreserved() {
        val mail = config().getPluginConfiguration<MailSenderConfiguration>()
        assertEquals("test@example.invalid", mail.mailTo)
        assertFalse(mail.reportAsFile)
        assertEquals("Crash.txt", mail.reportFileName)
    }
    @Test fun toastConfigurationPreserved() {
        assertEquals("Test crash", config().getPluginConfiguration<ToastConfiguration>().text)
    }
    @Test fun staticServiceProvidersDiscoverable() {
        fun <T : Any> providerNames(type: Class<T>): Set<String> =
            ServiceLoader.load(type, type.classLoader).map { it.javaClass.name }.toSet()

        assertEquals(setOf(
            "org.acra.collector.ConfigurationCollector",
            "org.acra.collector.CustomDataCollector",
            "org.acra.collector.DeviceFeaturesCollector",
            "org.acra.collector.DeviceIdCollector",
            "org.acra.collector.DisplayManagerCollector",
            "org.acra.collector.DropBoxCollector",
            "org.acra.collector.LogCatCollector",
            "org.acra.collector.LogFileCollector",
            "org.acra.collector.MediaCodecListCollector",
            "org.acra.collector.MemoryInfoCollector",
            "org.acra.collector.PackageManagerCollector",
            "org.acra.collector.ReflectionCollector",
            "org.acra.collector.SettingsCollector",
            "org.acra.collector.SharedPreferencesCollector",
            "org.acra.collector.SimpleValuesCollector",
            "org.acra.collector.StacktraceCollector",
            "org.acra.collector.ThreadCollector",
            "org.acra.collector.TimeCollector"
        ), providerNames(Collector::class.java))
        assertEquals(setOf("org.acra.startup.UnapprovedStartupProcessor"), providerNames(StartupProcessor::class.java))
        assertEquals(setOf(EmailIntentSenderFactory::class.java.name), providerNames(ReportSenderFactory::class.java))
        assertEquals(setOf(ToastInteraction::class.java.name), providerNames(ReportInteraction::class.java))
    }
}
