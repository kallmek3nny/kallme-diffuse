package com.gushypushy.diffusereborn

/** A snapshot for one search dialog. Matching doesn't inflate tabs or read preferences. */
internal class SettingSearch(entries: List<Entry>) {
    class Entry(
        val rowId: Int,
        val page: Int,
        val label: String,
        val value: String,
        val location: String,
        keywords: String
    ) {
        val name = normalize(label)
        val text = "$name ${normalize(location)} ${normalize(keywords)}"
    }

    private val all = entries.sortedBy { it.name }

    fun find(query: String): List<Entry> {
        val needle = normalize(query)
        if (needle.isEmpty()) return all
        val words = needle.split(' ')
        return all.filter { entry -> words.all { it in entry.text } }
            .sortedBy { entry ->
                when {
                    entry.name == needle -> 0
                    entry.name.startsWith(needle) -> 1
                    words.all { it in entry.name } -> 2
                    else -> 3
                }
            }
    }

    private companion object {
        val separators = Regex("[\\s_–-]+")
        fun normalize(value: String) = value.lowercase().replace(separators, " ").trim()
    }
}
