package chat.estuary.media

import kotlin.math.abs

/**
 * Speeds speech up without raising its pitch, the way Sonic does (pitch-synchronous overlap-add):
 * it finds the voice's pitch period and drops whole periods, blending each cut so it doesn't
 * click. For apps that play voice notes themselves (the desktop); 16-bit samples, interleaved
 * when there are several [channels].
 */
class TimeStretch(sampleRate: Int, private val channels: Int) {

    /** How fast it plays: 1 passes samples through; above 1, faster at the same pitch. */
    var speed: Float = 1f

    // Voices from 65 Hz to 400 Hz.
    private val minPeriod = sampleRate / 400
    private val maxPeriod = sampleRate / 65

    // The pitch search looks at every `step`-th frame first (about 4 kHz), then refines.
    private val step = (sampleRate / 4000).coerceAtLeast(1)

    /** Input not yet turned into output, interleaved; [frames] of it are used. */
    private var input = ShortArray(maxPeriod * 4 * channels)
    private var frames = 0

    /** Frames to copy as they are after a blended period (speeds below 2). */
    private var copyLeft = 0

    /** Takes [samples] and returns what's ready to play; some input stays until there's enough. */
    fun process(samples: ShortArray): ShortArray {
        append(samples)
        val out = Output(channels)
        var position = 0
        while (true) {
            if (copyLeft > 0) {
                val n = minOf(copyLeft, frames - position)
                if (n <= 0) break
                out.copy(input, position, n)
                position += n
                copyLeft -= n
                continue
            }
            if (speed <= 1f) {
                out.copy(input, position, frames - position)
                position = frames
                break
            }
            if (frames - position < 2 * maxPeriod) break
            val period = pitchPeriod(position)
            val blended = if (speed >= 2f) {
                (period / (speed - 1f)).toInt().coerceAtLeast(1)
            } else {
                copyLeft = (period * (2f - speed) / (speed - 1f)).toInt()
                period
            }
            out.overlapAdd(input, position, position + period, blended)
            position += period + blended
        }
        drop(position)
        return out.toArray()
    }

    /** The rest of the input, as it is (at the end of the audio). */
    fun flush(): ShortArray {
        val rest = input.copyOf(frames * channels)
        frames = 0
        copyLeft = 0
        return rest
    }

    /** Forgets the input (after a seek). */
    fun reset() {
        frames = 0
        copyLeft = 0
    }

    private fun append(samples: ShortArray) {
        val needed = frames * channels + samples.size
        if (needed > input.size) input = input.copyOf(maxOf(needed, input.size * 2))
        samples.copyInto(input, frames * channels)
        frames += samples.size / channels
    }

    private fun drop(consumed: Int) {
        if (consumed == 0) return
        input.copyInto(input, 0, consumed * channels, frames * channels)
        frames -= consumed
    }

    /** The frame's value, the channels mixed. */
    private fun mono(frame: Int): Int {
        var sum = 0
        val base = frame * channels
        for (c in 0 until channels) sum += input[base + c]
        return sum / channels
    }

    /** The period (in frames) at which the audio from [start] best repeats itself. */
    private fun pitchPeriod(start: Int): Int {
        fun difference(period: Int, stride: Int): Long {
            var sum = 0L
            var i = 0
            while (i < period) {
                sum += abs(mono(start + i) - mono(start + i + period))
                i += stride
            }
            // Per frame compared, so long and short periods compare fairly.
            return sum * stride * 1000 / period
        }
        var best = minPeriod
        var bestDiff = Long.MAX_VALUE
        var period = minPeriod
        while (period <= maxPeriod) {
            val diff = difference(period, step)
            if (diff < bestDiff) {
                bestDiff = diff
                best = period
            }
            period += step
        }
        // Around the coarse best, every frame.
        var refined = best
        bestDiff = Long.MAX_VALUE
        for (p in (best - step).coerceAtLeast(minPeriod)..(best + step).coerceAtMost(maxPeriod)) {
            val diff = difference(p, 1)
            if (diff < bestDiff) {
                bestDiff = diff
                refined = p
            }
        }
        return refined
    }

    /** Output samples, grown as needed. */
    private class Output(private val channels: Int) {
        private var samples = ShortArray(4096)
        private var size = 0

        private fun ensure(more: Int) {
            if (size + more > samples.size) samples = samples.copyOf(maxOf(size + more, samples.size * 2))
        }

        fun copy(from: ShortArray, frame: Int, count: Int) {
            if (count <= 0) return
            ensure(count * channels)
            from.copyInto(samples, size, frame * channels, (frame + count) * channels)
            size += count * channels
        }

        /** [count] frames fading from [down] (frames from it) into [up]. */
        fun overlapAdd(from: ShortArray, down: Int, up: Int, count: Int) {
            ensure(count * channels)
            for (t in 0 until count) {
                for (c in 0 until channels) {
                    val a = from[(down + t) * channels + c]
                    val b = from[(up + t) * channels + c]
                    samples[size++] = ((a * (count - t) + b * t) / count).toShort()
                }
            }
        }

        fun toArray(): ShortArray = samples.copyOf(size)
    }
}
