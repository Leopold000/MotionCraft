package com.example.core.protocol

/**
 * Pure filename helpers for live-photo gallery entries.
 *
 * Google's Motion Photo 1.0 reference readers and common OEM galleries expect the display
 * name to end with "MP.jpg". Collision counters are inserted before the "MP" suffix so the
 * name never degrades into "titleMP(1).jpg".
 */
object LivePhotoFileName {
    private val INVALID_CHARS = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")
    private val MEDIA_EXTENSION = Regex("\\.(jpe?g|jpeg|png|webp|bmp|heic|heif|mp4|mov|mkv|avi)$", RegexOption.IGNORE_CASE)

    fun sanitizeTitle(raw: String, fallback: String = "LivePhoto"): String {
        var value = raw.replace(INVALID_CHARS, "_")
            .replace(MEDIA_EXTENSION, "")
            .trim()
        while (value.endsWith(".") || value.endsWith(" ")) {
            value = value.dropLast(1)
        }
        value = value.trimStart()
        if (value.length > 120) value = value.take(120).trimEnd()
        return value.ifBlank { fallback }
    }

    fun buildMotionPhotoFileName(
        title: String,
        suffix: String? = null,
        collisionIndex: Int = 0,
    ): String {
        val cleanTitle = sanitizeTitle(title)
        val cleanSuffix = suffix.orEmpty().replace(INVALID_CHARS, "_")
        val stem = if (cleanTitle.endsWith("MP")) cleanTitle.dropLast(2) else cleanTitle
        val collision = if (collisionIndex > 0) "_$collisionIndex" else ""
        val base = (stem + cleanSuffix + collision).trimStart()
        return (base.ifBlank { "LivePhoto" }) + "MP.jpg"
    }

    fun buildStaticPhotoFileName(
        title: String,
        suffix: String? = null,
        collisionIndex: Int = 0,
    ): String {
        val cleanTitle = sanitizeTitle(title)
        val cleanSuffix = suffix.orEmpty().replace(INVALID_CHARS, "_")
        val collision = if (collisionIndex > 0) "_$collisionIndex" else ""
        val base = (cleanTitle + cleanSuffix + collision).trimStart()
        return (base.ifBlank { "LivePhoto" }) + ".jpg"
    }
}
