package com.aatorque.stats

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.sin

/** Phone-speaker-only alert. No audio focus or global routing changes. */
internal object OverspeedAudio {
    private const val PCM_PEAK_AMPLITUDE = 30000
    private val playing = AtomicBoolean(false)
    private val worker = Executors.newSingleThreadExecutor()

    fun play(context: Context, settings: OverspeedSettings, source: String = "notification") {
        DiagnosticLog.event("OVERSPEED_AUDIO_REQUEST", "source=$source tone=${settings.tone.name} volume=${settings.volume}")
        if (settings.volume == 0) {
            DiagnosticLog.event("OVERSPEED_AUDIO_SKIPPED", "source=$source reason=volume_zero")
            return
        }
        if (!playing.compareAndSet(false, true)) {
            DiagnosticLog.event("OVERSPEED_AUDIO_SKIPPED", "source=$source reason=already_playing")
            return
        }
        val appContext = context.applicationContext
        worker.execute {
            var track: AudioTrack? = null
            var listener: AudioRouting.OnRoutingChangedListener? = null
            val routeLock = Any()
            var armed = false
            var routeLost = false
            try {
                val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val speaker = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                if (speaker == null) {
                    DiagnosticLog.event("OVERSPEED_AUDIO_SKIPPED", "source=$source reason=no_handset_speaker")
                    return@execute
                }
                val rate = 24000
                // Silent pre-roll gives Android time to establish the actual route.
                // Keep the existing two 150 ms tones, 50 ms gap and ramp/volume.
                val silence = rate * 250 / 1000
                val toneSamples = rate * 150 / 1000
                val gap = rate * 50 / 1000
                val ramp = rate * 8 / 1000
                val samples = ShortArray(silence + toneSamples * 2 + gap)
                fun fill(offset: Int, hz: Double) {
                    for (i in 0 until toneSamples) {
                        val envelope = minOf(1.0, i.toDouble() / ramp, (toneSamples - 1 - i).toDouble() / ramp)
                        samples[offset + i] = (sin(2 * PI * hz * i / rate) * envelope * PCM_PEAK_AMPLITUDE).toInt().toShort()
                    }
                }
                fill(silence, settings.tone.firstHz)
                fill(silence + toneSamples + gap, settings.tone.secondHz)
                val output = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(rate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(samples.size * 2)
                    .build()
                track = output
                check(output.write(samples, 0, samples.size) == samples.size) { "PCM write failed" }
                if (!output.setPreferredDevice(speaker)) {
                    DiagnosticLog.event("OVERSPEED_AUDIO_SKIPPED", "source=$source reason=speaker_preference_rejected")
                    return@execute
                }
                fun isSpeaker(): Boolean {
                    val device = output.routedDevice
                    return OverspeedSpeakerRoutePolicy.matches(speaker.id, device?.id, device?.type)
                }
                fun muteIfChanged() = synchronized(routeLock) {
                    if (armed && !isSpeaker()) {
                        routeLost = true
                        output.setVolume(0f)
                    }
                }
                val routeListener = AudioRouting.OnRoutingChangedListener {
                    runCatching { muteIfChanged() }
                }
                listener = routeListener
                output.addOnRoutingChangedListener(routeListener, Handler(Looper.getMainLooper()))
                check(output.setVolume(0f) == AudioTrack.SUCCESS) { "Initial mute failed" }
                // Never request navigation/communication audio focus. Never fall
                // back to Android Auto, Bluetooth or a device-wide speaker mode.
                output.play()
                val deadline = SystemClock.elapsedRealtime() + 150L
                while (!isSpeaker() && SystemClock.elapsedRealtime() < deadline &&
                    output.playbackHeadPosition < silence) Thread.sleep(10)
                val authorized = synchronized(routeLock) {
                    val current = output.routedDevice
                    if (!OverspeedSpeakerRoutePolicy.mayStart(speaker.id, current?.id, current?.type,
                            output.playbackHeadPosition, silence)) false
                    else {
                        armed = true
                        output.setVolume(settings.volume / 100f) == AudioTrack.SUCCESS
                    }
                }
                if (!authorized) {
                    DiagnosticLog.event("OVERSPEED_AUDIO_SKIPPED", "source=$source reason=speaker_route_unconfirmed routeType=${output.routedDevice?.type ?: -1}")
                    return@execute
                }
                DiagnosticLog.event("OVERSPEED_AUDIO_START", "source=$source state=${output.state} playState=${output.playState} routeType=${output.routedDevice?.type ?: -1} head=${output.playbackHeadPosition} focusRequested=false")
                val end = SystemClock.elapsedRealtime() + 1000L
                while (SystemClock.elapsedRealtime() < end && output.playbackHeadPosition < samples.size) {
                    muteIfChanged()
                    if (synchronized(routeLock) { routeLost }) break
                    Thread.sleep(20)
                }
                if (synchronized(routeLock) { routeLost }) {
                    DiagnosticLog.event("OVERSPEED_AUDIO_SKIPPED", "source=$source reason=speaker_route_lost routeType=${output.routedDevice?.type ?: -1}")
                }
                DiagnosticLog.event("OVERSPEED_AUDIO_RESULT", "source=$source head=${output.playbackHeadPosition} expectedFrames=${samples.size} routeType=${output.routedDevice?.type ?: -1}")
            } catch (e: Exception) {
                DiagnosticLog.event("OVERSPEED_AUDIO_ERROR", "source=$source type=${e.javaClass.simpleName} reason=${e.message ?: "unknown"}")
            } finally {
                try {
                    synchronized(routeLock) {
                        armed = false
                        track?.let { output ->
                            runCatching { output.setVolume(0f) }
                            listener?.let { runCatching { output.removeOnRoutingChangedListener(it) } }
                            output.release()
                        }
                    }
                } finally {
                    playing.set(false)
                }
            }
        }
    }
}
