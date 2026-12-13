package com.opendarts.session

import com.opendarts.platform.Platform

/** The pool of named players on this device and which of them are ticked for the next game, in throwing order. */
data class Roster(val names: List<String>, val selected: List<Int>) {
    val chosenNames: List<String> get() = selected.map { names[it] }

    companion object {
        const val SIZE = 8
        fun default() = Roster(List(SIZE) { "Player ${it + 1}" }, listOf(0, 1))
    }
}

/** Remembers the roster so the next game starts with the same group. */
class PlayerStore(platform: Platform) {
    private val prefs = platform.store("players")

    fun load(): Roster {
        val stored = prefs.getString("roster")?.split('\n')
        val names = Roster.default().names.mapIndexed { i, fallback -> stored?.getOrNull(i)?.takeIf { it.isNotBlank() } ?: fallback }
        val selected = prefs.getString("selected")?.split(',')?.mapNotNull { it.toIntOrNull() }?.filter { it in 0 until Roster.SIZE }?.distinct()
        return Roster(names, selected ?: Roster.default().selected)
    }

    /** Whether a new game with two or more players opens with a bull-off to decide who throws first. */
    var bullOff: Boolean
        get() = prefs.getBoolean("bulloff", true)
        set(value) { prefs.putBoolean("bulloff", value) }

    fun save(roster: Roster) {
        prefs.putStrings(mapOf(
            "roster" to roster.names.joinToString("\n") { it.trim().replace('\n', ' ') },
            "selected" to roster.selected.joinToString(","),
        ))
    }
}