package com.artemis.vcam.shim.model

import org.json.JSONArray
import org.json.JSONObject

enum class MediaType {
    IMAGE,
    VIDEO;

    companion object {
        fun fromName(name: String?): MediaType =
            entries.firstOrNull { it.name == name } ?: IMAGE
    }
}

data class MediaItem(
    val id: String,
    val name: String,
    val filePath: String,
    val addedAt: Long,
    val type: MediaType = MediaType.IMAGE,
    val thumbnailPath: String? = null,
    val durationMs: Long = 0L
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("filePath", filePath)
        .put("addedAt", addedAt)
        .put("type", type.name)
        .put("thumbnailPath", thumbnailPath ?: "")
        .put("durationMs", durationMs)

    companion object {
        fun fromJson(obj: JSONObject): MediaItem? {
            val id = obj.optString("id", "").ifEmpty { return null }
            val path = obj.optString("filePath", "").ifEmpty { return null }
            val name = obj.optString("name", "Image")
            val addedAt = obj.optLong("addedAt", 0L)
            val type = MediaType.fromName(obj.optString("type", "IMAGE"))
            val thumb = obj.optString("thumbnailPath", "").ifEmpty { null }
            val durationMs = obj.optLong("durationMs", 0L).coerceAtLeast(0L)
            return MediaItem(
                id = id,
                name = name,
                filePath = path,
                addedAt = addedAt,
                type = type,
                thumbnailPath = thumb,
                durationMs = durationMs
            )
        }

        fun listToJsonString(items: List<MediaItem>): String {
            val arr = JSONArray()
            items.forEach { arr.put(it.toJson()) }
            return arr.toString()
        }

        fun listFromJsonString(raw: String?): List<MediaItem> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                buildList {
                    for (i in 0 until arr.length()) {
                        fromJson(arr.getJSONObject(i))?.let { add(it) }
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}

data class PlaylistItem(
    val id: String,
    val mediaItemId: String,
    val imageDurationSec: Int = DEFAULT_IMAGE_DURATION_SEC
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("mediaItemId", mediaItemId)
        .put("imageDurationSec", imageDurationSec)

    companion object {
        const val DEFAULT_IMAGE_DURATION_SEC = 5

        fun fromJson(obj: JSONObject): PlaylistItem? {
            val id = obj.optString("id", "").ifEmpty { return null }
            val mediaId = obj.optString("mediaItemId", "").ifEmpty { return null }
            val dur = obj.optInt("imageDurationSec", DEFAULT_IMAGE_DURATION_SEC).coerceIn(1, 300)
            return PlaylistItem(id = id, mediaItemId = mediaId, imageDurationSec = dur)
        }

        fun listToJsonString(items: List<PlaylistItem>): String {
            val arr = JSONArray()
            items.forEach { arr.put(it.toJson()) }
            return arr.toString()
        }

        fun listFromJsonString(raw: String?): List<PlaylistItem> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                buildList {
                    for (i in 0 until arr.length()) {
                        fromJson(arr.getJSONObject(i))?.let { add(it) }
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}

data class FramingPreset(
    val slot: Int,
    val imagePath: String?,
    val aspectRatio: AspectRatioPreset,
    val zoom: Float,
    val horizontal: Float,
    val vertical: Float,
    val rotationDegrees: Float,
    val mirror: Boolean
) {
    fun toJson(): JSONObject = JSONObject()
        .put("slot", slot)
        .put("imagePath", imagePath ?: "")
        .put("aspect", aspectRatio.name)
        .put("zoom", zoom.toDouble())
        .put("horizontal", horizontal.toDouble())
        .put("vertical", vertical.toDouble())
        .put("rotation", rotationDegrees.toDouble())
        .put("mirror", mirror)

    companion object {
        fun fromJson(obj: JSONObject): FramingPreset? {
            val slot = obj.optInt("slot", 0)
            if (slot !in 1..4) return null
            val path = obj.optString("imagePath", "").ifEmpty { null }
            return FramingPreset(
                slot = slot,
                imagePath = path,
                aspectRatio = AspectRatioPreset.fromName(obj.optString("aspect", "")),
                zoom = FramingState.normalizeScale(obj.optDouble("zoom", 1.0).toFloat()),
                horizontal = obj.optDouble("horizontal", 0.0).toFloat(),
                vertical = obj.optDouble("vertical", 0.0).toFloat(),
                rotationDegrees = obj.optDouble("rotation", 0.0).toFloat(),
                mirror = obj.optBoolean("mirror", false)
            )
        }

        fun mapToJsonString(map: Map<Int, FramingPreset>): String {
            val arr = JSONArray()
            map.values.sortedBy { it.slot }.forEach { arr.put(it.toJson()) }
            return arr.toString()
        }

        fun mapFromJsonString(raw: String?): Map<Int, FramingPreset> {
            if (raw.isNullOrBlank()) return emptyMap()
            return runCatching {
                val arr = JSONArray(raw)
                val out = LinkedHashMap<Int, FramingPreset>()
                for (i in 0 until arr.length()) {
                    fromJson(arr.getJSONObject(i))?.let { out[it.slot] = it }
                }
                out
            }.getOrDefault(emptyMap())
        }
    }
}
