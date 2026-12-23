package com.aatorque.stats

import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.sin

/** Short independent guidance sound. No diagnostic-tone or polling dependency. */
internal object OverspeedAudio {
    // Retain a little PCM headroom while allowing the user volume slider to reach a strong maximum.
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
            var manager: AudioManager? = null
            var focus: AudioFocusRequest? = null
            var focusGranted = false
            val focusLost = AtomicBoolean(false)
            try {
                val rate = 24000
                // 150 ms tone, 50 ms gap, 150 ms tone; 8 ms ramps avoid clicks.
                val toneSamples = rate * 150 / 1000
                val gap = rate * 50 / 1000
                val ramp = rate * 8 / 1000
                val samples = ShortArray(toneSamples * 2 + gap)
                fun fill(offset: Int, hz: Double) {
                    for (i in 0 until toneSamples) {
                        val envelope = minOf(1.0, i.toDouble() / ramp, (toneSamples - 1 - i).toDouble() / ramp)
                        samples[offset + i] = (sin(2 * PI * hz * i / rate) * envelope * PCM_PEAK_AMPLITUDE).toInt().toShort()
                    }
                }
                fill(0, settings.tone.firstHz)
                fill(toneSamples + gap, settings.tone.secondHz)
                val attributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                val output = AudioTrack.Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(rate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(samples.size * 2)
                    .build()
                track = output
                val written = output.write(samples, 0, samples.size)
                check(written == samples.size) { "PCM write: $written / ${samples.size}" }
                val volumeResult = output.setVolume(settings.volume / 100f)
                val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                manager = audioManager
                val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attributes)
                    .setOnAudioFocusChangeListener({ change ->
                        if (change < 0) focusLost.set(true)
                    }, Handler(Looper.getMainLooper()))
                    .build()
                focus = request
                val focusResult = audioManager.requestAudioFocus(request)
                focusGranted = focusResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                DiagnosticLog.event("OVERSPEED_AUDIO_FOCUS", "source=$source result=$focusResult")
                if (!focusGranted || focusLost.get()) {
                    DiagnosticLog.event("OVERSPEED_AUDIO_SKIPPED", "source=$source reason=audio_focus")
                    return@execute
                }
                output.play()
                Thread.sleep(75)
                DiagnosticLog.event("OVERSPEED_AUDIO_START", "source=$source state=${output.state} playState=${output.playState} routeType=${output.routedDevice?.type ?: -1} head=${output.playbackHeadPosition} volumeResult=$volumeResult")
                var remaining = 425L
                while (remaining > 0 && !focusLost.get()) {
                    val delay = minOf(remaining, 50L)
                    Thread.sleep(delay)
                    remaining -= delay
                }
                if (focusLost.get()) {
                    output.pause()
                    DiagnosticLog.event("OVERSPEED_AUDIO_SKIPPED", "source=$source reason=focus_lost")
                }
                DiagnosticLog.event("OVERSPEED_AUDIO_RESULT", "source=$source head=${output.playbackHeadPosition} expectedFrames=${samples.size} routeType=${output.routedDevice?.type ?: -1}")
            } catch (e: Exception) {
                DiagnosticLog.event("OVERSPEED_AUDIO_ERROR", "source=$source type=${e.javaClass.simpleName} reason=${e.message ?: "unknown"}")
            } finally {
                try {
                    track?.release()
                } finally {
                    try {
                        if (focusGranted) focus?.let { manager?.abandonAudioFocusRequest(it) }
                    } finally {
                        playing.set(false)
                    }
                }
            }
        }
    }
}
