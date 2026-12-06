package com.velvet.app.core.data.model

import kotlinx.serialization.Serializable

/** Layer 1 memory: shared by all characters. Stored only on the device. */
@Serializable
data class UserProfile(
    val name: String = "",
    val age: Int? = null,
    val city: String = "",
    val job: String = "",
    val interests: List<String> = emptyList(),
    val importantPeople: String = "",
    val preferences: String = "",
    val wants: List<String> = emptyList(),
) {
    fun toPromptBlock(): String = buildString {
        if (name.isNotBlank()) append("Name/nickname: $name. ")
        age?.let { append("Age: $it. ") }
        if (city.isNotBlank()) append("City: $city. ")
        if (job.isNotBlank()) append("Job: $job. ")
        if (interests.isNotEmpty()) append("Interests: ${interests.joinToString()}. ")
        if (importantPeople.isNotBlank()) append("Important people: $importantPeople. ")
        if (preferences.isNotBlank()) append("Preferences: $preferences. ")
        if (wants.isNotEmpty()) append("He is here for: ${wants.joinToString()}.")
    }.trim()
}
