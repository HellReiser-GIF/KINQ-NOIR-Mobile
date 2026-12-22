package io.github.romanvht.byedpi.data

/** Starter choices from the licensed upstream strategy library; no network activity on initialization. */
object NoirProfiles {
    const val defaultCommand = "-o1 -a1 -r-5+se"
    fun initial(lines: List<String>): List<Command> {
        val usable = lines.map { it.trim() }.filter { it.startsWith("-") && !it.contains("{") }.distinct()
        return (listOf(defaultCommand) + usable.filter { it != defaultCommand }.take(5))
            .mapIndexed { index, text -> Command(text, true, if (index == 0) "NOIR / Default" else "NOIR / Profile 0$index") }
    }
}
