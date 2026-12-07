package com.mrgnstr.harmony.core.playback.haptics

import android.util.Log

/**
 * AAC's RichTap haptics engine, which some OEM builds (HyperOS on the Xiaomi 11T, vivo, OPPO, realme) carry in the framework as
 * `android.os.DynamicEffect` + `android.os.HapticPlayer`. Unlike the AOSP vibrator API on those phones it takes a frequency as
 * well as an intensity, as "HE" JSON patterns: continuous events (with curves) and transients, Intensity and Frequency 0-100.
 * Reached by reflection: it is not in the SDK. What the 11T's (HE v1 only) does, found by trial, not documented:
 * - a curve needs at least 4 points ("generate_disp_envelope_wav Invalid time param"), and only the first 4 are played;
 * - a pattern of more than [MAX_EVENTS] events plays nothing; back-to-back events play as one buzz;
 * - starting or stopping at full strength, or replacing a pattern while it plays, is felt as a tap.
 */
internal object RichTap {
    const val MAX_EVENTS = 16

    private val effectClass = runCatching { Class.forName("android.os.DynamicEffect") }.getOrNull()
    private val playerClass = runCatching { Class.forName("android.os.HapticPlayer") }.getOrNull()
    private val create = runCatching { effectClass!!.getMethod("create", String::class.java) }.getOrNull()
    private val constructor = runCatching { playerClass!!.getConstructor(effectClass) }.getOrNull()
    private val start = runCatching { playerClass!!.getMethod("start", Int::class.javaPrimitiveType) }.getOrNull()
    private val stop = runCatching { playerClass!!.getMethod("stop") }.getOrNull()

    val available: Boolean by lazy {
        val ok = create != null && constructor != null && start != null &&
            runCatching { playerClass!!.getMethod("isAvailable").invoke(null) as Boolean }
                .onFailure { Log.w("Haptics", "RichTap isAvailable failed", it) }.getOrDefault(false)
        Log.i("Haptics", "RichTap available: $ok")
        ok
    }

    private var player: Any? = null

    /** Plays [he] once, replacing what was playing. */
    fun play(he: String): Boolean = runCatching {
        val effect = create!!.invoke(null, he)
        val p = constructor!!.newInstance(effect)
        start!!.invoke(p, 1)
        player = p
        true
    }.onFailure { Log.w("Haptics", "RichTap play failed", it) }.getOrDefault(false)

    fun stop() {
        player?.let { p -> runCatching { stop?.invoke(p) } }
        player = null
    }
}
