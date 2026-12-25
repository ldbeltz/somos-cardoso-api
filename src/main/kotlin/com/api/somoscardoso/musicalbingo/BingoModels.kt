package com.api.somoscardoso.musicalbingo

import java.time.Instant
import java.util.UUID

data class CreateBingo(
    val name: String,
    val type: BingoType = BingoType.YEARS,
    val durationSeconds: Int? = null,
    val targetPoints: Int,
    val playbackMode: BingoPlaybackMode = BingoPlaybackMode.MANUAL,
    val deviceId: String? = null,
    val locked: Boolean = false,
    val regionFilters: Set<BingoRegion> = emptySet(),
)

data class BingoSettingsInput(
    val name: String,
    val type: BingoType = BingoType.YEARS,
    val durationSeconds: Int?,
    val targetPoints: Int,
)

data class SongInput(
    val name: String,
    val artist: String,
    val year: Int,
    val region: BingoRegion,
    val link: String? = null,
)

data class BingoLockInput(val locked: Boolean)

data class AvailableBingo(
    val id: Long,
    val name: String,
    val type: BingoType,
    val phase: BingoPhase,
    val playerCount: Int,
    val regionFilters: Set<BingoRegion>,
)

data class JoinBingo(val code: String)

data class AddBingoPlayer(val userId: UUID)

data class AddBingoGuest(val name: String)

data class BingoDeviceInput(val deviceId: String)

data class BingoRoundAction(val roundId: Long)

data class BingoGuessInput(val roundId: Long, val year: Int)

data class BingoScoreInput(val playerId: UUID, val bucket: String, val delta: Int)

data class BingoCandidate(val id: UUID, val name: String)

data class BingoSummary(
    val id: Long,
    val name: String,
    val code: String,
    val type: BingoType,
    val phase: BingoPhase,
    val playerCount: Int,
    val regionFilters: Set<BingoRegion>,
)

data class BingoPlayerView(
    val id: UUID,
    val name: String,
    val scores: Map<String, Int>,
    val bingoCount: Int = 0,
    val guest: Boolean = false,
)

data class BingoRoundView(
    val id: Long,
    val number: Int,
    val bucket: String,
    val startedAt: Instant?,
    val endsAt: Instant?,
    val song: SongInput?,
    val myGuess: Int?,
)

data class BingoRoom(
    val id: Long,
    val name: String,
    val code: String,
    val type: BingoType,
    val durationSeconds: Int?,
    val targetPoints: Int,
    val phase: BingoPhase,
    val isDj: Boolean,
    val mePlayerId: UUID,
    val djPlayerId: UUID,
    val players: List<BingoPlayerView>,
    val buckets: List<String>,
    val winnerIds: List<UUID>,
    val round: BingoRoundView?,
    val remainingSongs: Int,
    val playbackMode: BingoPlaybackMode = BingoPlaybackMode.MANUAL,
    val deviceId: String? = null,
    val playbackError: String? = null,
    val locked: Boolean = false,
    val regionFilters: Set<BingoRegion>,
    val serverTime: Instant,
)

internal object BingoBuckets {
  private const val TOTAL = "TOTAL"

  fun all(type: BingoType): List<String> =
      when (type) {
        BingoType.YEARS -> listOf("UP_TO_1969", "1970_1989", "1990_2009", "2010_PLUS")
        BingoType.TOTAL -> listOf(TOTAL)
      }

  fun of(song: BingoSong, type: BingoType = BingoType.YEARS): String =
      when {
        type == BingoType.TOTAL -> TOTAL
        song.year < 1970 -> "UP_TO_1969"
        song.year < 1990 -> "1970_1989"
        song.year < 2010 -> "1990_2009"
        else -> "2010_PLUS"
      }
}
