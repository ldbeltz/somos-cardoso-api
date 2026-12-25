package com.api.somoscardoso.musicalbingo

import com.api.somoscardoso.player.Player
import com.api.somoscardoso.player.PlayerRepository
import com.api.somoscardoso.user.User
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException

class BingoServiceCoverageTests {
  private val now = Instant.parse("2026-11-25T13:00:00Z")
  private val dj = Player(name = "DJ", user = User(name = "DJ", email = "dj@example.test"))
  private val guest =
      Player(name = "Guest", user = User(name = "Guest", email = "guest@example.test"))
  private val guestWithoutAccount = Player(name = "Secret Santa visitor")
  private val djSubject = requireNotNull(dj.user).id.toString()
  private val guestSubject = requireNotNull(guest.user).id.toString()
  private val room =
      MusicalBingo(
          id = 7,
          name = "Family bingo",
          code = "BINGO",
          type = BingoType.YEARS,
          djId = dj.id,
          targetPoints = 2,
      )
  private val rooms = mockk<MusicalBingoRepository>()
  private val songs = mockk<BingoSongRepository>()
  private val members = mockk<BingoMemberRepository>()
  private val rounds = mockk<BingoRoundRepository>()
  private val guesses = mockk<BingoGuessRepository>()
  private val scores = mockk<BingoScoreRepository>()
  private val players = mockk<PlayerRepository>()
  private val events = mockk<ApplicationEventPublisher>(relaxed = true)
  private val spotify = mockk<com.api.somoscardoso.spotify.SpotifyPlayback>(relaxed = true)
  private val winHistory = mutableListOf<BingoWin>()
  private val wins =
      mockk<BingoWinRepository>(relaxed = true).also { repository ->
        every { repository.save(any<BingoWin>()) } answers
            {
              firstArg<BingoWin>().also {
                it.id = (winHistory.size + 1).toLong()
                winHistory.add(it)
              }
            }
        every { repository.findAllByBingoIdOrderByIdAsc(any()) } answers
            {
              winHistory.filter { it.bingoId == firstArg<Long>() }
            }
      }
  private val gameClock =
      mockk<Clock> {
        every { instant() } returns now
        every { zone } returns ZoneOffset.UTC
      }
  private val service =
      BingoService(
          rooms,
          songs,
          members,
          rounds,
          guesses,
          scores,
          players,
          gameClock,
          events,
          spotify,
          wins,
      )

  @Test
  fun `should leave missing and inactive rooms alone when the timer retries`() {
    every { rooms.lockById(99) } returns null
    every { rooms.lockById(7) } returns room
    assertFalse(service.finishDue(99))
    for (phase in
        listOf(BingoPhase.LOBBY, BingoPhase.PREPARED, BingoPhase.REVEALED, BingoPhase.FINISHED)) {
      room.phase = phase
      assertFalse(service.finishDue(7))
    }
    verify(exactly = 0) { rounds.findFirstByBingoIdOrderByNumberDesc(any()) }
  }

  @Test
  fun `should leave manual rounds and future deadlines open`() {
    room.phase = BingoPhase.PLAYING
    every { rooms.lockById(7) } returns room
    val round =
        BingoRound(
            id = 11,
            bingoId = 7,
            songId = 3,
            number = 1,
            bucket = "1970_1989",
            startedAt = now,
        )
    every { rounds.findFirstByBingoIdOrderByNumberDesc(7) } returnsMany listOf(null, round)
    assertFalse(service.finishDue(7))
    assertFalse(service.finishDue(7))
    round.endsAt = now.plusSeconds(30)
    assertFalse(service.finishDue(7))
    assertEquals(BingoPhase.PLAYING, room.phase)
    assertEquals(null, round.revealedAt)
    verify(exactly = 0) { events.publishEvent(any<BingoChanged>()) }
  }

