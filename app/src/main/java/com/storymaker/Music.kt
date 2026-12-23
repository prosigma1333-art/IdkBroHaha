package com.storymaker

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Mono 16-bit music. [crossfade] is how many samples overlap each time it repeats. */
class Song(val samples: ShortArray, val crossfade: Int)

private fun toShorts(bytes: ByteArray, offset: Int = 0): ShortArray {
    val buffer = ByteBuffer.wrap(bytes, offset, bytes.size - offset).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    return ShortArray(buffer.remaining()).also { buffer.get(it) }
}

/** The bundled theme is already a seamless loop at the voice's sample rate (24 kHz). */
fun builtInSong(context: Context): Song =
    Song(toShorts(context.assets.open("theme.wav").use { it.readBytes() }, 44), 0)

/** Decodes the person's own audio file to mono at [rate]. Reads at most the first 10 minutes. */
fun loadSong(context: Context, uri: Uri, rate: Int): Song {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        extractor.setDataSource(context, uri, null)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: error("That file has no audio")
        val format = extractor.getTrackFormat(track)
        extractor.selectTrack(track)
        codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(format, null, null, 0)
        codec.start()

        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var sourceRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val mono = ByteArrayOutputStream()
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        while (!outputDone && mono.size() / 2 < sourceRate * 600) {
            if (!inputDone) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val size = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(i, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val o = codec.dequeueOutputBuffer(info, 10_000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val out = codec.outputFormat
                channels = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                sourceRate = out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                if (out.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                    check(out.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT) {
                        "That audio format isn't supported, try an MP3"
                    }
                }
            } else if (o >= 0) {
                val buffer = codec.getOutputBuffer(o)!!
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                val pcm = buffer.order(ByteOrder.nativeOrder()).asShortBuffer()
                while (pcm.remaining() >= channels) {
                    var sum = 0
                    repeat(channels) { sum += pcm.get() }
                    val s = sum / channels
                    mono.write(s and 0xff)
                    mono.write((s shr 8) and 0xff)
                }
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
            }
        }

        val source = toShorts(mono.toByteArray())
        require(source.size > sourceRate) { "Pick a song longer than one second" }
        val resampled = ShortArray((source.size.toLong() * rate / sourceRate).toInt()) { i ->
            val at = i.toDouble() * sourceRate / rate
            val a = at.toInt().coerceAtMost(source.lastIndex)
            val b = (a + 1).coerceAtMost(source.lastIndex)
            (source[a] + (source[b] - source[a]) * (at - a)).toInt().toShort()
        }
        return Song(resampled, minOf(rate * 2, resampled.size / 4))
    } finally {
        codec?.release()
        extractor.release()
    }
}

/**
 * Writes [out]: the narration with the song under it, looped to the full length.
 * [volume] 1.0 is the normal background level, 0 is silent, 2.0 is twice as loud.
 */
fun addMusic(narration: File, out: File, song: Song, volume: Double, rate: Int = 24_000) {
    val bytes = narration.readBytes()
    val voice = toShorts(bytes, 44)
    val music = song.samples
    val fade = song.crossfade
    val period = music.size - fade

    var energy = 0.0
    for (s in music) energy += s.toDouble() * s
    val rms = sqrt(energy / music.size)
    val gain = volume * if (rms > 0) minOf(1.0, 1500.0 / rms) else 0.0 // evens out loud and quiet songs

    val mixed = ByteBuffer.allocate(voice.size * 2).order(ByteOrder.LITTLE_ENDIAN)
    for (i in voice.indices) {
        val k = i % period
        var m = music[k].toDouble()
        if (i >= period && k < fade) {
            val x = k.toDouble() / fade * PI / 2
            m = m * sin(x) + music[period + k] * cos(x) // equal-power crossfade over the loop point
        }
        // Fade in at the start, out at the end.
        val edge = minOf(1.0, i.toDouble() / (rate / 2), (voice.size - i).toDouble() / (rate * 3 / 2))
        mixed.putShort((voice[i] + m * gain * edge).toInt().coerceIn(-32768, 32767).toShort())
    }
    RandomAccessFile(out, "rw").use {
        it.setLength(0)
        it.write(bytes, 0, 44) // same WAV header as the narration
        it.write(mixed.array())
    }
}
