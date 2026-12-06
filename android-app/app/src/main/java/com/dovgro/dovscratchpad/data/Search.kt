package com.dovgro.dovscratchpad.data

import java.text.Normalizer
import java.util.Locale

private val MARKS = Regex("\\p{M}+")

/** Lower-cases and drops accents and Hebrew niqqud, so "cafe" finds "Café" and "שלום" finds "שָׁלוֹם". */
fun fold(s: String): String =
    MARKS.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "").lowercase(Locale.ROOT)

/** The words of a query, folded; empty when there is nothing to search for. */
fun queryWords(query: String): List<String> = fold(query).split(Regex("\\s+")).filter { it.isNotEmpty() }

/** True when every word of the query occurs in the item's text or file name. */
fun Item.matches(words: List<String>): Boolean {
    if (words.isEmpty()) return true
    val hay = fold("${text.orEmpty()} ${name.orEmpty()}")
    return words.all { hay.contains(it) }
}
