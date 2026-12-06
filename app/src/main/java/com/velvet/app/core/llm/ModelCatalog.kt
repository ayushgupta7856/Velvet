package com.velvet.app.core.llm

import android.content.Context
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class ModelSpec(
    val id: String,
    val tier: String,
    val title: String,
    val url: String,
    @SerialName("file_name") val fileName: String,
    @SerialName("size_bytes") val sizeBytes: Long,
    /** Lowercase hex SHA-256; empty = not verified (only size is checked). */
    val sha256: String = "",
    @SerialName("context_length") val contextLength: Int,
    @SerialName("min_ram_gb") val minRamGb: Int,
    val license: String = "",
    /** "tar.bz2" when the download is an archive that is unpacked into [dirName]. */
    val archive: String = "",
    @SerialName("dir_name") val dirName: String = "",
)

@Serializable
data class ModelCatalogFile(
    val chat: List<ModelSpec>,
    val embedding: ModelSpec? = null,
    val voice: ModelSpec? = null,
    val image: ModelSpec? = null,
    @SerialName("image_lora") val imageLora: ModelSpec? = null,
)

/** Model list lives in assets/models.json so URLs and hashes can change without code changes. */
object ModelCatalog {
    @Volatile private var cached: ModelCatalogFile? = null

    fun load(context: Context): ModelCatalogFile = cached ?: run {
        val text = context.assets.open("models.json").bufferedReader().use { it.readText() }
        Json { ignoreUnknownKeys = true }.decodeFromString(ModelCatalogFile.serializer(), text).also { cached = it }
    }
}
