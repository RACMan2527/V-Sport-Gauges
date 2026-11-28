package com.aatorque.stats

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sin

/** Never changes global routing or requests audio focus. Fail closed if routing is uncertain. */
object BackgroundSounds {
    const val PREFS = "background_sounds"
    const val ENABLED = "enabled"
    private val worker = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)
    fun enabled(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ENABLED, true)
    fun setEnabled(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(ENABLED, value).apply()
        AppStateStore.changed(context)
    }
    fun play(context: Context, healthy: Boolean, test: Boolean) {
        if ((!test && !enabled(context)) || !busy.compareAndSet(false, true)) return
        val app = context.applicationContext
        worker.execute {
            var track: AudioTrack? = null
            try {
                val audio = app.getSystemService(AudioManager::class.java)
                if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL ||
                    audio.mode != AudioManager.MODE_NORMAL ||
                    audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) return@execute
                val outputs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                val speaker = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER } ?: return@execute
                val rate = 16000
                val buffer = maxOf(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT), 3200)
                val t = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(buffer).setTransferMode(AudioTrack.MODE_STREAM).build()
                track = t
                if (t.state != AudioTrack.STATE_INITIALIZED || !t.setPreferredDevice(speaker)) return@execute
                t.setVolume(0f)
                t.play()
                // Prime with silence to obtain actual route before emitting audible samples.
                t.write(ShortArray(1600), 0, 1600)
                Thread.sleep(100)
                if (t.routedDevice?.id != speaker.id) {
                    DiagnosticLog.event("BACKGROUND_SOUND_SUPPRESSED", "reason=route_unverified test=$test")
                    return@execute
                }
                t.setVolume(0.45f)
                val notes = if (healthy) intArrayOf(660, 880) else intArrayOf(880, 440)
                for (frequency in notes) {
                    for (chunk in 0 until 18) {
                        if (t.routedDevice?.id != speaker.id) { t.setVolume(0f); return@execute }
                        val pcm = ShortArray(160) { i ->
                            val n = chunk * 160 + i
                            val envelope = minOf(1.0, n / 160.0, (2879 - n) / 160.0)
                            (sin(2 * Math.PI * frequency * n / rate) * 9000 * envelope).toInt().toShort()
                        }
                        if (t.write(pcm, 0, pcm.size) < 0) return@execute
                    }
                    t.write(ShortArray(640), 0, 640)
                }
                Thread.sleep(250)
                DiagnosticLog.event("BACKGROUND_SOUND", "healthy=$healthy test=$test route=phone_speaker")
            } catch (e: Exception) {
                DiagnosticLog.event("BACKGROUND_SOUND_ERROR", e.javaClass.simpleName)
            } finally {
                runCatching { track?.setVolume(0f); track?.pause(); track?.flush(); track?.release() }
                busy.set(false)
            }
        }
    }
}
