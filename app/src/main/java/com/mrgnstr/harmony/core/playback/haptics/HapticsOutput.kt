package com.mrgnstr.harmony.core.playback.haptics

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Where the music is heard, for the haptics delay. Bluetooth headphones buffer well past the latency the system reports (the
 * 11T's A2DP timestamps leave it out), so each one gets its own delay, set by ear in the haptics sheet.
 */
data class HapticsOutput(val key: String, val label: String, val bluetooth: Boolean) {
    /** Before the slider has been touched for this output. */
    val defaultDelayMs: Int get() = if (bluetooth) 200 else 0
}

private val BluetoothTypes = setOf(
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_HEARING_AID,
    26 /* TYPE_BLE_HEADSET */, 27 /* TYPE_BLE_SPEAKER */, 30, /* TYPE_BLE_BROADCAST */
)

/** Media goes to a connected Bluetooth output when there is one (unless picked otherwise, which this ignores). */
fun currentHapticsOutput(context: Context): HapticsOutput {
    val audio = context.getSystemService(AudioManager::class.java)
    val bt = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type in BluetoothTypes }
    return if (bt != null) HapticsOutput("bt:${bt.productName}", bt.productName.toString(), true)
    else HapticsOutput("local", "phone", false)
}

fun hapticsOutputFlow(context: Context): Flow<HapticsOutput> = callbackFlow {
    val audio = context.getSystemService(AudioManager::class.java)
    val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) { trySend(currentHapticsOutput(context)) }
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) { trySend(currentHapticsOutput(context)) }
    }
    trySend(currentHapticsOutput(context))
    audio.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
    awaitClose { audio.unregisterAudioDeviceCallback(callback) }
}.distinctUntilChanged()

/** The stored delays, "key=ms" joined by newlines (keys are device names, which may hold anything but a newline). */
fun decodeHapticDelays(s: String?): Map<String, Int> =
    s.orEmpty().lines().mapNotNull { line -> line.lastIndexOf('=').takeIf { it > 0 }?.let { line.substring(0, it) to (line.substring(it + 1).toIntOrNull() ?: return@mapNotNull null) } }.toMap()

fun encodeHapticDelays(m: Map<String, Int>): String = m.entries.joinToString("\n") { "${it.key.replace("\n", " ")}=${it.value}" }
