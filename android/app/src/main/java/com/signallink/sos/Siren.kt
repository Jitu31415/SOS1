package com.signallink.sos

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Three loud beeps every eight seconds, on the alarm channel so silent mode does not mute them.
 * The gap is deliberate: rescuers stop and listen, and it leaves room to hear a voice reply.
 */
class Siren(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private var track: AudioTrack? = null
    private var volumeBefore = 0

    fun start() {
        if (track != null) return
        val samples = pattern()
        val created = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(samples.size * 2)
            .build()
        created.write(samples, 0, samples.size)
        created.setLoopPoints(0, samples.size, -1)
        volumeBefore = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        setVolume(audio.getStreamMaxVolume(AudioManager.STREAM_ALARM))
        created.play()
        track = created
    }

    fun stop() {
        val playing = track ?: return
        track = null
        playing.release()
        setVolume(volumeBefore)
    }

    private fun setVolume(level: Int) {
        try {
            audio.setStreamVolume(AudioManager.STREAM_ALARM, level, 0)
        } catch (_: SecurityException) {
            // Do Not Disturb can forbid this; the siren still plays at the current volume.
        }
    }

    private fun pattern(): ShortArray {
        val out = ShortArray(RATE * 8)
        val beep = RATE * 6 / 10
        val fade = RATE / 100
        for (n in 0 until 3) {
            val start = n * RATE
            for (i in 0 until beep) {
                val envelope = min(1.0, min(i, beep - i).toDouble() / fade)
                out[start + i] = (sin(2 * PI * TONE_HZ * i / RATE) * envelope * 32000).toInt().toShort()
            }
        }
        return out
    }

    private companion object {
        const val RATE = 22050
        const val TONE_HZ = 3000 // where small phone speakers are loudest and hearing is sharpest
    }
}
