@file:androidx.annotation.OptIn(
    androidx.media3.common.util.UnstableApi::class,
    androidx.media3.common.util.ExperimentalApi::class,
)

package com.storymaker

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.transformer.CompositionPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Everything that needs a new preview when it changes. Theme volume can change without one. */
private data class Settings(
    val story: String,
    val speaker: Int,
    val musicChoice: Int,
    val song: Uri?,
    val clips: List<Uri>,
)

private class Preview(val settings: Settings, val voice: Narration, val song: Song?)

class MainActivity : ComponentActivity() {
    private var clips: List<Uri> = emptyList()
    private var songUri: Uri? = null
    private var result: Uri? = null
    private var preview: Preview? = null
    private var player: CompositionPlayer? = null
    private var busy = false

    private lateinit var story: EditText
    private lateinit var voice: Spinner
    private lateinit var music: Spinner
    private lateinit var volume: SeekBar
    private lateinit var playerView: PlayerView
    private lateinit var status: TextView
    private lateinit var watch: Button
    private lateinit var controls: List<View>

    private val report: (String) -> Unit = { message -> runOnUiThread { status.text = message } }

    private val pickVideos =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) {
                clips = uris
                status.text = "${uris.size} video(s) chosen"
            }
        }

    private val pickSong =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                songUri = uri
                music.setSelection(2)
                status.text = "Your theme is chosen"
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val density = resources.displayMetrics.density

        story = EditText(this).apply {
            hint = "Type your story (English). Tags like [sad] change the delivery."
            minLines = 6
            gravity = Gravity.TOP
        }
        voice = spinner(
            "Default (US female)", "Bella (US female)", "Nicole (US female)", "Sarah (US female)",
            "Sky (US female)", "Adam (US male)", "Michael (US male)", "Emma (UK female)",
            "Isabella (UK female)", "George (UK male)", "Lewis (UK male)",
        ).apply { setSelection(5) }
        val mood = button("Add mood / effect at cursor") { chooseTag() }
        val pick = button("1. Choose background videos") { pickVideos.launch(arrayOf("video/*")) }
        music = spinner("No theme", "Built-in theme", "My own theme").apply { setSelection(1) }
        val song = button("Choose my own theme (audio file)") { pickSong.launch(arrayOf("audio/*")) }
        val make = button("2. Preview") { makePreview() }

        val volumeLabel = TextView(this).apply { text = "Theme volume: 100%" }
        volume = SeekBar(this).apply {
            max = 200
            progress = 100
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    volumeLabel.text = "Theme volume: $value%"
                }

                override fun onStartTrackingTouch(bar: SeekBar) {}

                override fun onStopTrackingTouch(bar: SeekBar) {
                    val current = preview ?: return
                    if (current.song != null) work { show(current, player?.currentPosition ?: 0) }
                }
            })
        }
        playerView = PlayerView(this).apply { visibility = View.GONE }
        val export = button("3. Export this video") { export() }
        watch = button("Watch exported video") {
            startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(result, "video/mp4")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        }.apply { visibility = View.GONE }
        status = TextView(this).apply { textSize = 16f }
        controls = listOf(story, mood, voice, pick, music, song, make, volume, export)

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * density).toInt()
            setPadding(pad, pad * 2, pad, pad)
            listOf(story, mood, voice, pick, music, song, make, status).forEach { addView(it) }
            addView(playerView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (480 * density).toInt()))
            listOf(volumeLabel, volume, export, watch).forEach { addView(it) }
        }
        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            addView(column)
        })
    }

    private fun spinner(vararg options: String) = Spinner(this).apply {
        adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, options.toList())
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { onClick() }
    }

    private fun chooseTag() {
        val tags = MOODS.keys.map { "[$it]" } + listOf(
            "[pause 1.5]", "[speed 1.2]", "[pitch 0.9]", "[volume 1.3]", "[gap 0.6]", "[voice emma]",
            "[define ghost speed 0.7 pitch 0.85]",
        )
        AlertDialog.Builder(this)
            .setTitle("Applies from the cursor until the next tag")
            .setItems(tags.toTypedArray()) { _, which ->
                val at = story.selectionStart.coerceAtLeast(0)
                story.text.insert(at, tags[which] + " ")
            }
            .show()
    }

    private fun settings() = Settings(
        story.text.toString(),
        voice.selectedItemPosition,
        music.selectedItemPosition,
        if (music.selectedItemPosition == 2) songUri else null,
        clips,
    )

    /** Runs one long job at a time, with the controls locked. */
    private fun work(job: suspend () -> Unit) {
        if (busy) return
        busy = true
        controls.forEach { it.isEnabled = false }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        lifecycleScope.launch {
            try {
                job()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status.text = "Failed: ${e.message}"
            } finally {
                busy = false
                controls.forEach { it.isEnabled = true }
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    private fun makePreview() {
        val wanted = settings()
        if (wanted.story.isBlank() || wanted.clips.isEmpty()) {
            status.text = "Add a story and choose at least one video"
            return
        }
        if (wanted.musicChoice == 2 && wanted.song == null) {
            status.text = "Choose your theme file first"
            return
        }
        work {
            closePlayer()
            preview = null
            watch.visibility = View.GONE
            val made = withContext(Dispatchers.IO) {
                val model = ensureModel(applicationContext, report)
                val spoken = narrate(model, wanted.story, wanted.speaker, File(cacheDir, "voice.wav"), report)
                val theme = when (wanted.musicChoice) {
                    1 -> builtInSong(applicationContext)
                    2 -> loadSong(applicationContext, wanted.song!!, 24_000)
                    else -> null
                }
                Preview(wanted, spoken, theme)
            }
            show(made, 0)
            preview = made
        }
    }

    /** The narration with the theme mixed in at the current slider volume. */
    private suspend fun mixed(from: Preview): Narration {
        val theme = from.song ?: return from.voice
        val level = volume.progress / 100.0
        val out = File(cacheDir, "mix.wav")
        withContext(Dispatchers.IO) { addMusic(from.voice.wav, out, theme, level) }
        return from.voice.copy(wav = out)
    }

    private suspend fun show(from: Preview, positionMs: Long) {
        status.text = "Preparing preview…"
        closePlayer()
        val composition = buildComposition(applicationContext, from.settings.clips, mixed(from))
        val created = CompositionPlayer.Builder(this).build()
        created.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                status.text = "Preview failed: ${error.message}. You can still try exporting."
            }
        })
        player = created
        playerView.player = created
        playerView.visibility = View.VISIBLE
        created.setComposition(composition, positionMs)
        created.prepare()
        created.play()
        status.text = "Preview ready. Set the theme volume, then export."
    }

    private fun export() {
        val current = preview
        if (current == null || current.settings != settings()) {
            status.text = "Press Preview first (you changed something)"
            return
        }
        work {
            closePlayer() // frees the video decoders for the export
            val composition = buildComposition(applicationContext, current.settings.clips, mixed(current))
            result = exportVideo(applicationContext, composition, report)
            status.text = "Done! Saved in Movies/StoryMaker"
            watch.visibility = View.VISIBLE
        }
    }

    private fun closePlayer() {
        playerView.player = null
        playerView.visibility = View.GONE
        player?.release()
        player = null
    }

    override fun onStop() {
        super.onStop()
        player?.pause()
    }

    override fun onDestroy() {
        closePlayer()
        super.onDestroy()
    }
}
