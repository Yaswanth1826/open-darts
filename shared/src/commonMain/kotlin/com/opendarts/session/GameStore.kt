package com.opendarts.session

import com.opendarts.game.cricket.CricketMode
import com.opendarts.game.engine.GameLog
import com.opendarts.game.practice.AroundTheClockConfig
import com.opendarts.game.practice.CheckoutLevel
import com.opendarts.game.practice.OneTwentyOneConfig
import com.opendarts.game.x01.InOut
import com.opendarts.game.x01.X01Config
import com.opendarts.platform.PercentCodec
import com.opendarts.platform.Platform

/** Where an unfinished game is kept between app launches. */
interface GameSaver {
    fun save(setup: GameSetup, log: GameLog)
    fun load(): Pair<GameSetup, GameLog>?
    fun clear()
}

/** Keeps the game in the app's preferences as two short pieces of text: the setup and the log of what was played. */
class GameStore(platform: Platform) : GameSaver {
    private val prefs = platform.store("saved_game")

    override fun save(setup: GameSetup, log: GameLog) {
        prefs.putStrings(mapOf("setup" to SetupCodec.encode(setup), "log" to log.encode()))
    }

    override fun load(): Pair<GameSetup, GameLog>? {
        val setup = prefs.getString("setup")?.let(SetupCodec::decode) ?: return null
        val log = prefs.getString("log")?.let(GameLog::decode) ?: return null
        return setup to log
    }

    override fun clear() {
        prefs.clear()
    }
}

/** A [GameSetup] as `key=value` lines; unknown or damaged values make [decode] return null. */
object SetupCodec {
    fun encode(s: GameSetup): String = listOf(
        "kind" to s.kind.name,
        "players" to s.playerNames.joinToString("\u0001"),
        "start" to s.x01.startingScore.toString(),
        "in" to s.x01.inMode.name,
        "out" to s.x01.outMode.name,
        "legs" to s.x01.legsToWin.toString(),
        "sets" to s.x01.setsToWin.toString(),
        "cricket" to s.cricketMode.name,
        "skip" to s.clock.skipOnMultiplier.toString(),
        "doubles" to s.clock.doublesOnly.toString(),
        "rounds" to s.countUpRounds.toString(),
        "checkout" to s.checkoutLevel.name,
        "tries" to s.checkoutAttempts.toString(),
        "o21start" to s.oneTwentyOne.start.toString(),
        "o21tries" to s.oneTwentyOne.attempts.toString(),
        "shanghai" to s.shanghaiRounds.toString(),
        "seed" to s.seed.toString(),
        "input" to s.input.name,
        "bot" to s.botLevel.toString(),
        "seat" to s.botSeat.toString(),
        "drill" to s.drillTargets.joinToString("."),
    ).joinToString("\n") { (k, v) -> k + "=" + PercentCodec.encode(v) }

    fun decode(text: String): GameSetup? = runCatching {
        val map = text.lines().filter { '=' in it }.associate { line ->
            line.substringBefore('=') to PercentCodec.decode(line.substringAfter('='))
        }
        fun get(key: String) = map.getValue(key)
        val fresh = GameSetup()
        GameSetup(
            kind = GameKind.valueOf(get("kind")),
            playerNames = get("players").split('\u0001'),
            x01 = X01Config(get("start").toInt(), InOut.valueOf(get("in")), InOut.valueOf(get("out")), get("legs").toInt(), get("sets").toInt()),
            cricketMode = CricketMode.valueOf(get("cricket")),
            clock = AroundTheClockConfig(get("skip").toBoolean(), get("doubles").toBoolean()),
            countUpRounds = get("rounds").toInt(),
            checkoutLevel = map["checkout"]?.let(CheckoutLevel::valueOf) ?: fresh.checkoutLevel,
            checkoutAttempts = map["tries"]?.toInt() ?: fresh.checkoutAttempts,
            oneTwentyOne = OneTwentyOneConfig(map["o21start"]?.toInt() ?: fresh.oneTwentyOne.start, map["o21tries"]?.toInt() ?: fresh.oneTwentyOne.attempts),
            shanghaiRounds = map["shanghai"]?.toInt() ?: fresh.shanghaiRounds,
            seed = map["seed"]?.toInt() ?: fresh.seed,
            input = InputMode.valueOf(get("input")),
            botLevel = map["bot"]?.toInt() ?: 0,
            botSeat = map["seat"]?.toInt() ?: -1,
            drillTargets = map["drill"]?.split('.')?.map { it.toInt() }?.takeIf { it.isNotEmpty() && it.all { t -> t in 1..20 || t == 25 } } ?: fresh.drillTargets,
        )
    }.getOrNull()
}