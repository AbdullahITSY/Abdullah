package com.misterdownloadmanager.android.ui.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/**
 * 100% Software DSP Audio Processor for Media3 ExoPlayer.
 *
 * Processing graph (identical to the VDM Web Player):
 *   PCM16 / Float32 Input
 *     -> 5-Band Biquad EQ (60Hz lowshelf, 230/910/3600Hz peaking, 14kHz highshelf)
 *     -> Software Dolby Atmos stage (Mid/Side stereo widening + early-reflection micro-delay)
 *     -> Volume Boost (0%–200%)
 *     -> Soft-clipping `tanh()` brickwall limiter
 */
@OptIn(UnstableApi::class)
class VdmAudioDspProcessor : BaseAudioProcessor() {

    private class Biquad {
        @Volatile var b0 = 1f
        @Volatile var b1 = 0f
        @Volatile var b2 = 0f
        @Volatile var a1 = 0f
        @Volatile var a2 = 0f

        var x1 = 0f; var x2 = 0f; var y1 = 0f; var y2 = 0f

        fun resetState() {
            x1 = 0f; x2 = 0f; y1 = 0f; y2 = 0f
        }

        fun process(x: Float): Float {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x
            y2 = y1; y1 = y
            return y
        }

        fun configureLowShelf(sampleRate: Float, freqHz: Float, gainDb: Float) {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * freqHz / sampleRate
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val alpha = sinW0 / 2.0 * kotlin.math.sqrt(2.0)
            val twoSqrtAAlpha = 2.0 * kotlin.math.sqrt(a) * alpha
            val a0 = (a + 1) + (a - 1) * cosW0 + twoSqrtAAlpha
            b0 = ((a * ((a + 1) - (a - 1) * cosW0 + twoSqrtAAlpha)) / a0).toFloat()
            b1 = ((2 * a * ((a - 1) - (a + 1) * cosW0)) / a0).toFloat()
            b2 = ((a * ((a + 1) - (a - 1) * cosW0 - twoSqrtAAlpha)) / a0).toFloat()
            a1 = ((-2 * ((a - 1) + (a + 1) * cosW0)) / a0).toFloat()
            a2 = (((a + 1) + (a - 1) * cosW0 - twoSqrtAAlpha) / a0).toFloat()
        }

        fun configureHighShelf(sampleRate: Float, freqHz: Float, gainDb: Float) {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * freqHz / sampleRate
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val alpha = sinW0 / 2.0 * kotlin.math.sqrt(2.0)
            val twoSqrtAAlpha = 2.0 * kotlin.math.sqrt(a) * alpha
            val a0 = (a + 1) - (a - 1) * cosW0 + twoSqrtAAlpha
            b0 = ((a * ((a + 1) + (a - 1) * cosW0 + twoSqrtAAlpha)) / a0).toFloat()
            b1 = ((-2 * a * ((a - 1) + (a + 1) * cosW0)) / a0).toFloat()
            b2 = ((a * ((a + 1) + (a - 1) * cosW0 - twoSqrtAAlpha)) / a0).toFloat()
            a1 = ((2 * ((a - 1) - (a + 1) * cosW0)) / a0).toFloat()
            a2 = (((a + 1) - (a - 1) * cosW0 - twoSqrtAAlpha) / a0).toFloat()
        }

