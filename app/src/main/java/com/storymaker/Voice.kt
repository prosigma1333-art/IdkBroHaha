package com.storymaker

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class Caption(val startUs: Long, val endUs: Long, val text: String)
data class Narration(val wav: File, val captions: List<Caption>, val durationUs: Long)

private const val NAME = "kokoro-int8-en-v0_19"
private const val MODEL_URL =
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/$NAME.tar.bz2"

/** Downloads the Kokoro voice model once (about 100 MB) and returns its folder. */
fun ensureModel(context: Context, status: (String) -> Unit): File {
    val dir = File(context.filesDir, NAME)
    if (dir.exists()) return dir

    val archive = File(context.cacheDir, "$NAME.tar.bz2")
    val connection = URL(MODEL_URL).openConnection() as HttpURLConnection
    connection.connectTimeout = 30_000
    connection.readTimeout = 30_000
    check(connection.responseCode == 200) { "Voice download failed: ${connection.responseCode}" }
    val total = connection.contentLengthLong
    connection.inputStream.use { input ->
        archive.outputStream().use { output ->
            val buffer = ByteArray(64 * 1024)
            var done = 0L
            var shown = -1L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                output.write(buffer, 0, n)
                done += n
                val percent = if (total > 0) done * 100 / total else 0
                if (percent != shown) {
                    shown = percent
                    status("Downloading voice (one time): $percent%")
                }
            }
            check(total <= 0 || done == total) { "Voice download was cut off, try again" }
        }
    }

    status("Unpacking voice (can take a few minutes)…")
    val temp = File(context.filesDir, "unpack").apply { deleteRecursively(); mkdirs() }
    TarArchiveInputStream(BZip2CompressorInputStream(archive.inputStream().buffered())).use { tar ->
        while (true) {
            val entry = tar.nextEntry ?: break
            val out = File(temp, entry.name)
            require(out.canonicalPath.startsWith(temp.canonicalPath + File.separator))
            if (entry.isDirectory) {
                out.mkdirs()
            } else if (entry.isFile) {
                out.parentFile?.mkdirs()
                out.outputStream().use { tar.copyTo(it) }
            }
        }
    }
    check(File(temp, NAME).renameTo(dir)) { "Could not install the voice" }
    temp.deleteRecursively()
    archive.delete()
    return dir
}

/** Speaks one sentence at a time into a single WAV, recording when each one starts and ends. */
fun narrate(model: File, story: String, speaker: Int, out: File, status: (String) -> Unit): Narration {
    val parts = parseStory(story) // fails early on a mistyped tag
    val total = parts.count { it is Part.Line }
    require(total > 0) { "Write a story first" }

    val tts = OfflineTts(
        config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = File(model, "model.int8.onnx").path,
                    voices = File(model, "voices.bin").path,
                    tokens = File(model, "tokens.txt").path,
                    dataDir = File(model, "espeak-ng-data").path,
                ),
                numThreads = 4,
            )
        )
    )
    try {
        val rate = tts.sampleRate()
        val captions = mutableListOf<Caption>()
        var samples = 0L
        RandomAccessFile(out, "rw").use { wav ->
            wav.setLength(0)
            wav.write(ByteArray(44)) // header is filled in at the end
            var spoken = 0
            for (part in parts) {
                when (part) {
                    is Part.Silence -> {
                        val quiet = (part.seconds * rate).toInt()
                        wav.write(ByteArray(quiet * 2))
                        samples += quiet
                    }
                    is Part.Line -> {
                        status("Voicing sentence ${++spoken} of $total…")
                        val style = part.style
                        val audio = tts.generate(part.text, style.speaker ?: speaker, style.speed / style.pitch)
                        val voiced = shift(audio.samples, style.pitch)
                        val start = samples
                        val gap = (style.gap * rate).toInt()
                        val bytes = ByteBuffer.allocate((voiced.size + gap) * 2).order(ByteOrder.LITTLE_ENDIAN)
                        for (s in voiced) {
                            bytes.putShort((s * style.volume).coerceIn(-1f, 1f).times(32767).toInt().toShort())
                        }
                        wav.write(bytes.array())
                        samples += voiced.size + gap
                        captions += Caption(start * 1_000_000 / rate, samples * 1_000_000 / rate, part.text)
                    }
                }
            }
            val data = (samples * 2).toInt()
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray())
                .putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2)
                .putShort(2).putShort(16).put("data".toByteArray()).putInt(data)
            wav.seek(0)
            wav.write(header.array())
        }
        return Narration(out, captions, samples * 1_000_000 / rate)
    } finally {
        tts.release()
    }
}