  @Test
  fun `should list only registered nonmembers for the DJ to add`() {
    every { rooms.findById(7) } returns Optional.of(room)
    every { players.findByUserId(requireNotNull(dj.user).id) } returns dj
    every { members.findAllByBingoId(7) } returns listOf(BingoMember(bingoId = 7, playerId = dj.id))
    every { players.findAll() } returns listOf(dj, guestWithoutAccount, guest)
    assertEquals(
        listOf(BingoCandidate(requireNotNull(guest.user).id, "Guest")),
        service.candidates(7, djSubject),
    )
  }

  @Test
  fun `should reject a join when the room already has 50 players`() {
    every { rooms.findByCode("BINGO") } returns room
    every { players.findByUserId(requireNotNull(guest.user).id) } returns guest
    every { members.findAllByBingoId(7) } returns
        List(50) { BingoMember(bingoId = 7, playerId = UUID.randomUUID()) }
    val error =
        assertThrows(ResponseStatusException::class.java) {
          service.join(guestSubject, JoinBingo("BINGO"))
        }
    assertEquals(HttpStatus.CONFLICT, error.statusCode)
    assertEquals("The room is full", error.reason)
    verify(exactly = 0) { members.save(any<BingoMember>()) }
  }

  @Test
  fun `should reject an empty or invalid administrator catalog`() {
    every { players.findByUserId(requireNotNull(dj.user).id) } returns dj
    val input = CreateBingo("Family", BingoType.YEARS, targetPoints = 2)
    every { songs.drawCatalog() } returns emptyList()
    assertEquals(
        HttpStatus.CONFLICT,
        assertThrows(ResponseStatusException::class.java) { service.create(djSubject, input) }
            .statusCode,
    )
    for (url in
        listOf(
            "https://user:password@example.test/song",
            "ftp://example.test/song",
            "https://bad host",
        )) {
      every { songs.drawCatalog() } returns
          listOf(
              BingoSong(
                  name = "Track",
                  artist = "Band",
                  year = 1977,
                  region = BingoRegion.BRAZIL,
                  link = url,
              )
          )
      assertThrows(ResponseStatusException::class.java) { service.create(djSubject, input) }
    }
    verify(exactly = 0) { rooms.save(any<MusicalBingo>()) }
  }

  @Test
  fun `should reject a principal with no player profile`() {
    val accountId = UUID.randomUUID()
    every { players.findByUserId(accountId) } returns null
    val error =
        assertThrows(ResponseStatusException::class.java) { service.list(accountId.toString()) }
    assertEquals(HttpStatus.UNAUTHORIZED, error.statusCode)
  }

  @Test
  fun `should share only the song count across 30 player refreshes and recheck membership`() {
    spotifyRoom()
    every { rooms.findById(7) } returns Optional.of(room)
    service.checkAccess(7, guestSubject)
    verify(exactly = 0) { songs.drawCatalog() }
    repeat(30) { assertEquals(1, service.room(7, guestSubject).remainingSongs) }
    verify(exactly = 1) { songs.drawCatalog() }
    every { rounds.findFirstByBingoIdOrderByNumberDesc(7) } returns null
    assertEquals(2, service.room(7, guestSubject).remainingSongs)
    service.expireCounts()
    verify(exactly = 2) { songs.drawCatalog() }
    every { gameClock.instant() } returns now.plusSeconds(11)
    service.expireCounts()
    assertEquals(2, service.room(7, guestSubject).remainingSongs)
    verify(exactly = 3) { songs.drawCatalog() }
    every { members.findByBingoIdAndPlayerId(7, guest.id) } returns null
    assertThrows(ResponseStatusException::class.java) { service.checkAccess(7, guestSubject) }
    assertThrows(ResponseStatusException::class.java) { service.room(7, guestSubject) }
  }

