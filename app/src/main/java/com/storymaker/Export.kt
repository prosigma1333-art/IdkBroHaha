@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.storymaker

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val SEGMENT_MS = 15_000L
private const val SPEED = 5

private val fast = object : SpeedProvider {
    override fun getSpeed(timeUs: Long) = SPEED.toFloat()
    override fun getNextSpeedChangeTimeUs(timeUs: Long) = C.TIME_UNSET
}

private fun durationMs(context: Context, uri: Uri): Long {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, uri)
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
    } finally {
        retriever.release()
    }
}

/**
 * One video only: normal speed, whole picture, just muted. It repeats if the story is longer
 * and stops when the story ends.
 */
private fun singleVideo(uri: Uri, length: Long, totalMs: Long): List<EditedMediaItem> {
    // Scaling keeps the shape of the picture and lets the captions fit.
    val effects = Effects(emptyList(), listOf(Presentation.createForShortSide(720)))
    return (0 until totalMs step length).map { start ->
        val clip = MediaItem.ClippingConfiguration.Builder()
            .setEndPositionMs(minOf(length, totalMs - start))
            .build()
        EditedMediaItem.Builder(MediaItem.Builder().setUri(uri).setClippingConfiguration(clip).build())
            .setDurationUs(length * 1000)
            .setRemoveAudio(true)
            .setEffects(effects)
            .build()
    }
}

/**
 * With two or more videos, each background lasts 15 s on screen at 5x speed, so it uses 75 s of footage.
 * A shorter video loops to fill its 15 s. A video that comes round again continues where it left off.
 */
private fun backgroundItems(context: Context, clips: List<Uri>, totalMs: Long): List<EditedMediaItem> {
    val usable = clips.map { it to durationMs(context, it) }.filter { it.second >= 500 }
    require(usable.isNotEmpty()) { "Could not read those videos" }
    if (clips.size == 1) return singleVideo(usable[0].first, usable[0].second, totalMs)

    val offsets = LongArray(usable.size)
    val effects = Effects(
        emptyList(),
        listOf(
            FrameDropEffect.createDefaultFrameDropEffect(30f),
            Presentation.createForWidthAndHeight(720, 1280, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP),
        ),
    )
    val items = mutableListOf<EditedMediaItem>()
    var left = totalMs * SPEED // footage still needed
    var i = 0
    while (left > 0) {
        val index = i++ % usable.size
        val (uri, length) = usable[index]
        var slot = minOf(SEGMENT_MS * SPEED, left)
        left -= slot
        while (slot > 0) {
            if (length - offsets[index] < 500) offsets[index] = 0
            val take = minOf(slot, length - offsets[index])
            val clip = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(offsets[index])
                .setEndPositionMs(offsets[index] + take)
                .build()
            items += EditedMediaItem.Builder(MediaItem.Builder().setUri(uri).setClippingConfiguration(clip).build())
                .setDurationUs(length * 1000) // the preview player needs this
                .setRemoveAudio(true)
                .setSpeed(fast)
                .setEffects(effects)
                .build()
            offsets[index] += take
            slot -= take
        }
    }
    return items
}

private class CaptionOverlay(private val captions: List<Caption>) : BitmapOverlay() {
    private val empty = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    private var shown: Caption? = null
    private var bitmap = empty

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val caption = captions.firstOrNull { presentationTimeUs >= it.startUs && presentationTimeUs < it.endUs }
        if (caption != shown) {
            shown = caption
            bitmap = caption?.let { draw(it.text) } ?: empty
        }
        return bitmap
    }

    private fun draw(text: String): Bitmap {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.DEFAULT_BOLD
            textSize = if (text.length > 160) 36f else 52f
        }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, 600)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .build()
        val result = Bitmap.createBitmap(648, layout.height + 48, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(170, 0, 0, 0) }
        canvas.drawRoundRect(RectF(0f, 0f, 648f, result.height.toFloat()), 24f, 24f, box)
        canvas.translate(24f, 24f)
        layout.draw(canvas)
        return result
    }
}

/** The whole video. The preview plays this and the export renders it, so they match. */
suspend fun buildComposition(context: Context, clips: List<Uri>, narration: Narration): Composition {
    val video = withContext(Dispatchers.IO) {
        backgroundItems(context, clips, narration.durationUs / 1000)
    }
    val voice = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(narration.wav)))
        .setDurationUs(narration.durationUs)
        .build()
    val overlays: List<TextureOverlay> = listOf(CaptionOverlay(narration.captions))
    return Composition.Builder(
        EditedMediaItemSequence.withVideoFrom(video),
        EditedMediaItemSequence.withAudioFrom(listOf(voice)),
    )
        .setEffects(Effects(emptyList(), listOf(OverlayEffect(overlays))))
        .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
        .build()
}

suspend fun exportVideo(context: Context, composition: Composition, status: (String) -> Unit): Uri {
    val temp = File(context.cacheDir, "story.mp4").apply { delete() }
    render(context, composition, temp, status)

    status("Saving to your gallery…")
    return withContext(Dispatchers.IO) { saveToGallery(context, temp) }
}

private suspend fun render(context: Context, composition: Composition, out: File, status: (String) -> Unit) =
    withContext(Dispatchers.Main) {
        val transformer = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .build()
        val progress = launch {
            val holder = ProgressHolder()
            while (true) {
                delay(1000)
                if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    status("Exporting video: ${holder.progress}%")
                }
            }
        }
        try {
            suspendCancellableCoroutine<Unit> { continuation ->
                transformer.addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        continuation.resume(Unit)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException,
                    ) {
                        continuation.resumeWithException(exportException)
                    }
                })
                continuation.invokeOnCancellation { transformer.cancel() }
                status("Exporting video…")
                transformer.start(composition, out.path)
            }
        } finally {
            progress.cancel()
        }
    }

private fun saveToGallery(context: Context, file: File): Uri {
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, "story_${System.currentTimeMillis()}.mp4")
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/StoryMaker")
    }
    val resolver = context.contentResolver
    val uri = checkNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values))
    checkNotNull(resolver.openOutputStream(uri)).use { output -> file.inputStream().use { it.copyTo(output) } }
    file.delete()
    return uri
}
