package com.aatorque.stats

/** Android AudioDeviceInfo.TYPE_BUILTIN_SPEAKER = 2. Reject remote submix,
 * Bluetooth SCO/A2DP, earpiece, unknown and a different device identifier. */
internal object OverspeedSpeakerRoutePolicy {
    private const val BUILTIN_SPEAKER = 2
    fun matches(preferredId: Int, actualId: Int?, actualType: Int?): Boolean =
        actualId == preferredId && actualType == BUILTIN_SPEAKER

    fun mayStart(preferredId: Int, actualId: Int?, actualType: Int?,
                 head: Int, silenceFrames: Int): Boolean =
        matches(preferredId, actualId, actualType) && head in 0 until silenceFrames
}