  private fun spotifyRoom(): BingoRound {
    every { scores.save(any<BingoScore>()) } answers { firstArg() }
    room.playbackMode = BingoPlaybackMode.SPOTIFY
    room.deviceId = "computer"
    every { rooms.lockById(7) } returns room
    every { players.findByUserId(requireNotNull(dj.user).id) } returns dj
    every { players.findByUserId(requireNotNull(guest.user).id) } returns guest
    every { players.findById(dj.id) } returns Optional.of(dj)
    every { players.findAllById(any<List<UUID>>()) } returns listOf(dj, guest)
    every { members.findAllByBingoId(7) } returns
        listOf(
            BingoMember(bingoId = 7, playerId = dj.id),
            BingoMember(bingoId = 7, playerId = guest.id),
        )
    every { members.findByBingoIdAndPlayerId(7, guest.id) } returns
        BingoMember(bingoId = 7, playerId = guest.id)
    every { scores.findAllByBingoId(7) } returns emptyList()
    every { guesses.findByRoundIdAndPlayerId(any(), any()) } returns null
    every { guesses.findAllByRoundId(11) } returns emptyList()
    every { songs.drawCatalog() } answers
        {
          listOf(
              songs.getReferenceById(3),
              BingoSong(
                  id = 4,
                  name = "Other",
                  artist = "Band",
                  year = 2000,
                  region = BingoRegion.BRAZIL,
              ),
          )
        }
    every { rounds.findAllByBingoIdOrderByNumberAsc(7) } answers
        {
          listOfNotNull(rounds.findFirstByBingoIdOrderByNumberDesc(7))
        }
    every { songs.getReferenceById(3) } returns
        BingoSong(
            id = 3,
            name = "Song",
            artist = "Artist",
            year = 1984,
            region = BingoRegion.BRAZIL,
            link = "https://open.spotify.com/track/1234567890123456789012",
        )
    val round = BingoRound(id = 11, bingoId = 7, songId = 3, number = 1, bucket = "1970_1989")
    every { rounds.findFirstByBingoIdOrderByNumberDesc(7) } returns round
    return round
  }

