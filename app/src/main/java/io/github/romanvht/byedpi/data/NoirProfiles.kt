package io.github.romanvht.byedpi.data

/** Curated upstream library; no network activity on initialization. */
object NoirProfiles {
    const val defaultCommand = "-o1 -a1 -r-5+se"
    const val legacyStarterCount = 16
    const val maxManualProfiles = 160
    const val quickProfileCount = 36

    private fun usable(lines: List<String>): List<String> =
        lines.map { it.trim() }.filter { it.startsWith("-") }.distinct()

    private fun family(text: String): String = when {
        text.contains(" -At") -> "Fallback"
        text.startsWith("-s") -> "Split"
        text.startsWith("-r") -> "TLS record"
        text.startsWith("-d") -> "Disorder"
        text.startsWith("-o") -> "OOB"
        text.startsWith("-q") -> "DisOOB"
        text.startsWith("-f") -> "Fake"
        text.startsWith("-n") -> "SNI"
        else -> "Profile"
    }

    /** All concrete commands are available in the manual picker; unresolved templates are not. */
    fun initial(lines: List<String>): List<Command> =
        (listOf(defaultCommand) + usable(lines).filter {
            it != defaultCommand && !it.contains("{") && !it.contains("}")
        }.take(maxManualProfiles - 1)).mapIndexed { index, text ->
            Command(text, true, if (index == 0) "NOIR / Default" else "NOIR / " +
                family(text) + " " + index.toString().padStart(3, '0'))
        }

    /** On upgrade preserve user-owned text, order, labels and pins. Respect removed old starters. */
    fun mergeInitial(history: List<Command>, lines: List<String>, legacySeeded: Boolean = false): List<Command> {
        val existing = history.map { it.text }.toSet()
        val builtins = if (legacySeeded) initial(lines).drop(legacyStarterCount) else initial(lines)
        return history + builtins.filter { it.text !in existing }
    }

    /** A quick scan interleaves command families instead of repeatedly testing the first family.
     * Full scan still covers every concrete or expanded template plus the default. */
    fun testCommands(lines: List<String>, limit: Int?): List<String> {
        val all = (listOf(defaultCommand) + usable(lines).filter {
            !it.contains("{") && !it.contains("}")
        }).distinct()
        if (limit == null || all.size <= limit) return all
        if (limit <= 0) return emptyList()
        val groups = all.drop(1).groupBy(::family).values.map { it.iterator() }
        val result = mutableListOf(defaultCommand)
        while (result.size < limit) {
            var added = false
            for (group in groups) {
                if (group.hasNext()) {
                    result.add(group.next())
                    added = true
                    if (result.size == limit) break
                }
            }
            if (!added) break
        }
        return result
    }
}