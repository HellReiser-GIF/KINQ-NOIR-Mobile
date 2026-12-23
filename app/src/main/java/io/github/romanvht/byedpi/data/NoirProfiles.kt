package io.github.romanvht.byedpi.data

/** Starter choices from the licensed upstream strategy library; no network activity on initialization. */
object NoirProfiles {
    const val defaultCommand = "-o1 -a1 -r-5+se"
    fun initial(lines: List<String>): List<Command> {
        val usable = lines.map { it.trim() }.filter { it.startsWith("-") && !it.contains("{") }.distinct()
        return (listOf(defaultCommand) + usable.filter { it != defaultCommand }.take(15))
            .mapIndexed { index, text ->
                val family = when {
                    text.startsWith("-s") -> "Split"
                    text.startsWith("-r") -> "TLS record"
                    text.startsWith("-d") -> "Disorder"
                    text.startsWith("-o") -> "OOB"
                    text.startsWith("-q") -> "DisOOB"
                    text.startsWith("-f") -> "Fake"
                    else -> "Profile"
                }
                Command(text, true, if (index == 0) "NOIR / Default" else "NOIR / $family ${index.toString().padStart(2, '0')}")
            }
    }

    /** Keep every user-owned command, label, order and pin unchanged on an upgrade. */
    fun mergeInitial(history: List<Command>, lines: List<String>): List<Command> {
        val existing = history.map { it.text }.toSet()
        return history + initial(lines).filter { it.text !in existing }
    }
}
