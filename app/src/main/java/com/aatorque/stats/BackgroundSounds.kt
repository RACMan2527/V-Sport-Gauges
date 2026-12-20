package com.aatorque.stats

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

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

    fun play(context: Context, healthy: Boolean, test: Boolean, source: String = "pid_monitor") {
        val app = context.applicationContext
        val detail = "healthy=$healthy test=$test source=$source"
        fun report(kind: String, reason: String) {
            DiagnosticLog.event(kind, "$detail $reason")
            if (test) Handler(Looper.getMainLooper()).post {
                Toast.makeText(app, reason, Toast.LENGTH_LONG).show()
            }
        }
        DiagnosticLog.event("BACKGROUND_SOUND_REQUEST", detail)
        if (!test && !enabled(context)) {
            report("BACKGROUND_SOUND_SUPPRESSED", "reason=disabled")
            return
        }
        if (!busy.compareAndSet(false, true)) {
            report("BACKGROUND_SOUND_SUPPRESSED", "reason=playback_busy")
            return
        }
        worker.execute {
            var track: AudioTrack? = null
            try {
                val audio = app.getSystemService(AudioManager::class.java)
                val volume = audio.getStreamVolume(AudioManager.STREAM_NOTIFICATION)
                val notificationMuted = audio.isStreamMute(AudioManager.STREAM_NOTIFICATION)
                val systemVolume = audio.getStreamVolume(AudioManager.STREAM_SYSTEM)
                val systemMuted = audio.isStreamMute(AudioManager.STREAM_SYSTEM)
                val interruptionFilter = runCatching {
                    app.getSystemService(NotificationManager::class.java).currentInterruptionFilter
                }.getOrDefault(NotificationManager.INTERRUPTION_FILTER_UNKNOWN)
                val outputs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                DiagnosticLog.event("BACKGROUND_SOUND_AUDIO_STATE",
                    "$detail ringer=${audio.ringerMode} mode=${audio.mode} notificationVolume=$volume " +
                        "notificationMuted=$notificationMuted systemVolume=$systemVolume systemMuted=$systemMuted " +
                        "interruptionFilter=$interruptionFilter mediaVolume=${audio.getStreamVolume(AudioManager.STREAM_MUSIC)} " +
                        "devices=${outputs.joinToString(";") { "${it.id}:${it.type}" }}")
                if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) {
                    report("BACKGROUND_SOUND_SUPPRESSED", "reason=phone_silent_or_vibrate")
                    return@execute
                }
                if (audio.mode != AudioManager.MODE_NORMAL) {
                    report("BACKGROUND_SOUND_SUPPRESSED", "reason=audio_mode_${audio.mode}")
                    return@execute
                }
                if (volume == 0) {
                    report("BACKGROUND_SOUND_SUPPRESSED", "reason=notification_volume_zero")
                    return@execute
                }
                if (interruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE ||
                    interruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALARMS) {
                    report("BACKGROUND_SOUND_SUPPRESSED", "reason=do_not_disturb filter=$interruptionFilter")
                    return@execute
                }
                val channel = BackgroundSoundProfile.channel(volume, notificationMuted, systemVolume, systemMuted)
                if (channel == null) {
                    report("BACKGROUND_SOUND_SUPPRESSED", "reason=local_sound_streams_muted")
                    return@execute
                }
                val stream = if (channel == BackgroundSoundProfile.Channel.SYSTEM)
                    AudioManager.STREAM_SYSTEM else AudioManager.STREAM_NOTIFICATION
                val usage = if (channel == BackgroundSoundProfile.Channel.SYSTEM)
                    AudioAttributes.USAGE_ASSISTANCE_SONIFICATION else AudioAttributes.USAGE_NOTIFICATION_EVENT
                val speaker = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                if (speaker == null) {
                    report("BACKGROUND_SOUND_SUPPRESSED", "reason=no_builtin_speaker")
                    return@execute
                }
                val rate = BackgroundSoundProfile.SAMPLE_RATE
                val minBuffer = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT)
                if (minBuffer <= 0) {
                    report("BACKGROUND_SOUND_ERROR", "reason=min_buffer_$minBuffer")
                    return@execute
                }
                val buffer = maxOf(minBuffer, 3200)
                val t = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(usage)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(buffer).setTransferMode(AudioTrack.MODE_STREAM).build()
                track = t
                if (t.state != AudioTrack.STATE_INITIALIZED) {
                    report("BACKGROUND_SOUND_ERROR", "reason=track_not_initialized")
                    return@execute
                }
                if (!t.setPreferredDevice(speaker)) {
                    report("BACKGROUND_SOUND_SUPPRESSED", "reason=speaker_preference_rejected")
                    return@execute
                }
                if (t.setVolume(0f) != AudioTrack.SUCCESS) {
                    report("BACKGROUND_SOUND_ERROR", "reason=cannot_mute_track")
                    return@execute
                }
                // Prime the actual buffer, not a fixed 100 ms fragment. Android
                // may not start a streaming track until its start threshold is met.
                val silence = ShortArray(t.bufferSizeInFrames.coerceAtLeast(1))
                var written = 0
                val deadline = SystemClock.elapsedRealtime() + 1500L
                while (written < silence.size && SystemClock.elapsedRealtime() < deadline) {
                    val n = t.write(silence, written, silence.size - written, AudioTrack.WRITE_NON_BLOCKING)
                    if (n < 0) { report("BACKGROUND_SOUND_ERROR", "reason=prime_write_$n"); return@execute }
                    written += n
                    if (n == 0) Thread.sleep(10)
                }
                if (written != silence.size) {
                    report("BACKGROUND_SOUND_ERROR", "reason=prime_timeout frames=$written expected=${silence.size}")
                    return@execute
                }
                t.play()
                val routeDeadline = SystemClock.elapsedRealtime() + 1500L
                while (t.routedDevice?.id != speaker.id && SystemClock.elapsedRealtime() < routeDeadline) {
                    Thread.sleep(20)
                }
                fun onSpeaker() = t.routedDevice?.id == speaker.id
                if (!onSpeaker()) {
                    report("BACKGROUND_SOUND_SUPPRESSED", "reason=route_unverified actual=${t.routedDevice?.id} expected=${speaker.id}")
                    return@execute
                }
                DiagnosticLog.event("BACKGROUND_SOUND_ROUTE",
                    "$detail channel=$channel usage=$usage routedDevice=${t.routedDevice?.id} " +
                        "streamVolume=${audio.getStreamVolume(stream)} streamMuted=${audio.isStreamMute(stream)}")
                if (audio.isStreamMute(stream) || audio.getStreamVolume(stream) == 0 ||
                    audio.ringerMode != AudioManager.RINGER_MODE_NORMAL || audio.mode != AudioManager.MODE_NORMAL) {
                    report("BACKGROUND_SOUND_SUPPRESSED", "reason=local_stream_or_audio_state_changed channel=$channel")
                    return@execute
                }
                if (t.setVolume(1f) != AudioTrack.SUCCESS) {
                    report("BACKGROUND_SOUND_ERROR", "reason=volume_set_failed")
                    return@execute
                }
                val tone = BackgroundSoundProfile.pcm(healthy)
                var offset = 0
                val writeDeadline = SystemClock.elapsedRealtime() + 2500L
                while (offset < tone.size && SystemClock.elapsedRealtime() < writeDeadline) {
                    if (!onSpeaker()) {
                        t.setVolume(0f)
                        report("BACKGROUND_SOUND_SUPPRESSED", "reason=route_changed")
                        return@execute
                    }
                    val n = t.write(tone, offset, minOf(160, tone.size - offset), AudioTrack.WRITE_NON_BLOCKING)
                    if (n < 0) { report("BACKGROUND_SOUND_ERROR", "reason=tone_write_$n"); return@execute }
                    offset += n
                    if (n == 0) Thread.sleep(10)
                }
                if (offset != tone.size) {
                    report("BACKGROUND_SOUND_ERROR", "reason=tone_write_timeout frames=$offset")
                    return@execute
                }
                val target = written.toLong() + tone.size
                val finishDeadline = SystemClock.elapsedRealtime() + 2500L
                while ((t.playbackHeadPosition.toLong() and 0xffffffffL) < target &&
                    SystemClock.elapsedRealtime() < finishDeadline) {
                    if (!onSpeaker()) {
                        t.setVolume(0f)
                        report("BACKGROUND_SOUND_SUPPRESSED", "reason=route_changed_during_drain")
                        return@execute
                    }
                    Thread.sleep(10)
                }
                if ((t.playbackHeadPosition.toLong() and 0xffffffffL) < target) {
                    report("BACKGROUND_SOUND_ERROR", "reason=playback_timeout")
                    return@execute
                }
                report("BACKGROUND_SOUND", "PCM playback completed; routedDevice=${t.routedDevice?.id} " +
                    "channel=$channel usage=$usage streamVolume=${audio.getStreamVolume(stream)} " +
                    "streamMuted=${audio.isStreamMute(stream)} audibility=unverified")
            } catch (e: Exception) {
                report("BACKGROUND_SOUND_ERROR", "reason=${e.javaClass.simpleName} ${e.message}")
            } finally {
                runCatching { track?.setVolume(0f) }
                runCatching { track?.pause() }
                runCatching { track?.flush() }
                runCatching { track?.release() }
                busy.set(false)
            }
        }
    }
}
