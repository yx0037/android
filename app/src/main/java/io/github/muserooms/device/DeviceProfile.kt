package io.github.muserooms.device

import android.os.Build

/**
 * What is tuned for one model of device. What a model leaves out is as on every other one, so the rest of the app
 * asks for a value here and never for the model.
 */
internal data class DeviceProfile(
    val screen: ScreenTuning = ScreenTuning(),
    val mic: MicTuning = MicTuning(),
    val voice: VoiceTuning = VoiceTuning(),
) {
    companion object {
        /** By the code name Android has for the model (`ro.product.device`). Only values that were tried on that model. */
        private val MODELS = mapOf(
            // Echo Show 8, 2nd generation, on LineageOS 18.1.
            "athena" to DeviceProfile(
                // The usual way to the microphone garbled test tones there; 48 kHz stereo did not.
                mic = MicTuning(stereo = StereoMicTuning(right = true, mostGain = 10.0)),
                // Its call volume has 5 steps to the music's 30: following the music, the lowest became the third.
                voice = VoiceTuning(keepsCallVolume = true, percent = 25),
            ),
            // Xiaomi Mi 5X on crDroid 7.4: the usual way hears speech at rms 3-18 (best score 0.08);
            // plain digital gain up to 16x only woke it now and then, so try unprocessed stereo.
            "tiffany" to DeviceProfile(
                mic = MicTuning(stereo = StereoMicTuning(right = true, mostGain = 10.0)),
            ),
        )

        fun of(codeName: String?): DeviceProfile = MODELS[codeName?.lowercase()] ?: DeviceProfile()

        /** This device's. */
        val current: DeviceProfile by lazy { of(Build.DEVICE) }
    }
}

/** How the screen is drawn. */
internal data class ScreenTuning(
    /** The size of texts, buttons and cards; less than 1 makes them smaller and leaves more room. */
    val size: Float = 1f,
    /** The brightness of the panel while Muse rests. */
    val restPercent: Int = 10,
) {
    init {
        // Larger, what was drawn for the smallest screen would not fit.
        require(size in 0.5f..1f && restPercent in 1..100)
    }
}

/** How the microphone is opened. */
internal data class MicTuning(
    /** Opened in stereo, unprocessed, for one of its channels; null opens it the usual way. */
    val stereo: StereoMicTuning? = null,
    /** How many times louder each frame is made before it is heard; 1 leaves it as opened. */
    val gain: Double = 1.0,
)

internal data class StereoMicTuning(
    /** The right channel is the one to hear, else the left. */
    val right: Boolean,
    /** Unprocessed sound is quiet: how many times louder it is made, at most. */
    val mostGain: Double,
)

/** How Muse's voice is played. */
internal data class VoiceTuning(
    /** Android's call volume stays as it was set by hand while Muse talks. Phone calls still have a volume of their own. */
    val keepsCallVolume: Boolean = false,
    /** How loud Muse's voice is, in percent of the loudness that fits the music. */
    val percent: Int = 100,
) {
    // Above 100 loud speech would be cut off.
    init { require(percent in 1..100) }
}
