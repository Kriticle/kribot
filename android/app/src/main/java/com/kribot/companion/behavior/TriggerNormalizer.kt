package com.kribot.companion.behavior

object TriggerNormalizer {
    private val NON_WORD_REGEX = Regex("[^a-z0-9\\s]+")
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    fun normalize(raw: String): String {
        val cleaned = raw
            .lowercase()
            .replace(NON_WORD_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        return cleaned
    }
}
