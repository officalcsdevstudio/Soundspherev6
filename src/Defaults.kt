package com.soundsphere.eq

import android.content.SharedPreferences

/** The one-tap "Amplifier" sound used by the simple screen. */
object Defaults {
    private fun eq(vararg v: Int) = v.withIndex().associate { "eq${it.index}" to it.value }

    val amp: Map<String, Int> = eq(5, 4, 2, 0, -1, 0, 2, 3, 4, 4) + mapOf(
        "gain" to 4, "bass" to 55,
        "wdOn" to 1, "wdW" to 170, "wdD" to 30,
        "rev" to 4, "rvSize" to 70, "rvDamp" to 40, "rvMix" to 18,
        "ecOn" to 0, "d8" to 0
    )

    /** First launch only: start with the Amplifier sound, Auto muting and the Advanced engine. */
    fun ensure(sp: SharedPreferences) {
        if (sp.getInt("v4", 0) == 1) return
        val e = sp.edit()
        for ((k, v) in amp) e.putInt(k, v)
        e.putInt("mute", 4).putInt("engine", 1).putInt("v4", 1).apply()
    }
}
