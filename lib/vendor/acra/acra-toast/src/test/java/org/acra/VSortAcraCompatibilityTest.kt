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
    @Test fun generatedServiceProvidersDiscoverable() {
        assertTrue(ServiceLoader.load(ReportSenderFactory::class.java).any { it is EmailIntentSenderFactory })
        assertTrue(ServiceLoader.load(ReportInteraction::class.java).any { it is ToastInteraction })
    }
}
