package io.github.romanvht.byedpi.data

/** Display-only filter for the existing application picker; never changes selection. */
object NoirAppVisibility {
    fun hasActiveFilter(query: String, selectedOnly: Boolean): Boolean = query.isNotEmpty() || selectedOnly

    fun matches(label: String, packageName: String, selected: Boolean, query: String, selectedOnly: Boolean): Boolean {
        if (selectedOnly && !selected) return false
        val tokens = normalise(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
        val text = normalise("$label $packageName")
        return tokens.all { it in text }
    }

    private fun normalise(value: String): String = value.lowercase().replace('ё', 'е').trim()
}
