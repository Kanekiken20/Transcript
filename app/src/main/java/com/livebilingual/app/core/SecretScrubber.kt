package com.livebilingual.app.core

object SecretScrubber {
    private val queryKeyRegex = Regex("([?&]key=)[^&\\s\"'\\]]+", RegexOption.IGNORE_CASE)
    private val authHeaderRegex = Regex(
        "(Authorization\\s*[:=]\\s*(?:Token|Bearer)\\s+)[^\\s\"',;\\]]+",
        RegexOption.IGNORE_CASE
    )
    private val googHeaderRegex = Regex(
        "(x-goog-api-key\\s*[:=]\\s*)[^\\s\"',;\\]]+",
        RegexOption.IGNORE_CASE
    )
    private val rawGeminiKeyRegex = Regex("AIza[0-9A-Za-z_-]{20,}")

    fun scrub(input: String?): String {
        if (input.isNullOrEmpty()) return ""
        return input
            .replace(queryKeyRegex, "$1<REDACTED>")
            .replace(authHeaderRegex, "$1<REDACTED>")
            .replace(googHeaderRegex, "$1<REDACTED>")
            .replace(rawGeminiKeyRegex, "<REDACTED>")
    }
}
