package com.opendarts.game.engine

import com.opendarts.game.bot.DartBot
import com.opendarts.game.model.DartHit
import com.opendarts.geometry.BoardGeometry
import kotlin.math.hypot
import kotlin.math.roundToLong
import kotlin.random.Random

/** One dart thrown in a bull-off. The camera and the bot know where it landed ([x], [y] in mm from the centre of the bull); the keypad only knows what it hit. */
data class Toss(val hit: DartHit, val x: Double? = null, val y: Double? = null) {
    /** Millimetres from the centre of the bull, or null when only the ring is known. */
    val distance: Double? get() = if (x == null || y == null) null else hypot(x, y)
}

/** The bull-off that decides who throws first: everyone throws one dart at the bull and the closest starts. */
object BullOff {
    /** Darts closer together than this (mm) count as equally close. */
    private const val SAME = 0.1

    /** 2 for the bull, 1 for the outer bull, 0 for anything else (the keypad cannot tell how close a miss was). */
    fun rank(hit: DartHit): Int = when (hit.points) { 50 -> 2; 25 -> 1; else -> 0 }

    /** The players (by index) whose dart was closest; more than one means a tie. Uses exact distances when every dart has one, otherwise the ring that was hit. */
    fun leaders(tosses: Map<Int, Toss>): List<Int> {
        if (tosses.isEmpty()) return emptyList()
        val distances = tosses.mapValues { it.value.distance }
        if (distances.values.all { it != null }) {
            val best = distances.values.minOf { it!! }
            return distances.filter { it.value!! - best < SAME }.keys.sorted()
        }
        val best = tosses.values.maxOf { rank(it.hit) }
        return tosses.filter { rank(it.value.hit) == best }.keys.sorted()
    }

    /** The bot's dart at the bull, with where it landed. */
    fun botToss(average: Int, random: Random = Random.Default): Toss {
        val s = DartBot.sigma(average)
        val x = DartBot.gauss(random) * s
        val y = DartBot.gauss(random) * s
        return Toss(BoardGeometry.hitAt(x, y), x, y)
    }

    fun label(toss: Toss): String = toss.distance?.let { "${it.roundToLong()} mm" } ?: when (rank(toss.hit)) { 2 -> "Bull"; 1 -> "25"; else -> "Miss" }
}

/** Where a bull-off stands. Immutable: every step returns the next state. */
data class BullOffState(
    val players: Int,
    val bot: Int = -1,
    /** Who is still in; after a tie only the tied players throw again. */
    val contenders: List<Int> = (0 until players).toList(),
    val tosses: Map<Int, Toss> = emptyMap(),
    val round: Int = 1,
    /** Chosen by the players after a tie they could not separate. */
    val picked: Int? = null,
    /** Players who dropped out in an earlier round of a tie-break, closest first. */
    val eliminated: List<Int> = emptyList(),
) {
    private fun ranked(of: Collection<Int>): List<Int> {
        val shots = of.filter { it in tosses }
        val exact = shots.all { tosses[it]!!.distance != null }
        return shots.sortedWith(compareBy({ if (exact) tosses[it]!!.distance!! else -BullOff.rank(tosses[it]!!.hit).toDouble() }, { it }))
    }

    /** Everyone in throwing order once it is settled: the winner, then the others from closest to furthest, so the order carries on through the legs. */
    val order: List<Int> get() {
        val first = winner ?: return emptyList()
        return listOf(first) + ranked(contenders - first) + eliminated
    }

    /** The player who throws next, or null once everyone has thrown. */
    val next: Int? get() = if (picked != null) null else contenders.firstOrNull { it !in tosses }

    private val allThrown: Boolean get() = contenders.all { it in tosses }

    val leaders: List<Int> get() = if (allThrown) BullOff.leaders(tosses) else emptyList()

    /** Who throws first, once it is settled. */
    val winner: Int? get() = picked ?: leaders.singleOrNull()

    val tied: Boolean get() = picked == null && allThrown && leaders.size > 1

    fun thrown(player: Int, toss: Toss): BullOffState = if (player != next) this else copy(tosses = tosses + (player to toss))

    /** Reopen just this human's throw, keeping the other distances and the tie-break order. */
    fun delete(player: Int): BullOffState =
        if (player == bot || player !in tosses) this else copy(tosses = tosses - player, picked = null)

    /** The tied players throw again. */
    fun again(): BullOffState = if (!tied) this else copy(eliminated = ranked(contenders - leaders.toSet()) + eliminated, contenders = leaders, tosses = emptyMap(), round = round + 1)

    /** The players agreed that [player], one of those tied, was closer. */
    fun closer(player: Int): BullOffState = if (tied && player in leaders) copy(picked = player) else this

    /** Takes back the latest dart. The bot's dart goes with it when it came after, so a mistyped dart can be fixed without the bot throwing again for a better score. */
    fun undone(): BullOffState = when {
        picked != null -> copy(picked = null)
        tosses.isEmpty() -> this
        else -> {
            var left = tosses
            while (left.isNotEmpty() && left.keys.last() == bot) left = left - left.keys.last()
            if (left.isNotEmpty()) left = left - left.keys.last()
            copy(tosses = left)
        }
    }

    /** Only the last dart can still be on the board, even if a previous throw was closer to [fromX]. */
    fun moved(fromX: Double, fromY: Double, to: Toss): BullOffState {
        val (player, toss) = tosses.entries.lastOrNull() ?: return this
        if (player == bot || toss.x == null || toss.y == null || hypot(toss.x - fromX, toss.y - fromY) > 12.0) return this
        return copy(tosses = tosses + (player to to))
    }
}