  @Test
  fun `should control Spotify start pause timed retries and close guesses without revealing on a failed stop`() {
    val round = spotifyRoom()
    room.phase = BingoPhase.PREPARED
    room.durationSeconds = 30
    every { spotify.play(any(), any(), any()) } throws ResponseStatusException(HttpStatus.NOT_FOUND)
    assertThrows(ResponseStatusException::class.java) {
      service.start(7, djSubject, BingoRoundAction(11))
    }
    assertEquals(BingoPhase.PREPARED, room.phase)
    assertEquals(null, round.startedAt)
    every { spotify.play(any(), any(), any()) } returns Unit
    assertEquals(BingoPhase.PLAYING, service.start(7, djSubject, BingoRoundAction(11)).phase)
    verify {
      spotify.play(requireNotNull(dj.user).id, "computer", "spotify:track:1234567890123456789012")
    }
    assertEquals(now.plusSeconds(30), round.endsAt)
    round.endsAt = now
    every { spotify.pause(any(), any()) } throws
        ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS)
    assertFalse(service.finishDue(7))
    assertEquals(null, round.revealedAt)
    assertEquals(BingoPhase.PLAYING, room.phase)
    assertThrows(ResponseStatusException::class.java) {
      service.guess(7, guestSubject, BingoGuessInput(11, 1984))
    }
    val errorState = service.finish(7, djSubject, BingoRoundAction(11))
    org.junit.jupiter.api.Assertions.assertNotNull(errorState.playbackError)
    round.endsAt = null
    service.finish(7, djSubject, BingoRoundAction(11))
    assertEquals(now, round.endsAt)
    every { spotify.pause(any(), any()) } returns Unit
    org.junit.jupiter.api.Assertions.assertTrue(service.finishDue(7))
    assertEquals(now, round.revealedAt)
    assertEquals(null, room.playbackError)
    assertEquals(BingoPhase.REVEALED, service.finish(7, djSubject, BingoRoundAction(11)).phase)
    assertFalse(service.finishDue(7))
  }

  @Test
  fun `should restrict device changes to the DJ outside playback and hide device details from players`() {
    spotifyRoom()
    room.phase = BingoPhase.PREPARED
    assertThrows(ResponseStatusException::class.java) {
      service.device(7, guestSubject, BingoDeviceInput("pc"))
    }
    assertEquals("pc", service.device(7, djSubject, BingoDeviceInput("pc")).deviceId)
    every { rooms.findById(7) } returns Optional.of(room)
    assertEquals(null, service.room(7, guestSubject).deviceId)
    room.phase = BingoPhase.PLAYING
    assertThrows(ResponseStatusException::class.java) {
      service.device(7, djSubject, BingoDeviceInput("pc"))
    }
    room.phase = BingoPhase.LOBBY
    room.playbackMode = BingoPlaybackMode.MANUAL
    assertThrows(ResponseStatusException::class.java) {
      service.device(7, djSubject, BingoDeviceInput("pc"))
    }
    val controller = BingoController(service, mockk())
    room.playbackMode = BingoPlaybackMode.SPOTIFY
    assertEquals(
        "new",
        controller
            .device(7, java.security.Principal { djSubject }, BingoDeviceInput("new"))
            .deviceId,
    )
    val round = rounds.findFirstByBingoIdOrderByNumberDesc(7)!!
    room.phase = BingoPhase.PLAYING
    dj.user = null
    service.finish(7, java.security.Principal { djSubject }.name, BingoRoundAction(round.id!!))
    org.junit.jupiter.api.Assertions.assertNotNull(room.playbackError)
  }

  @Test
  fun `should validate Spotify tracks and device before creating a room`() {
    spotifyRoom()
    val track =
        BingoSong(
            name = "Track",
            artist = "Band",
            year = 1984,
            region = BingoRegion.BRAZIL,
            link = "https://open.spotify.com/track/1234567890123456789012",
        )
    val input =
        CreateBingo(
            "Family",
            BingoType.YEARS,
            targetPoints = 3,
            playbackMode = BingoPlaybackMode.SPOTIFY,
            deviceId = "pc",
        )
    assertThrows(ResponseStatusException::class.java) {
      service.create(djSubject, input.copy(deviceId = null))
    }
    every { songs.drawCatalog() } returns listOf(track.also { it.link = null })
    assertThrows(ResponseStatusException::class.java) { service.create(djSubject, input) }
    track.link = "https://open.spotify.com/track/1234567890123456789012"
    every { rooms.save(any<MusicalBingo>()) } answers
        {
          firstArg<MusicalBingo>().also { it.id = 7 }
        }
    every { members.save(any<BingoMember>()) } answers { firstArg() }
    assertEquals(BingoPlaybackMode.SPOTIFY, service.create(djSubject, input).playbackMode)
  }

  @Test
  fun `should finish the final song and award correct guesses exactly once after recovering a pause`() {
    val round = spotifyRoom()
    room.phase = BingoPhase.PLAYING
    round.startedAt = now.minusSeconds(30)
    round.endsAt = now
    every { songs.drawCatalog() } answers { listOf(songs.getReferenceById(3)) }
    every { guesses.findAllByRoundId(11) } returns
        listOf(BingoGuess(roundId = 11, playerId = guest.id, year = 1984))
    every { scores.findByBingoIdAndPlayerIdAndBucket(7, guest.id, "1970_1989") } returns null
    var saved: BingoScore? = null
    every { scores.save(any<BingoScore>()) } answers { firstArg<BingoScore>().also { saved = it } }
    every { scores.findAllByBingoId(7) } answers { listOfNotNull(saved) }
    every { spotify.pause(any(), any()) } throws ResponseStatusException(HttpStatus.BAD_GATEWAY)
    assertFalse(service.finishDue(7))
    assertFalse(service.finishDue(7))
    verify(exactly = 1) { events.publishEvent(any<BingoChanged>()) }
    verify(exactly = 0) { scores.save(any<BingoScore>()) }
    every { spotify.pause(any(), any()) } returns Unit
    org.junit.jupiter.api.Assertions.assertTrue(service.finishDue(7))
    val completed = service.finish(7, djSubject, BingoRoundAction(11))
    assertEquals(BingoPhase.FINISHED, completed.phase)
    assertEquals(null, completed.playbackError)
    assertEquals(now, round.revealedAt)
    assertEquals(1, completed.players.first { it.id == guest.id }.scores["1970_1989"])
    assertFalse(service.finishDue(7))
    verify(exactly = 1) { scores.save(any<BingoScore>()) }
  }

  @Test
  fun `should let only the DJ edit settings between rounds and preserve playback configuration`() {
    val round = spotifyRoom()
    val input = BingoSettingsInput("Updated room", BingoType.YEARS, 45, 5)
    assertEquals(
        HttpStatus.FORBIDDEN,
        assertThrows(ResponseStatusException::class.java) {
              service.settings(7, guestSubject, input)
            }
            .statusCode,
    )
    for (phase in listOf(BingoPhase.PREPARED, BingoPhase.PLAYING, BingoPhase.FINISHED)) {
      room.phase = phase
      assertEquals(
          HttpStatus.CONFLICT,
          assertThrows(ResponseStatusException::class.java) {
                service.settings(7, djSubject, input)
              }
              .statusCode,
      )
    }
    room.phase = BingoPhase.REVEALED
    val updated = service.settings(7, djSubject, input)
    assertEquals("Updated room", updated.name)
    assertEquals(45, updated.durationSeconds)
    assertEquals(5, updated.targetPoints)
    assertEquals(BingoPlaybackMode.SPOTIFY, updated.playbackMode)
    assertEquals("computer", updated.deviceId)
    for (bad in
        listOf(
            input.copy(name = " "),
            input.copy(durationSeconds = 36),
            input.copy(targetPoints = 0),
            input.copy(targetPoints = 101),
        )) {
      assertEquals(
          HttpStatus.BAD_REQUEST,
          assertThrows(ResponseStatusException::class.java) { service.settings(7, djSubject, bad) }
              .statusCode,
      )
    }
    val manual = service.settings(7, djSubject, input.copy(durationSeconds = null))
    assertEquals(BingoType.YEARS, manual.type)
    assertEquals(null, manual.durationSeconds)
    every { scores.findAllByBingoId(7) } returns
        listOf(BingoScore(bingoId = 7, playerId = guest.id, bucket = "1970_1989", points = 3))
    val updatedTarget = service.settings(7, djSubject, input.copy(targetPoints = 2))
    assertEquals(BingoPhase.REVEALED, updatedTarget.phase)
    assertEquals(1, updatedTarget.players.first { it.id == guest.id }.bingoCount)
    assertEquals(0, updatedTarget.players.first { it.id == guest.id }.scores["1970_1989"])
  }

  @Test
  fun `should refuse deletion if Spotify cannot stop and delete dependent data in order once stopped`() {
    spotifyRoom()
    room.phase = BingoPhase.PLAYING
    every { spotify.pause(any(), any()) } throws ResponseStatusException(HttpStatus.BAD_GATEWAY)
    assertThrows(ResponseStatusException::class.java) { service.delete(7, guestSubject) }
    assertEquals(
        HttpStatus.CONFLICT,
        assertThrows(ResponseStatusException::class.java) { service.delete(7, djSubject) }
            .statusCode,
    )
    verify(exactly = 0) { scores.deleteForRoom(any()) }
    every { spotify.pause(any(), any()) } returns Unit
    every { scores.deleteForRoom(7) } returns 1
    every { guesses.deleteForRoom(7) } returns 1
    every { rounds.deleteForRoom(7) } returns 1
    every { members.deleteForRoom(7) } returns 2
    every { players.deleteBingoGuests(7) } returns 0
    every { rooms.delete(room) } returns Unit
    every { rooms.flush() } returns Unit
    service.delete(7, djSubject)
    io.mockk.verifyOrder {
      scores.deleteForRoom(7)
      guesses.deleteForRoom(7)
      rounds.deleteForRoom(7)
      members.deleteForRoom(7)
      players.deleteBingoGuests(7)
      rooms.delete(room)
      rooms.flush()
    }
    room.playbackMode = BingoPlaybackMode.MANUAL
    service.delete(7, djSubject)
    for (phase in
        listOf(BingoPhase.LOBBY, BingoPhase.PREPARED, BingoPhase.REVEALED, BingoPhase.FINISHED)) {
      room.phase = phase
      service.delete(7, djSubject)
    }
  }
}