        fun configurePeaking(sampleRate: Float, freqHz: Float, gainDb: Float, q: Float = 1.15f) {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * freqHz / sampleRate
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * q)
            val a0 = 1.0 + alpha / a
            b0 = ((1.0 + alpha * a) / a0).toFloat()
            b1 = ((-2.0 * cosW0) / a0).toFloat()
            b2 = ((1.0 - alpha * a) / a0).toFloat()
            a1 = ((-2.0 * cosW0) / a0).toFloat()
            a2 = ((1.0 - alpha / a) / a0).toFloat()
        }
    }

    @Volatile
    private var currentState: AudioDspState = AudioDspState()

    @Volatile
    private var activeSampleRate: Float = 48_000f

    private val leftFilters = Array(5) { Biquad() }
    private val rightFilters = Array(5) { Biquad() }

    private var delayBufferL = FloatArray(2048)
    private var delayBufferR = FloatArray(2048)
    private var delayWritePos = 0

    init {
        recomputeCoefficients()
    }

    fun updateState(state: AudioDspState) {
        currentState = state.copy(
            eqBandsDb = state.eqBandsDb.take(5).map { it.coerceIn(AudioDspState.MIN_DB, AudioDspState.MAX_DB) }
                .let { if (it.size == 5) it else listOf(0f, 0f, 0f, 0f, 0f) },
            volumeBoostPercent = state.volumeBoostPercent.coerceIn(
                AudioDspState.MIN_VOLUME_PERCENT,
                AudioDspState.MAX_VOLUME_PERCENT,
            ),
        )
        recomputeCoefficients()
    }

    fun getState(): AudioDspState = currentState

    private fun recomputeCoefficients() {
        val sr = activeSampleRate.coerceAtLeast(8000f)
        val gains = currentState.eqBandsDb
        val freqs = AudioDspState.BAND_FREQS_HZ
        for (i in 0 until 5) {
            val freq = freqs[i].coerceAtMost(sr * 0.45f)
            val db = gains.getOrElse(i) { 0f }
            when (i) {
                0 -> {
                    leftFilters[i].configureLowShelf(sr, freq, db)
                    rightFilters[i].configureLowShelf(sr, freq, db)
                }
                4 -> {
                    leftFilters[i].configureHighShelf(sr, freq, db)
                    rightFilters[i].configureHighShelf(sr, freq, db)
                }
                else -> {
                    leftFilters[i].configurePeaking(sr, freq, db)
                    rightFilters[i].configurePeaking(sr, freq, db)
                }
            }
        }
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val enc = inputAudioFormat.encoding
        if (enc != C.ENCODING_PCM_16BIT && enc != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        activeSampleRate = inputAudioFormat.sampleRate.toFloat().coerceAtLeast(8000f)
        val maxDelaySamples = ((activeSampleRate * 0.05f).toInt()).coerceAtLeast(512)
        if (delayBufferL.size != maxDelaySamples) {
            delayBufferL = FloatArray(maxDelaySamples)
            delayBufferR = FloatArray(maxDelaySamples)
            delayWritePos = 0
        }
        recomputeCoefficients()
        return inputAudioFormat
    }

    override fun onFlush() {
        leftFilters.forEach { it.resetState() }
        rightFilters.forEach { it.resetState() }
        delayBufferL.fill(0f)
        delayBufferR.fill(0f)
        delayWritePos = 0
    }

    override fun onReset() {
        onFlush()
    }

    /**
     * Pure stereo sample processor exposed for unit testing of EQ, Atmos widening, and
     * `tanh()` brickwall limiting under 200% boost.
     */
    fun processStereoSample(inL: Float, inR: Float): Pair<Float, Float> {
        var l = inL
        var r = inR
        for (i in 0 until 5) {
            l = leftFilters[i].process(l)
            r = rightFilters[i].process(r)
        }

        val st = currentState
        if (st.atmosEnabled) {
            val profile = st.atmosProfile
            val mid = (l + r) * 0.5f
            val side = (l - r) * 0.5f * profile.stereoWidth
            val wideL = mid + side
            val wideR = mid - side

            val delaySamples = ((activeSampleRate * profile.delayMs) / 1000f).toInt()
                .coerceIn(1, delayBufferL.size - 1)
            val readIdx = (delayWritePos - delaySamples + delayBufferL.size) % delayBufferL.size
            val delayedL = delayBufferL[readIdx]
            val delayedR = delayBufferR[readIdx]

            delayBufferL[delayWritePos] = wideL + delayedR * 0.12f
            delayBufferR[delayWritePos] = wideR + delayedL * 0.12f
            delayWritePos = (delayWritePos + 1) % delayBufferL.size

            val dry = 1f - profile.wetMix * 0.45f
            val wet = profile.wetMix
            l = (wideL * dry + delayedL * wet) * profile.compressionDrive
            r = (wideR * dry + delayedR * wet) * profile.compressionDrive
        }

        val boostLinear = st.volumeBoostPercent / 100f
        l = softLimitTanh(l * boostLinear)
        r = softLimitTanh(r * boostLinear)
        return l to r
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val format = inputAudioFormat
        val channels = format.channelCount.coerceAtLeast(1)
        val out = replaceOutputBuffer(remaining).order(ByteOrder.nativeOrder())

        when (format.encoding) {
            C.ENCODING_PCM_16BIT -> {
                if (channels == 2) {
                    while (inputBuffer.remaining() >= 4) {
                        val l = inputBuffer.short / 32768f
                        val r = inputBuffer.short / 32768f
                        val (ol, or) = processStereoSample(l, r)
                        out.putShort((ol * 32767f).toInt().coerceIn(-32768, 32767).toShort())
                        out.putShort((or * 32767f).toInt().coerceIn(-32768, 32767).toShort())
                    }
                } else {
                    while (inputBuffer.remaining() >= 2) {
                        val s = inputBuffer.short / 32768f
                        val (ol, _) = processStereoSample(s, s)
                        out.putShort((ol * 32767f).toInt().coerceIn(-32768, 32767).toShort())
                    }
                }
            }

            C.ENCODING_PCM_FLOAT -> {
                if (channels == 2) {
                    while (inputBuffer.remaining() >= 8) {
                        val l = inputBuffer.float
                        val r = inputBuffer.float
                        val (ol, or) = processStereoSample(l, r)
                        out.putFloat(ol)
                        out.putFloat(or)
                    }
                } else {
                    while (inputBuffer.remaining() >= 4) {
                        val s = inputBuffer.float
                        val (ol, _) = processStereoSample(s, s)
                        out.putFloat(ol)
                    }
                }
            }
        }
        out.flip()
    }

    companion object {
        /**
         * Smooth brickwall soft-clipper guaranteeing output remains strictly inside `[-0.99, 0.99]`
         * even with 200% boost + +12 dB EQ gain.
         */
        fun softLimitTanh(sample: Float): Float {
            if (!sample.isFinite()) return 0f
            return tanh(sample.toDouble()).toFloat().coerceIn(-0.99f, 0.99f)
        }
    }
}
