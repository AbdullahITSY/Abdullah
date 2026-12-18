package com.misterdownloadmanager.android.ui.player

/**
 * Software DSP EQ presets matching the VDM Web Player identically.
 * Bands: [60Hz, 230Hz, 910Hz, 3.6kHz, 14kHz] in dB (-12..+12).
 */
enum class EqPreset(val displayName: String, val gainsDb: FloatArray) {
    BALANCED("Balanced", floatArrayOf(0f, 0f, 0f, 0f, 0f)),
    BASS_BOOST("Bass Boost", floatArrayOf(7f, 4f, 0f, 0f, 1f)),
    SMOOTH("Smooth", floatArrayOf(2f, 1f, 0f, 1f, 2f)),
    DYNAMIC("Dynamic", floatArrayOf(5f, 2f, -1f, 3f, 5f)),
    CLEAR("Clear", floatArrayOf(-2f, 0f, 4f, 5f, 2f)),
    TREBLE_BOOST("Treble Boost", floatArrayOf(-1f, 0f, 1f, 4f, 7f)),
    CUSTOM("Custom", floatArrayOf(0f, 0f, 0f, 0f, 0f)),
}

/**
 * 100% Software Dolby Atmos spatial DSP profiles (no OEM/system Atmos APIs).
 */
enum class AtmosProfile(
    val displayName: String,
    val stereoWidth: Float,
    val wetMix: Float,
    val delayMs: Float,
    val compressionDrive: Float,
) {
    MOVIES("Movies", stereoWidth = 1.48f, wetMix = 0.24f, delayMs = 22f, compressionDrive = 1.15f),
    MUSIC("Music", stereoWidth = 1.32f, wetMix = 0.16f, delayMs = 16f, compressionDrive = 1.05f),
    VOICE("Voice", stereoWidth = 0.85f, wetMix = 0.06f, delayMs = 10f, compressionDrive = 1.25f),
    DYNAMIC("Dynamic", stereoWidth = 1.62f, wetMix = 0.28f, delayMs = 26f, compressionDrive = 1.20f),
}

data class AudioDspState(
    val eqPreset: EqPreset = EqPreset.BALANCED,
    val eqBandsDb: List<Float> = listOf(0f, 0f, 0f, 0f, 0f),
    val atmosEnabled: Boolean = true,
    val atmosProfile: AtmosProfile = AtmosProfile.MOVIES,
    val volumeBoostPercent: Int = 100,
) {
    companion object {
        val BAND_FREQS_HZ = floatArrayOf(60f, 230f, 910f, 3600f, 14000f)
        val BAND_LABELS = listOf("60Hz", "230Hz", "910Hz", "3.6kHz", "14kHz")
        const val MIN_DB = -12f
        const val MAX_DB = 12f
        const val MIN_VOLUME_PERCENT = 0
        const val MAX_VOLUME_PERCENT = 200
    }
}
