package com.api.somoscardoso.musicalbingo

import jakarta.persistence.*
import java.time.Instant
import java.util.UUID
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes

enum class BingoRegion {
  BRAZIL,
  LATAM,
  NORTH_AMERICA,
  EUROPE,
  ASIA_EASTERN,
}

enum class BingoType {
  YEARS,
  TOTAL,
}

enum class BingoPlaybackMode {
  MANUAL,
  SPOTIFY,
}

enum class BingoPhase {
  LOBBY,
  PREPARED,
  PLAYING,
  REVEALED,
  FINISHED,
}

@Entity
@Table(name = "songs")
class BingoSong(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,
    @Column(nullable = false, length = 200) var name: String,
    @Column(nullable = false, length = 200) var artist: String,
    @Column(name = "release_year", nullable = false) var year: Int,
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 32)
    var region: BingoRegion,
    @Column(length = 2048) var link: String? = null,
)

@Entity
@Table(name = "musical_bingos")
class MusicalBingo(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,
    @Column(nullable = false, length = 120) var name: String,
    @Column(nullable = false, unique = true, length = 12) var code: String,
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 16)
    var type: BingoType,
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, columnDefinition = "char(36)")
    var djId: UUID,
    @Column(nullable = false) var targetPoints: Int,
    var durationSeconds: Int? = null,
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 16)
    var phase: BingoPhase = BingoPhase.LOBBY,
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 16)
    var playbackMode: BingoPlaybackMode = BingoPlaybackMode.MANUAL,
    @Column(length = 200) var deviceId: String? = null,
    @Column(length = 300) var playbackError: String? = null,
    @Column(nullable = false) var locked: Boolean = false,
    @ElementCollection
    @CollectionTable(name = "musical_bingo_regions", joinColumns = [JoinColumn(name = "bingo_id")])
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "region", nullable = false, length = 32)
    var regionFilters: MutableSet<BingoRegion> = mutableSetOf(),
)

@Entity
@Table(name = "musical_bingo_members")
class BingoMember(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,
    @Column(nullable = false) var bingoId: Long,
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, columnDefinition = "char(36)")
    var playerId: UUID,
)

@Entity
@Table(name = "musical_bingo_rounds")
class BingoRound(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,
    @Column(nullable = false) var bingoId: Long,
    @Column(nullable = false) var songId: Long,
    @Column(name = "round_number", nullable = false) var number: Int,
    @Column(nullable = false, length = 32) var bucket: String,
    var startedAt: Instant? = null,
    var endsAt: Instant? = null,
    var revealedAt: Instant? = null,
)

@Entity
@Table(name = "musical_bingo_guesses")
class BingoGuess(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,
    @Column(nullable = false) var roundId: Long,
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, columnDefinition = "char(36)")
    var playerId: UUID,
    @Column(name = "guess_year", nullable = false) var year: Int,
)

@Entity
@Table(name = "musical_bingo_scores")
class BingoScore(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,
    @Column(nullable = false) var bingoId: Long,
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, columnDefinition = "char(36)")
    var playerId: UUID,
    @Column(nullable = false, length = 32) var bucket: String,
    @Column(nullable = false) var points: Int = 0,
)

@Entity
@Table(name = "musical_bingo_wins")
class BingoWin(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,
    @Column(nullable = false) var bingoId: Long,
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, columnDefinition = "char(36)")
    var playerId: UUID,
    var roundId: Long?,
    @Column(nullable = false) var occurredAt: Instant,
)
