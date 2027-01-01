package com.opendarts.session

import java.util.Locale

/** How far back the Stats tab looks. */
enum class StatsPeriod(val label: String, val games: Int?) {
    LAST_10("Last 10", 10), LAST_30("Last 30", 30), ALL("All time", null),
}

/** Which kinds of game the Stats tab shows. */
enum class StatsKind(val label: String) {
    ALL("All"), X01("X01"), OTHER("Other games");

    fun matches(kind: GameKind) = when (this) { ALL -> true; X01 -> kind == GameKind.X01; OTHER -> kind != GameKind.X01 }
}

/** Newest-first [records] narrowed to a kind and to the latest games of a period. */
fun List<MatchRecord>.filtered(kind: StatsKind, period: StatsPeriod): List<MatchRecord> =
    filter { kind.matches(it.kind) }.let { list -> period.games?.let { list.take(it) } ?: list }

/** One X01 game from one point of view: a single player, or everyone who is not a computer. */
data class X01Point(
    val id: Long, val darts: Int, val points: Int, val first9Darts: Int, val first9Points: Int,
    val finishingDarts: Int, val checkoutHits: Int, val won: Boolean, val bestVisit: Int, val legs: Int,
) {
    val average: Double get() = points * 3.0 / darts
    val first9: Double? get() = if (first9Darts >= 9) first9Points * 3.0 / first9Darts else null
}

/** The X01 games of [who] (or of everyone), oldest first; games with fewer than nine darts say nothing and are left out. */
fun List<MatchRecord>.x01Points(who: String?): List<X01Point> = filter { it.kind == GameKind.X01 }.mapNotNull { r ->
    val p = r.players.filter { !it.bot && (who == null || it.name.trim() == who.trim()) }
    if (p.sumOf { it.darts } < 9) null
    else X01Point(
        r.id, p.sumOf { it.darts }, p.sumOf { it.points }, p.sumOf { it.detail.first9Darts }, p.sumOf { it.detail.first9Points },
        p.sumOf { it.finishingDarts }, p.sumOf { it.checkoutHits }, p.any { it.won }, p.maxOf { it.bestVisit }, p.sumOf { it.legs },
    )
}.sortedBy { it.id }

/** The figures of the X01 deep-dive, over the games in [points] (oldest first). */
class X01Insights(val points: List<X01Point>) {
    val games: Int get() = points.size
    val averages: List<Double> get() = points.map { it.average }
    val average: Double get() = points.sumOf { it.points } * 3.0 / points.sumOf { it.darts }
    val bestAverage: Double get() = averages.max()
    val bestVisit: Int get() = points.maxOf { it.bestVisit }
    val winPercent: Int get() = Math.round(points.count { it.won } * 100.0 / games).toInt()
    val first9: Double? get() = points.sumOf { it.first9Darts }.takeIf { it >= 9 }?.let { points.sumOf { p -> p.first9Points } * 3.0 / it }
    val checkoutPercent: Int? get() = points.sumOf { it.finishingDarts }.takeIf { it > 0 }?.let { Math.round(points.sumOf { p -> p.checkoutHits } * 100.0 / it).toInt().coerceAtMost(100) }

    /** Darts thrown per leg won, when legs were recorded. */
    val dartsPerLeg: Double? get() = points.sumOf { it.legs }.takeIf { it > 0 }?.let { points.sumOf { p -> p.darts }.toDouble() / it }

    /** The newer half of the games against the older half, or null with too few games to call it a trend. */
    val delta: Double?
        get() {
            if (games < 4) return null
            val half = games / 2
            val older = points.take(games - half)
            val newer = points.takeLast(half)
            return newer.sumOf { it.points } * 3.0 / newer.sumOf { it.darts } - older.sumOf { it.points } * 3.0 / older.sumOf { it.darts }
        }

    /** Per-game series for the small charts, oldest first; nulls are dropped. */
    fun series(of: (X01Point) -> Double?): List<Double> = points.mapNotNull(of)
}

/** Each scored X01 visit belongs to one band. An absent 60-99 count is different from zero. */
data class Milestones(
    val sixtyPlus: Int?,
    val hundredPlus: Int,
    val oneFortyPlus: Int,
    val oneEighties: Int,
    val includesOlderGames: Boolean,
)

internal fun List<MatchPlayer>.visitBands(): Milestones {
    val sixties = mapNotNull { it.sixtyPlus }
    return Milestones(
        sixtyPlus = sixties.takeIf { it.isNotEmpty() }?.sum(),
        hundredPlus = sumOf { it.hundredPlus },
        oneFortyPlus = sumOf { it.oneFortyPlus },
        oneEighties = sumOf { it.oneEighties },
        includesOlderGames = sixties.size < size,
    )
}

fun List<MatchRecord>.milestones(who: String?): Milestones =
    filter { it.kind == GameKind.X01 }
        .flatMap { r -> r.players.filter { !it.bot && (who == null || it.name.trim() == who.trim()) } }
        .visitBands()

/** Doubles of [who] (or everyone) over [records], the most tried first. */
fun List<MatchRecord>.doublesOf(who: String?): List<DoubleFigure> {
    val total = HashMap<Int, IntArray>()
    for (r in this) for (p in r.players) {
        if (p.bot || (who != null && p.name.trim() != who.trim())) continue
        for ((d, c) in ShotDetail.parseDoubles(p.detail.doubles)) {
            val t = total.getOrPut(d) { IntArray(2) }
            t[0] += c.first; t[1] += c.second
        }
    }
    return total.map { (d, c) -> DoubleFigure(d, c[0], c[1]) }.sortedWith(compareBy({ -it.attempts }, { it.double }))
}

/** One sentence of advice from the figures, or null while there is too little to go on. */
fun coachTip(doubles: List<DoubleFigure>, insights: X01Insights): String? {
    val weak = doubles.filter { it.attempts >= 3 }.minWithOrNull(compareBy({ it.percent }, { -it.attempts }))
    if (weak != null && weak.percent < 40) {
        return "${weak.label} is your weakest finish: ${weak.hits} of ${weak.attempts} (${weak.percent}%). Try the Weak spots drill to work on it."
    }
    val first9 = insights.first9
    if (first9 != null && first9 + 8 < insights.average) {
        return "Your first nine darts average %.1f, below your game average of %.1f. A steady start lifts every leg.".format(Locale.US, first9, insights.average)
    }
    return null
}
