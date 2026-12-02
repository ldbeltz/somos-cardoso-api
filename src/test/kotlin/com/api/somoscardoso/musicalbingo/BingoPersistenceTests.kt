package com.api.somoscardoso.musicalbingo

import com.api.somoscardoso.player.Player
import com.api.somoscardoso.player.PlayerRepository
import jakarta.persistence.EntityManager
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.transaction.annotation.Transactional

@SpringBootTest(
    properties =
        [
            "spring.datasource.url=jdbc:h2:mem:auth;MODE=MySQL;DB_CLOSE_DELAY=-1",
            "spring.datasource.driver-class-name=org.h2.Driver",
            "spring.datasource.username=sa",
            "spring.datasource.password=",
            "spring.flyway.enabled=false",
            "spring.jpa.hibernate.ddl-auto=create-drop",
            "GOOGLE_CLIENT_ID=",
            "GOOGLE_CLIENT_SECRET=",
        ]
)
@AutoConfigureMockMvc
@Transactional
class BingoPersistenceTests {
  @Autowired lateinit var players: PlayerRepository
  @Autowired lateinit var songs: BingoSongRepository
  @Autowired lateinit var rooms: MusicalBingoRepository
  @Autowired lateinit var members: BingoMemberRepository
  @Autowired lateinit var rounds: BingoRoundRepository
  @Autowired lateinit var guesses: BingoGuessRepository
  @Autowired lateinit var scores: BingoScoreRepository
  @Autowired lateinit var entityManager: EntityManager
  @Autowired lateinit var spotifyAccounts: com.api.somoscardoso.spotify.SpotifyAccountRepository

  @Test
  fun `should reload a game from its song catalog, UUID players, rounds, guesses, and scores`() {
    val dj = players.save(Player(name = "DJ"))
    val member = players.save(Player(name = "Player"))
    val first =
        songs.save(
            BingoSong(name = "First", artist = "Band", year = 1977, region = BingoRegion.LATAM)
        )
    val second =
        songs.save(
            BingoSong(name = "Second", artist = "Band", year = 1989, region = BingoRegion.BRAZIL)
        )
    val firstId = requireNotNull(first.id)
    val secondId = requireNotNull(second.id)
    val bingoId =
        requireNotNull(
            rooms
                .save(
                    MusicalBingo(
                        name = "Family bingo",
                        code = "MUSIC1",
                        type = BingoType.YEARS,
                        djId = dj.id,
                        targetPoints = 2,
                        durationSeconds = 30,
                        phase = BingoPhase.PLAYING,
                    )
                )
                .id
        )
    members.save(BingoMember(bingoId = bingoId, playerId = dj.id))
    members.save(BingoMember(bingoId = bingoId, playerId = member.id))
    val now = Instant.parse("2026-11-25T13:00:00Z")
    val playedRound =
        rounds.save(
            BingoRound(
                bingoId = bingoId,
                songId = firstId,
                number = 1,
                bucket = "1970_1989",
                startedAt = now.minusSeconds(90),
                endsAt = now.minusSeconds(60),
                revealedAt = now.minusSeconds(60),
            )
        )
    val activeRound =
        rounds.save(
            BingoRound(
                bingoId = bingoId,
                songId = secondId,
                number = 2,
                bucket = "1970_1989",
                startedAt = now.minusSeconds(30),
                endsAt = now,
            )
        )
    val playedRoundId = requireNotNull(playedRound.id)
    guesses.save(BingoGuess(roundId = playedRoundId, playerId = member.id, year = 1977))
    scores.save(
        BingoScore(bingoId = bingoId, playerId = member.id, bucket = "1970_1989", points = 1)
    )
    entityManager.flush()
    entityManager.clear()

    assertEquals(
        listOf(firstId, secondId),
        songs.findAll().map { it.id },
    )
    assertEquals(bingoId, rooms.findByCode("MUSIC1")?.id)
    assertEquals(dj.id, rooms.lockById(bingoId)?.djId)
    assertEquals(listOf(bingoId), rooms.findAllByPhase(BingoPhase.PLAYING).map { it.id })
    assertEquals(listOf(bingoId), rooms.findAllByPhaseNot(BingoPhase.FINISHED).map { it.id })
    assertEquals(
        setOf(dj.id, member.id),
        members.findAllByBingoId(bingoId).map { it.playerId }.toSet(),
    )
    assertEquals(member.id, members.findByBingoIdAndPlayerId(bingoId, member.id)?.playerId)
    assertEquals(listOf(bingoId), members.findAllByPlayerId(member.id).map { it.bingoId })
    assertEquals(
        listOf(playedRound.id, activeRound.id),
        rounds.findAllByBingoIdOrderByNumberAsc(bingoId).map { it.id },
    )
    assertEquals(activeRound.id, rounds.findFirstByBingoIdOrderByNumberDesc(bingoId)?.id)
    assertEquals(
        listOf(activeRound.id),
        rounds
            .findTop50ByEndsAtLessThanEqualAndRevealedAtIsNullAndStartedAtIsNotNullOrderByEndsAtAsc(
                now
            )
            .map { it.id },
    )
    assertEquals(listOf(1977), guesses.findAllByRoundId(playedRoundId).map { it.year })
    assertEquals(1977, guesses.findByRoundIdAndPlayerId(playedRoundId, member.id)?.year)
    assertNull(guesses.findByRoundIdAndPlayerId(playedRoundId, dj.id))
    assertEquals(listOf(1), scores.findAllByBingoId(bingoId).map { it.points })
    assertEquals(
        1,
        scores.findByBingoIdAndPlayerIdAndBucket(bingoId, member.id, "1970_1989")?.points,
    )
  }

  @Test
  fun `should persist linked Spotify accounts by user UUID and lock them for refresh`() {
    val dj =
        players.save(
            Player(
                name = "Spotify DJ",
                user =
                    com.api.somoscardoso.user.User(
                        name = "Spotify DJ",
                        email = "spotify-persistence@example.test",
                    ),
            )
        )
    val id = requireNotNull(dj.user).id
    val account =
        com.api.somoscardoso.spotify.SpotifyAccount(
            id,
            "encrypted-access",
            "encrypted-refresh",
            Instant.parse("2026-11-25T00:00:00Z"),
            "Spotify DJ",
            true,
        )
    spotifyAccounts.saveAndFlush(account)
    entityManager.clear()
    val reloaded = requireNotNull(spotifyAccounts.findLockedByUserId(id))
    assertEquals(id, reloaded.userId)
    assertEquals("encrypted-refresh", reloaded.refreshToken)
    assertEquals("Spotify DJ", reloaded.displayName)
    assertEquals(true, reloaded.premium)
    reloaded.accessToken = "rotated-access"
    entityManager.flush()
    entityManager.clear()
    assertEquals("rotated-access", spotifyAccounts.findById(id).orElseThrow().accessToken)
    spotifyAccounts.deleteById(id)
    entityManager.flush()
    assertEquals(false, spotifyAccounts.existsById(id))
  }
}
