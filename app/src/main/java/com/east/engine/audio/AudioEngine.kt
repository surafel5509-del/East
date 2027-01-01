package com.east.engine.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * EAST audio: synthesized sources through AudioTrack.
 * One-shot tones (Lua Audio.PlayTone) and looping sources (AudioDef components)
 * with distance attenuation for spatial sources. Restart-safe: stopAll() releases everything.
 */
class AudioEngine {
    private val sampleRate = 44100
    private val loops = HashMap<String, LoopSource>()

    private fun waveValue(wave: String, phase: Double, rnd: Random): Float = when (wave) {
        "square" -> if (sin(phase) >= 0) 0.6f else -0.6f
        "noise" -> rnd.nextFloat() * 2f - 1f
        else -> sin(phase).toFloat()
    }

    fun playTone(freq: Float, durSec: Float, volume: Float = 0.5f, wave: String = "sine") {
        try {
            val dur = durSec.coerceIn(0.05f, 3f)
            val count = (sampleRate * dur).toInt()
            val buffer = ShortArray(count)
            val rnd = Random(System.nanoTime())
            for (i in 0 until count) {
                val t = i.toDouble() / sampleRate
                val env = (1.0 - i.toDouble() / count).coerceIn(0.0, 1.0)
                buffer[i] = (waveValue(wave, 2 * PI * freq * t, rnd) * volume * env * 32767).toInt().coerceIn(-32767, 32767).toShort()
            }
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(buffer.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(buffer, 0, buffer.size)
            track.play()
            Thread {
                Thread.sleep((durSec * 1000).toLong() + 150)
                try { track.stop() } catch (_: Exception) {}
                try { track.release() } catch (_: Exception) {}
            }.start()
        } catch (_: Exception) { /* audio is best-effort on device */ }
    }

    class LoopSource(val freq: Float, val wave: String) {
        private var track: AudioTrack? = null
        private var thread: Thread? = null
        @Volatile var running = false
        @Volatile var gain: Float = 0.5f

        fun start(sampleRate: Int) {
            try {
                val minBuf = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val t = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(maxOf(minBuf, 8192))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                track = t
                val rnd = Random(System.nanoTime() + freq.toLong())
                running = true
                thread = Thread {
                    val chunk = ShortArray(1024)
                    var idx = 0
                    var phase = 0.0
                    val step = 2 * PI * freq / sampleRate
                    try {
                        t.play()
                        while (running) {
                            for (i in chunk.indices) {
                                phase += step
                                val v = when (wave) {
                                    "square" -> if (sin(phase) >= 0) 0.5f else -0.5f
                                    "noise" -> (rnd.nextFloat() * 2f - 1f) * 0.4f
                                    else -> sin(phase).toFloat() * 0.7f
                                }
                                chunk[i] = (v * gain * 32767).toInt().coerceIn(-32767, 32767).toShort()
                                idx++
                            }
                            t.write(chunk, 0, chunk.size)
                        }
                    } catch (_: Exception) {}
                }
                thread?.start()
            } catch (_: Exception) {}
        }

        fun stop() {
            running = false
            try { thread?.join(300) } catch (_: Exception) {}
            try { track?.stop() } catch (_: Exception) {}
            try { track?.release() } catch (_: Exception) {}
            track = null; thread = null
        }
    }

    fun startLoop(id: String, freq: Float, wave: String, volume: Float) {
        stopLoop(id)
        val src = LoopSource(freq, wave)
        src.gain = volume
        src.start(sampleRate)
        loops[id] = src
    }

    fun setLoopGain(id: String, gain: Float) { loops[id]?.gain = gain.coerceIn(0f, 1f) }
    fun stopLoop(id: String) { loops.remove(id)?.stop() }
    fun stopAll() { loops.values.forEach { it.stop() }; loops.clear() }
}
