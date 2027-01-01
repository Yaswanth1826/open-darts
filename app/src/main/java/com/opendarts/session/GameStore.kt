package com.opendarts.session

import android.content.Context
import com.opendarts.game.cricket.CricketMode
import com.opendarts.game.engine.GameLog
import com.opendarts.game.practice.AroundTheClockConfig
import com.opendarts.game.practice.CheckoutLevel
import com.opendarts.game.practice.OneTwentyOneConfig
import com.opendarts.game.x01.InOut
import com.opendarts.game.x01.X01Config
import java.net.URLDecoder
import java.net.URLEncoder

/** Where an unfinished game is kept between app launches. */
data class SavedGame(val setup: GameSetup, val log: GameLog, val cameraCounted: Boolean)

interface GameSaver {
    fun save(game: SavedGame)
    fun load(): SavedGame?
    fun clear()
}

class GameStore(context: Context) : GameSaver {
    private val prefs = context.getSharedPreferences("saved_game", Context.MODE_PRIVATE)

    override fun save(game: SavedGame) {
        prefs.edit().putString("setup", SetupCodec.encode(game.setup)).putString("log", game.log.encode())
            .putBoolean("cameraCounted", game.cameraCounted).apply()
    }

    override fun load(): SavedGame? {
        val setup = prefs.getString("setup", null)?.let(SetupCodec::decode) ?: return null
        val log = prefs.getString("log", null)?.let(GameLog::decode) ?: return null
        // Older versions spent a trial as soon as the player selected the camera.
        return SavedGame(setup, log, prefs.getBoolean("cameraCounted", setup.input == InputMode.CAMERA))
    }

    override fun clear() {
        prefs.edit().clear().apply()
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
    ).joinToString("\n") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8") }

    fun decode(text: String): GameSetup? = runCatching {
        val map = text.lines().filter { '=' in it }.associate { line ->
            line.substringBefore('=') to URLDecoder.decode(line.substringAfter('='), "UTF-8")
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