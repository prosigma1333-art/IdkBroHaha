package com.storymaker

/** How a line is read. [speaker] null means the voice chosen on screen. [gap] is the silence after each sentence. */
data class Style(
    val speed: Float = 1f,
    val pitch: Float = 1f,
    val volume: Float = 1f,
    val gap: Float = 0.25f,
    val speaker: Int? = null,
)

sealed class Part {
    data class Line(val text: String, val style: Style) : Part()
    data class Silence(val seconds: Float) : Part()
}

// Add or tune moods here: speed, pitch, volume, gap.
val MOODS = linkedMapOf(
    "normal" to Style(),
    "happy" to Style(1.08f, 1.06f, 1f, 0.2f),
    "excited" to Style(1.22f, 1.10f, 1.15f, 0.1f),
    "cheerful" to Style(1.12f, 1.09f, 1.05f, 0.18f),
    "sad" to Style(0.82f, 0.94f, 0.85f, 0.6f),
    "angry" to Style(1.12f, 0.93f, 1.35f, 0.15f),
    "shout" to Style(1.1f, 1.05f, 1.5f, 0.3f),
    "calm" to Style(0.9f, 0.98f, 0.9f, 0.45f),
    "soft" to Style(0.93f, 1f, 0.65f, 0.35f),
    "whisper" to Style(0.88f, 0.98f, 0.4f, 0.4f),
    "scared" to Style(1.18f, 1.08f, 0.8f, 0.3f),
    "nervous" to Style(1.1f, 1.04f, 0.85f, 0.35f),
    "tense" to Style(0.95f, 0.95f, 0.9f, 0.7f),
    "serious" to Style(0.92f, 0.93f, 1.05f, 0.4f),
    "dramatic" to Style(0.8f, 0.92f, 1.2f, 0.9f),
    "mysterious" to Style(0.83f, 0.91f, 0.75f, 0.75f),
    "bored" to Style(0.86f, 0.96f, 0.85f, 0.3f),
    "hurried" to Style(1.35f, 1f, 1f, 0.05f),
)

// Order matches speaker ids 0..10 of kokoro-en-v0_19.
val VOICE_NAMES = listOf(
    "default", "bella", "nicole", "sarah", "sky", "adam", "michael", "emma", "isabella", "george", "lewis",
)

private val TAG = Regex("\\[([^\\[\\]]*)]")
private val SENTENCE_END = Regex("(?<=[.!?…])[\"”']?\\s+|\\n+")

/** Applies "speed 1.2 pitch 0.9" style words on top of [base]. */
private fun adjust(base: Style, words: List<String>, tag: String): Style {
    var style = base
    var i = 0
    while (i < words.size) {
        val value = words.getOrNull(i + 1)
        fun number(low: Float, high: Float) =
            requireNotNull(value?.toFloatOrNull()) { "[$tag]: '${words[i]}' needs a number" }.coerceIn(low, high)
        style = when (words[i]) {
            "speed" -> style.copy(speed = number(0.5f, 2f))
            "pitch" -> style.copy(pitch = number(0.75f, 1.3f))
            "volume" -> style.copy(volume = number(0.1f, 1.8f))
            "gap" -> style.copy(gap = number(0f, 5f))
            "voice" -> {
                val id = VOICE_NAMES.indexOf(value)
                require(id >= 0) { "[$tag]: voices are ${VOICE_NAMES.joinToString()}" }
                style.copy(speaker = id)
            }
            else -> error("[$tag]: unknown word '${words[i]}'")
        }
        i += 2
    }
    return style
}

/**
 * Turns a story with tags into lines. A tag stays in effect until the next one.
 * [sad]  [angry, speed 1.3]  [voice emma]  [pause 2]  [define ghost speed 0.7 pitch 0.85]
 */
fun parseStory(story: String): List<Part> {
    val moods = LinkedHashMap(MOODS)
    val parts = mutableListOf<Part>()
    var style = Style()
    var from = 0

    fun speak(text: String) = text.split(SENTENCE_END)
        .map { it.trim() }
        .filter { it.any(Char::isLetterOrDigit) }
        .forEach { parts += Part.Line(it, style) }

    for (match in TAG.findAll(story)) {
        speak(story.substring(from, match.range.first))
        from = match.range.last + 1
        val tag = match.groupValues[1].trim()
        for (command in tag.lowercase().split(',')) {
            val words = command.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            val first = words.firstOrNull() ?: continue
            val mood = moods[first]
            when {
                first == "define" -> {
                    require(words.size > 2) { "[$tag]: use [define name speed 0.8 pitch 0.9]" }
                    moods[words[1]] = adjust(Style(), words.drop(2), tag)
                }
                first == "pause" -> {
                    val seconds = requireNotNull(words.getOrNull(1)?.toFloatOrNull()) { "[$tag]: use [pause 2]" }
                    parts += Part.Silence(seconds.coerceIn(0f, 10f))
                }
                first == "normal" || first == "reset" -> style = adjust(Style(), words.drop(1), tag)
                // a mood keeps the current voice unless it names one itself
                mood != null -> style = adjust(mood.copy(speaker = mood.speaker ?: style.speaker), words.drop(1), tag)
                else -> style = adjust(style, words, tag)
            }
        }
    }
    speak(story.substring(from))
    return parts
}

/** Raises or lowers pitch by resampling. The caller generates slower or faster to keep the pace right. */
fun shift(samples: FloatArray, pitch: Float): FloatArray {
    if (pitch == 1f || samples.isEmpty()) return samples
    return FloatArray((samples.size / pitch).toInt()) { i ->
        val at = i * pitch
        val a = at.toInt().coerceAtMost(samples.lastIndex)
        val b = (a + 1).coerceAtMost(samples.lastIndex)
        samples[a] + (samples[b] - samples[a]) * (at - a)
    }
}
