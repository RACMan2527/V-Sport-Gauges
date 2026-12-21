package com.aatorque.stats

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.sin

/** Short independent guidance sound. No diagnostic-tone or polling dependency. */
internal object OverspeedAudio {
    private val playing = AtomicBoolean(false)
    private val worker = Executors.newSingleThreadExecutor()

    fun play(settings: OverspeedSettings) {
        if (settings.volume == 0 || !playing.compareAndSet(false, true)) return
        worker.execute {
            var track: AudioTrack? = null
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
                        samples[offset + i] = (sin(2 * PI * hz * i / rate) * envelope * 16000).toInt().toShort()
                    }
                }
                fill(0, settings.tone.firstHz)
                fill(toneSamples + gap, settings.tone.secondHz)
                val output = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(rate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(samples.size * 2)
                    .build()
                track = output
                check(output.write(samples, 0, samples.size) == samples.size)
                output.setVolume(settings.volume / 100f)
                output.play()
                Thread.sleep(500)
            } catch (e: Exception) {
                DiagnosticLog.event("OVERSPEED_AUDIO_ERROR", e.javaClass.simpleName)
            } finally {
                try { track?.release() } finally { playing.set(false) }
            }
        }
    }
}
