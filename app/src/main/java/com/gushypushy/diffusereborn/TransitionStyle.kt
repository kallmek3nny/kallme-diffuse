package com.gushypushy.diffusereborn

/**
 * GPU-native track-change transition animations evaluated inside the AGSL shaders only while a
 * crossfade is active (zero steady-state GPU cost).
 */
enum class TransitionStyle(
    val prefValue: String,
    val shortLabel: String,
    val shaderMode: Float
) {
    CROSSFADE("Crossfade", "Crossfade", 0f),
    LIQUID_DISSOLVE("Liquid Dissolve", "Liquid", 1f),
    RADIAL_WIPE("Radial Wipe", "Radial", 2f),
    CURTAIN_SWEEP("Curtain Sweep", "Curtain", 3f);

    companion object {
        const val PREF_KEY = "transition_style"

        fun fromPreference(value: String?): TransitionStyle {
            if (value.isNullOrBlank()) return CROSSFADE
            val trimmed = value.trim()
            return entries.firstOrNull {
                it.prefValue.equals(trimmed, ignoreCase = true) ||
                    it.shortLabel.equals(trimmed, ignoreCase = true) ||
                    it.name.equals(trimmed, ignoreCase = true)
            } ?: CROSSFADE
        }
    }
}
