package com.hebi.quickcut.media

private val videoExtensions = setOf(
    "mp4", "m4v", "mov", "3gp", "3gpp", "3g2", "mkv", "webm", "avi", "mpg", "mpeg",
    "ts", "m2ts", "mts", "wmv", "flv", "f4v", "ogv", "vob", "mxf", "hevc", "av1",
)
private val unsafeNameCharacters = Regex("""[^\p{L}\p{N}._-]+""")

/** Batch input may include an extension. Planned segment names already have a suffix. */
internal fun videoNameStem(name: String, limit: Int = 56): String {
    val input = name.trim()
    val stem = if (input.substringAfterLast('.', "").lowercase() in videoExtensions)
        input.substringBeforeLast('.') else input
    return stem.replace(unsafeNameCharacters, "_").trim('_', '.', ' ')
        .take(limit).trimEnd { it == '_' || it == '.' || it.isHighSurrogate() }
}
