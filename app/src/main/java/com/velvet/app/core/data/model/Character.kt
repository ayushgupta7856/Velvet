package com.velvet.app.core.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

enum class Category(val key: String, val label: String) {
    GIRLFRIEND("girlfriend", "Girlfriend"),
    CLOSE_FRIEND("close_friend", "Close friends"),
    FLIRTY_FRIEND("flirty_friend", "Flirty friends"),
    HEALTH("health", "Health"),
    DAILY_LIFE("daily_life", "Daily life"),
    ADULT("adult", "Adult partners");

    companion object {
        fun from(key: String) = entries.firstOrNull { it.key == key } ?: DAILY_LIFE
    }
}

/** How far a character goes on her own. */
enum class ContentLevel { NONE, ROMANTIC, FLIRTY, EXPLICIT;
    companion object {
        fun from(s: String) = entries.firstOrNull { it.name.equals(s, true) } ?: NONE
    }
}

@Serializable
data class Schedule(
    val wake: Int = 8,
    @SerialName("work_start") val workStart: Int = 10,
    @SerialName("work_end") val workEnd: Int = 18,
    val sleep: Int = 24,
)

@Serializable
data class Scenario(val title: String, val prompt: String)

/** One persona file from assets/characters/<id>.json */
@Serializable
data class Persona(
    val id: String,
    val name: String,
    val age: Int,
    val category: String,
    val occupation: String,
    val city: String,
    val tagline: String,
    val personality: String,
    @SerialName("speaking_style") val speakingStyle: String,
    val backstory: String,
    val interests: List<String> = emptyList(),
    val relationship: String,
    @SerialName("content_level") val contentLevel: String = "none",
    val temperature: Float = 0.85f,
    @SerialName("accent_color") val accentColor: String = "#FF6FA3",
    val greeting: String,
    val schedule: Schedule = Schedule(),
    @SerialName("pet_names") val petNames: List<String> = emptyList(),
    val scenarios: List<Scenario> = emptyList(),
    /** Kokoro speaker name for English, e.g. "af_bella". */
    val voice: String = "af_heart",
    /** Kokoro speaker used when she speaks Hindi (Devanagari). */
    @SerialName("hindi_voice") val hindiVoice: String = "hf_alpha",
    @SerialName("voice_speed") val voiceSpeed: Float = 1.0f,
    /** Fixed physical description used for every generated picture of her. */
    val appearance: String = "",
    /** Fixed seed so her face stays the same across pictures. */
    @SerialName("image_seed") val imageSeed: Long = 0,
    val custom: Boolean = false,
    /** Photo chosen or generated for a custom character (app-private file path). */
    @SerialName("avatar_path") val avatarPath: String = "",
) {
    val categoryEnum: Category get() = Category.from(category)
    val level: ContentLevel get() = ContentLevel.from(contentLevel)
    val isAdult: Boolean get() = categoryEnum == Category.ADULT
    val accent: Long
        get() = runCatching { ("FF" + accentColor.removePrefix("#")).toLong(16) }.getOrDefault(0xFFFF6FA3)
}
