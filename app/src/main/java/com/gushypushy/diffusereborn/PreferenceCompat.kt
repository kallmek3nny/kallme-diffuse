package com.gushypushy.diffusereborn

import android.content.SharedPreferences
import kotlin.math.roundToInt

/**
 * Reads preferences defensively across old Diffuse builds with zero HashMap allocations on the
 * fast path (`getInt` / `getBoolean` directly, falling back to `all[key]` only if a legacy key
 * triggers [ClassCastException]).
 */
fun SharedPreferences.getIntCompat(key: String, defaultValue: Int): Int {
    try {
        return getInt(key, defaultValue)
    } catch (_: ClassCastException) {
        val raw = all[key] ?: return defaultValue
        val value = when (raw) {
            is Int -> return raw
            is Long -> raw.toInt()
            is Float -> raw.roundToInt()
            is Double -> raw.roundToInt()
            is Number -> raw.toInt()
            is String -> raw.toFloatOrNull()?.roundToInt() ?: defaultValue
            is Boolean -> if (raw) 1 else 0
            else -> defaultValue
        }
        edit().putInt(key, value).apply()
        return value
    }
}

fun SharedPreferences.getBooleanCompat(key: String, defaultValue: Boolean): Boolean {
    try {
        return getBoolean(key, defaultValue)
    } catch (_: ClassCastException) {
        val raw = all[key] ?: return defaultValue
        val value = when (raw) {
            is Boolean -> return raw
            is Number -> raw.toDouble() != 0.0
            is String -> when (raw.trim().lowercase()) {
                "true", "1", "yes", "on" -> true
                "false", "0", "no", "off" -> false
                else -> defaultValue
            }
            else -> defaultValue
        }
        edit().putBoolean(key, value).apply()
        return value
    }
}
