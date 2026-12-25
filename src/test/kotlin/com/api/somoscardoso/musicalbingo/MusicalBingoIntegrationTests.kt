package com.api.somoscardoso.musicalbingo

import com.api.somoscardoso.player.Player
import com.api.somoscardoso.player.PlayerRepository
import com.api.somoscardoso.user.User
import com.jayway.jsonpath.DocumentContext
import com.jayway.jsonpath.JsonPath
import jakarta.persistence.EntityManager
import jakarta.servlet.AsyncEvent
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.http.MediaType
import org.springframework.mock.web.MockAsyncContext
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate

@SpringBootTest(
    properties =
        [
            "spring.datasource.url=jdbc:h2:mem:musical-bingo;MODE=MySQL;DB_CLOSE_DELAY=-1",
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
class MusicalBingoIntegrationTests {
  @Autowired lateinit var mvc: MockMvc
  @Autowired lateinit var entityManager: EntityManager
  @Autowired lateinit var catalog: BingoSongRepository
  @Autowired lateinit var players: PlayerRepository
  @Autowired lateinit var clock: BingoTestClock
  @Autowired lateinit var timer: BingoRoundTimer
  @Autowired lateinit var updates: BingoUpdates
  @Autowired lateinit var events: ApplicationEventPublisher
  @Autowired lateinit var transactions: PlatformTransactionManager

  private val base = "/api/v1/musical-bingos"

  @TestConfiguration
  class ClockConfiguration {
    @Bean @Primary fun bingoTestClock() = BingoTestClock()
  }

  class BingoTestClock : Clock() {
    val time = AtomicReference(Instant.parse("2026-01-01T00:00:00Z"))

    override fun instant(): Instant = time.get()

    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = Clock.fixed(instant(), zone)
  }

  @BeforeEach
  fun resetClock() {
    clock.time.set(Instant.parse("2026-01-01T00:00:00Z"))
  }

  @Test
  fun `should create a room for a regular user and limit member and DJ operations`() {
    val dj = player("DJ")
    val guest = player("Guest")
    val extra = player("Extra")
    mvc.perform(get(base)).andExpect(status().isUnauthorized)
    mvc.perform(
            post(base)
                .with(user(subject(dj)))
                .contentType(MediaType.APPLICATION_JSON)
                .content(config())
        )
        .andExpect(status().isForbidden)
    val room = create(dj)
    val path = "$base/${room.id}"
    getAs(dj, "$base/${Long.MAX_VALUE}").andExpect(status().isNotFound)
    send(dj, "$base/${Long.MAX_VALUE}/rounds/prepare").andExpect(status().isNotFound)
    send(guest, "$base/join", """{"code":"MISSING"}""").andExpect(status().isNotFound)
    send(dj, "$path/rounds/prepare").andExpect(status().isConflict)
    send(dj, "$path/players", """{"userId":"${UUID.randomUUID()}"}""")
        .andExpect(status().isNotFound)
    getAs(guest, base).andExpect(content().json("[]"))
    getAs(guest, path).andExpect(status().isForbidden)
    mvc.perform(get("$path/events").accept(MediaType.TEXT_EVENT_STREAM).with(user(subject(guest))))
        .andExpect(status().isForbidden)
    getAs(dj, "$path/candidates")
        .andExpect(status().isOk)
        .andExpect(jsonPath("$[?(@.id == '${extra.user!!.id}')]").isNotEmpty)
        .andExpect(jsonPath("$[*].email").isEmpty)
    send(guest, "$base/join", """{"code":" ${room.code.lowercase()} "}""")
        .andExpect(status().isOk)
        .andExpect(jsonPath("$.isDj").value(false))
        .andExpect(jsonPath("$.players.length()").value(2))
    send(guest, "$base/join", """{"code":"${room.code}"}""")
        .andExpect(status().isOk)
        .andExpect(jsonPath("$.players.length()").value(2))
    getAs(guest, base).andExpect(jsonPath("$[0].id").value(room.id))
    getAs(guest, "$path/candidates").andExpect(status().isForbidden)
    send(guest, "$path/players", """{"userId":"${extra.user!!.id}"}""")
        .andExpect(status().isForbidden)
    send(guest, "$path/rounds/prepare").andExpect(status().isForbidden)
    send(guest, "$path/rounds/start", round(1)).andExpect(status().isForbidden)
    send(guest, "$path/rounds/finish", round(1)).andExpect(status().isForbidden)
    send(guest, "$path/scores", score(guest, "1990_2009", 1)).andExpect(status().isForbidden)
    send(dj, "$path/players", """{"userId":"${extra.user!!.id}"}""")
        .andExpect(status().isOk)
        .andExpect(jsonPath("$.players.length()").value(3))
    getAs(extra, path).andExpect(jsonPath("$.mePlayerId").value(extra.id.toString()))
    send(dj, "$path/scores", score(dj, "1990_2009", 1)).andExpect(status().isBadRequest)
    send(dj, "$path/scores", score(guest, "EUROPE", 1)).andExpect(status().isBadRequest)
    send(dj, "$path/scores", score(guest, "1990_2009", 0)).andExpect(status().isBadRequest)
    send(dj, "$path/scores", score(guest, "1990_2009", -1)).andExpect(status().isBadRequest)
    send(dj, "$path/scores", score(guest, "1990_2009", 3))
        .andExpect(status().isOk)
        .andExpect(jsonPath("$.phase").value("LOBBY"))
        .andExpect(jsonPath("$.winnerIds[0]").value(guest.id.toString()))
  }

  @Test
  fun `should hide the song until reveal and score exact year guesses once in their decade group`() {
    val dj = player("Host")
    val ada = player("Ada")
    val ben = player("Ben")
    val room = create(dj, config(target = 1))
    val path = "$base/${room.id}"
    join(ada, room)
    join(ben, room)
    send(dj, "$path/rounds/start", round(1)).andExpect(status().isConflict)
    val prepared =
        send(dj, "$path/rounds/prepare")
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.phase").value("PREPARED"))
            .andExpect(jsonPath("$.round.song.year").value(1999))
            .andExpect(jsonPath("$.round.bucket").value("1990_2009"))
    val roundId = prepared.json().read<Number>("$.round.id").toLong()
    getAs(ada, path).andExpect(jsonPath("$.round.song").isEmpty)
    send(dj, "$path/rounds/finish", round(roundId)).andExpect(status().isConflict)
    send(ada, "$path/guess", guess(roundId, 1999)).andExpect(status().isConflict)
    send(dj, "$path/rounds/start", round(roundId))
        .andExpect(status().isOk)
        .andExpect(jsonPath("$.phase").value("PLAYING"))
        .andExpect(jsonPath("$.round.startedAt").exists())
        .andExpect(jsonPath("$.round.endsAt").isEmpty)
    send(dj, "$path/scores", score(ben, "1990_2009", 1)).andExpect(status().isConflict)
    getAs(ada, path).andExpect(jsonPath("$.round.song").isEmpty)
    send(dj, "$path/guess", guess(roundId, 1999)).andExpect(status().isForbidden)
    send(ada, "$path/guess", guess(roundId, 1899)).andExpect(status().isBadRequest)
    send(ada, "$path/guess", guess(roundId, 1998)).andExpect(status().isOk)
    send(ada, "$path/guess", guess(roundId, 1999))
        .andExpect(jsonPath("$.round.myGuess").value(1999))
    getAs(ben, path).andExpect(jsonPath("$.round.myGuess").isEmpty)
    send(ben, "$path/guess", guess(roundId, 1999)).andExpect(status().isOk)
    val result =
        send(dj, "$path/rounds/finish", round(roundId))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.phase").value("FINISHED"))
            .andExpect(jsonPath("$.round.song.year").value(1999))
            .andExpect(jsonPath("$.winnerIds.length()").value(2))
            .json()
    assertEquals(
        setOf(ada.id.toString(), ben.id.toString()),
        result.read<List<String>>("$.winnerIds").toSet(),
    )
    assertEquals(0, points(result, ada, "1990_2009"))
    assertEquals(0, points(result, ben, "1990_2009"))
    send(dj, "$path/rounds/finish", round(roundId)).andExpect(status().isOk)
    send(dj, "$path/rounds/prepare").andExpect(status().isConflict)
    getAs(ada, path).andExpect(jsonPath("$.round.song.year").value(1999))
  }

  @Test
  fun `should count exact years from different ranges together only in total points rooms`() {
    val dj = player("Total DJ")
    val ada = player("Total Ada")
    val ben = player("Total Ben")
    val room = create(dj, config(type = "TOTAL", target = 2, songs = "$track,$secondTrack"))
    val path = "$base/${room.id}"
    entityManager.flush()
    entityManager.clear()
    getAs(ada, "$base/available").andExpect(jsonPath("$[0].type").value("TOTAL"))
    join(ada, room)
    join(ben, room)
    getAs(ada, path)
        .andExpect(jsonPath("$.type").value("TOTAL"))
        .andExpect(jsonPath("$.buckets.length()").value(1))
        .andExpect(jsonPath("$.buckets[0]").value("TOTAL"))
        .andExpect(jsonPath("$.players[0].scores.1990_2009").doesNotExist())
    send(dj, "$path/scores", score(ben, "1990_2009", 1)).andExpect(status().isBadRequest)
    send(dj, "$path/scores", score(ben, "TOTAL", 1)).andExpect(status().isOk)
    assertEquals(1, points(getAs(ben, path).json(), ben, "TOTAL"))
    send(dj, "$path/scores", score(ben, "TOTAL", -1)).andExpect(status().isOk)

    val years = mutableSetOf<Int>()
    repeat(2) { index ->
      val prepared =
          send(dj, "$path/rounds/prepare")
              .andExpect(status().isOk)
              .andExpect(jsonPath("$.round.bucket").value("TOTAL"))
              .json()
      val roundId = prepared.read<Number>("$.round.id").toLong()
      val year = prepared.read<Int>("$.round.song.year")
      assertTrue(years.add(year))
      send(dj, "$path/rounds/start", round(roundId)).andExpect(status().isOk)
      getAs(ada, path).andExpect(jsonPath("$.round.song").doesNotExist())
      send(ada, "$path/guess", guess(roundId, year)).andExpect(status().isOk)
      send(ben, "$path/guess", guess(roundId, if (index == 0) year else year - 1))
          .andExpect(status().isOk)
      val result = send(dj, "$path/rounds/finish", round(roundId)).andExpect(status().isOk).json()
      assertEquals(if (index == 0) 1 else 0, points(result, ada, "TOTAL"))
      assertEquals(1, points(result, ben, "TOTAL"))
      assertEquals(
          if (index == 0) emptyList<String>() else listOf(ada.id.toString()),
          result.read<List<String>>("$.winnerIds"),
      )
    }
    assertEquals(setOf(1999, 2015), years)
    val final = getAs(ada, path).andExpect(jsonPath("$.phase").value("FINISHED")).json()
    val winner =
        final.read<List<Map<String, Any>>>("$.players").single { it["id"] == ada.id.toString() }
    assertEquals(1, (winner["bingoCount"] as Number).toInt())
  }

  @Test
  fun `should use year buckets and allow point changes between rounds without reusing a song`() {
    val dj = player("Selector")
    val guest = player("Listener")
    val room = create(dj, config(songs = "$track,$secondTrack", target = 4))
    val path = "$base/${room.id}"
    join(guest, room)
    val drawn = mutableSetOf<String>()
    val buckets = mutableSetOf<String>()
    repeat(2) { index ->
      val ready = send(dj, "$path/rounds/prepare").andExpect(status().isOk).json()
      val songName = ready.read<String>("$.round.song.name")
      val region = ready.read<String>("$.round.bucket")
      val year = ready.read<Int>("$.round.song.year")
      val roundId = ready.read<Number>("$.round.id").toLong()
      assertTrue(drawn.add(songName))
      assertTrue(buckets.add(region))
      send(dj, "$path/rounds/start", round(roundId)).andExpect(status().isOk)
      send(guest, "$path/guess", guess(roundId, if (index == 0) year else year - 1))
          .andExpect(status().isOk)
      send(dj, "$path/rounds/finish", round(roundId))
          .andExpect(jsonPath("$.phase").value(if (index == 0) "REVEALED" else "FINISHED"))
          .andExpect(jsonPath("$.winnerIds").isEmpty)
      if (index == 0) {
        assertEquals(1, points(getAs(dj, path).json(), guest, region))
        val added =
            send(dj, "$path/scores", score(guest, region, 2)).andExpect(status().isOk).json()
        assertEquals(3, points(added, guest, region))
        val removed =
            send(dj, "$path/scores", score(guest, region, -1)).andExpect(status().isOk).json()
        assertEquals(2, points(removed, guest, region))
      }
    }
    assertEquals(setOf("1990_2009", "2010_PLUS"), buckets)
    send(dj, "$path/rounds/prepare").andExpect(status().isConflict)
  }

  @Test
  fun `should send committed refresh events only for the subscribed room`() {
    val dj = player("SSE DJ")
    val first = create(dj)
    val second = create(dj)
    val firstStream = openStream(dj, first)
    val secondStream = openStream(dj, second)
    val firstAsync = firstStream.request.asyncContext as MockAsyncContext
    val secondAsync = secondStream.request.asyncContext as MockAsyncContext
    val transaction =
        TransactionTemplate(transactions).apply {
          propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        }
    try {
      transaction.executeWithoutResult {
        events.publishEvent(BingoChanged(second.id))
        it.setRollbackOnly()
      }
      transaction.executeWithoutResult { events.publishEvent(BingoChanged(first.id)) }
      updates.flush()
      // The scheduled flush may already have claimed the event before the manual flush.
      val deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos()
      while (
          firstStream.response.contentAsString.split("event:room").size - 1 == 1 &&
              System.nanoTime() < deadline
      ) Thread.sleep(10)
      assertEquals(2, firstStream.response.contentAsString.split("event:room").size - 1)
      assertEquals(1, secondStream.response.contentAsString.split("event:room").size - 1)
      updates.keepAlive()
      assertTrue(secondStream.response.contentAsString.contains(":keep-alive"))
      firstAsync.listeners.forEach { it.onTimeout(AsyncEvent(firstAsync)) }
      secondAsync.listeners.forEach {
        it.onError(AsyncEvent(secondAsync, IOException("lost client")))
      }
      val before = firstStream.response.contentAsString to secondStream.response.contentAsString
      updates.keepAlive()
      assertEquals(
          before,
          firstStream.response.contentAsString to secondStream.response.contentAsString,
      )
    } finally {
      firstAsync.complete()
      secondAsync.complete()
    }
  }

  private fun openStream(dj: Player, room: RoomRef) =
      mvc.perform(
              get("$base/${room.id}/events")
                  .accept(MediaType.TEXT_EVENT_STREAM)
                  .with(user(subject(dj))),
          )
          .andExpect(status().isOk)
          .andExpect(request().asyncStarted())
          .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
          .andExpect(header().string("Cache-Control", "no-store, no-transform"))
          .andReturn()
          .also { assertTrue(it.response.contentAsString.contains("data:refresh")) }

  @Test
  fun `should close timed rounds at the deadline and preserve results on retries`() {
    val dj = player("Timer DJ")
    val guest = player("Timer guest")
    val late = player("Late guest")
    val room = create(dj, config(duration = "30", songs = "$track,$secondTrack"))
    val path = "$base/${room.id}"
    join(guest, room)
    val ready = send(dj, "$path/rounds/prepare").andExpect(status().isOk).json()
    val roundId = ready.read<Number>("$.round.id").toLong()
    val year = ready.read<Int>("$.round.song.year")
    val bucket = ready.read<String>("$.round.bucket")
    send(dj, "$path/rounds/start", round(roundId + 100)).andExpect(status().isConflict)
    send(dj, "$path/rounds/start", round(roundId))
        .andExpect(status().isOk)
        .andExpect(jsonPath("$.serverTime").value(clock.instant().toString()))
        .andExpect(jsonPath("$.round.endsAt").value(clock.instant().plusSeconds(30).toString()))
    send(late, "$base/join", """{"code":"${room.code}"}""").andExpect(status().isConflict)
    send(dj, "$path/players", """{"userId":"${late.user!!.id}"}""").andExpect(status().isConflict)
    send(guest, "$path/guess", guess(roundId + 100, year)).andExpect(status().isConflict)
    send(guest, "$path/guess", guess(roundId, year)).andExpect(status().isOk)
    clock.time.set(clock.instant().plusSeconds(29))
    timer.settleDueRounds()
    getAs(guest, path)
        .andExpect(jsonPath("$.phase").value("PLAYING"))
        .andExpect(jsonPath("$.serverTime").value(clock.instant().toString()))
        .andExpect(jsonPath("$.round.endsAt").value(clock.instant().plusSeconds(1).toString()))
    clock.time.set(clock.instant().plusSeconds(1))
    send(guest, "$path/guess", guess(roundId, year - 1)).andExpect(status().isConflict)
    timer.settleDueRounds()
    timer.settleDueRounds()
    send(dj, "$path/rounds/finish", round(roundId)).andExpect(status().isOk)
    val result = getAs(guest, path).andExpect(jsonPath("$.phase").value("REVEALED")).json()
    assertEquals(year, result.read<Int>("$.round.myGuess"))
    assertEquals(1, points(result, guest, bucket))
    join(late, room).andExpect(jsonPath("$.players.length()").value(3))
  }

  @Test
  fun `should reject invalid room inputs without adding a room`() {
    val dj = player("Validator")
    seedCatalog(config())
    listOf(
            config(name = " "),
            config(name = "x".repeat(201)),
            config(duration = "36"),
            config(target = 0),
        )
        .forEach { invalid -> send(dj, base, invalid).andExpect(status().isBadRequest) }
    getAs(dj, base).andExpect(content().json("[]"))
  }

  @Test
  fun `should update DJ settings with CSRF protection and delete only the selected room and its history`() {
    val dj = player("Controls DJ")
    val guest = player("Controls guest")
    val room = create(dj, config(songs = "$track,$secondTrack"))
    val other = create(dj)
    val path = "$base/${room.id}"
    val settings = """{"name":"Updated","type":"YEARS","durationSeconds":45,"targetPoints":5}"""
    mvc.perform(
            put("$path/settings")
                .with(user(subject(dj)))
                .contentType(MediaType.APPLICATION_JSON)
                .content(settings)
        )
        .andExpect(status().isForbidden)
    mvc.perform(
            put("$path/settings")
                .with(user(subject(guest)))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(settings)
        )
        .andExpect(status().isForbidden)
    mvc.perform(
            put("$path/settings")
                .with(user(subject(dj)))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(settings)
        )
        .andExpect(status().isOk)
        .andExpect(jsonPath("$.name").value("Updated"))
        .andExpect(jsonPath("$.durationSeconds").value(45))
    join(guest, room)
    send(dj, "$path/rounds/prepare").andExpect(status().isOk)
    val ready = getAs(dj, path).json()
    val roundId = ready.read<Number>("$.round.id").toLong()
    val year = ready.read<Int>("$.round.song.year")
    send(dj, "$path/rounds/start", round(roundId)).andExpect(status().isOk)
    send(guest, "$path/guess", guess(roundId, year)).andExpect(status().isOk)
    send(dj, "$path/rounds/finish", round(roundId)).andExpect(status().isOk)
    mvc.perform(delete(path).with(user(subject(dj)))).andExpect(status().isForbidden)
    mvc.perform(delete(path).with(user(subject(guest))).with(csrf()))
        .andExpect(status().isForbidden)
    mvc.perform(delete(path).with(user(subject(dj))).with(csrf())).andExpect(status().isNoContent)
    entityManager.flush()
    entityManager.clear()
    getAs(dj, path).andExpect(status().isNotFound)
    send(guest, "$base/join", """{"code":"${room.code}"}""").andExpect(status().isNotFound)
    getAs(dj, "$base/${other.id}").andExpect(status().isOk)
    getAs(dj, base).andExpect(jsonPath("$.length()").value(1))
    for (table in listOf("musical_bingo_members", "musical_bingo_rounds", "musical_bingo_scores")) {
      val count =
          entityManager
              .createNativeQuery("select count(*) from $table where bingo_id = :id")
              .setParameter("id", room.id)
              .singleResult as Number
      assertEquals(0, count.toInt())
    }
    val guesses =
        entityManager
            .createNativeQuery("select count(*) from musical_bingo_guesses where round_id = :id")
            .setParameter("id", roundId)
            .singleResult as Number
    assertEquals(0, guesses.toInt())
  }

  @Test
  fun `should keep playing after bingos reset only winners and never replay a song`() {
    val dj = player("Continuous DJ")
    val winner = player("Winner")
    val other = player("Other")
    val songs =
        listOf(
                track,
                secondTrack.replace("EUROPE", "BRAZIL").replace("2015", "1999"),
                track.replace("Northern Light", "Third Song"),
                track.replace("Northern Light", "Fourth Song"),
            )
            .joinToString(",")
    val room = create(dj, config(target = 2, songs = songs))
    val path = "$base/${room.id}"
    join(winner, room)
    join(other, room)
    send(dj, "$path/scores", score(winner, "1970_1989", 1)).andExpect(status().isOk)
    val played = mutableSetOf<String>()
    for (index in 0..3) {
      val ready = send(dj, "$path/rounds/prepare").andExpect(status().isOk).json()
      assertTrue(played.add(ready.read("$.round.song.name")))
      val roundId = ready.read<Number>("$.round.id").toLong()
      val year = ready.read<Int>("$.round.song.year")
      send(dj, "$path/rounds/start", round(roundId)).andExpect(status().isOk)
      send(winner, "$path/guess", guess(roundId, year)).andExpect(status().isOk)
      send(
              other,
              "$path/guess",
              guess(roundId, if (index == 0) year else if (year == 2000) 2001 else 2000),
          )
          .andExpect(status().isOk)
      val ended =
          send(dj, "$path/rounds/finish", round(roundId))
              .andExpect(status().isOk)
              .andExpect(jsonPath("$.phase").value(if (index == 3) "FINISHED" else "REVEALED"))
              .json()
      assertEquals(if (index % 2 == 1) 0 else 1, points(ended, winner, "1990_2009"))
      assertEquals(1, points(ended, other, "1990_2009"))
      if (index >= 1) assertEquals(0, points(ended, winner, "1970_1989"))
      val row =
          ended.read<List<Map<String, Any>>>("$.players").first { it["id"] == winner.id.toString() }
      assertEquals((index + 1) / 2, (row["bingoCount"] as Number).toInt())
      send(dj, "$path/rounds/finish", round(roundId)).andExpect(status().isOk)
    }
    assertEquals(4, played.size)
    send(dj, "$path/rounds/prepare").andExpect(status().isConflict)
    mvc.perform(delete(path).with(user(subject(dj))).with(csrf())).andExpect(status().isNoContent)
    val count =
        entityManager
            .createNativeQuery("select count(*) from musical_bingo_wins where bingo_id=:id")
            .setParameter("id", room.id)
            .singleResult as Number
    assertEquals(0, count.toInt())
  }

  @Test
  fun `should use all administrator songs for every room without accepting a playlist`() {
    val dj = player("Catalog DJ")
    send(dj, base, """{"name":"Empty","type":"YEARS","targetPoints":2}""")
        .andExpect(status().isConflict)
    create(dj, config(songs = "$track,$secondTrack"))
    val room =
        send(dj, base, """{"name":"Shared","type":"YEARS","targetPoints":2}""")
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.remainingSongs").value(2))
            .json()
    assertEquals(2, catalog.count())
    val id = room.read<Number>("$.id").toLong()
    mvc.perform(delete("$base/$id").with(user(subject(dj))).with(csrf()))
        .andExpect(status().isNoContent)
    assertEquals(2, catalog.count())
  }

  @Test
  fun `should skip duplicate catalog rows include newly added songs and finish only when exhausted`() {
    val dj = player("Catalog round host")
    val guest = player("Catalog round player")
    seedCatalog(config(songs = "$track,$secondTrack"))
    catalog.save(
        BingoSong(
            name = "Northern Light",
            artist = "Example Artist",
            year = 1999,
            region = BingoRegion.BRAZIL,
            link = "https://example.test/northern-light",
        )
    )
    val room =
        send(dj, base, """{"name":"Whole catalog","type":"YEARS","targetPoints":2}""")
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.remainingSongs").value(2))
            .json()
    val ref = RoomRef(room.read<Number>("$.id").toLong(), room.read<String>("$.code"))
    join(guest, ref)
    val path = "$base/${ref.id}"
    val played = mutableSetOf<String>()
    repeat(3) { index ->
      val ready = send(dj, "$path/rounds/prepare").andExpect(status().isOk).json()
      assertTrue(played.add(ready.read("$.round.song.name")))
      val roundId = ready.read<Number>("$.round.id").toLong()
      if (index == 0)
          catalog.save(
              BingoSong(
                  name = "New admin song",
                  artist = "Band",
                  year = 2000,
                  region = BingoRegion.LATAM,
              )
          )
      send(dj, "$path/rounds/start", round(roundId)).andExpect(status().isOk)
      send(dj, "$path/rounds/finish", round(roundId))
          .andExpect(status().isOk)
          .andExpect(jsonPath("$.phase").value(if (index == 2) "FINISHED" else "REVEALED"))
    }
    send(dj, "$path/rounds/prepare").andExpect(status().isConflict)
    assertEquals(3, played.size)
    assertEquals(4, catalog.count())
  }

  @Test
  fun `should discover only unlocked unfinished rooms without exposing their codes and join without a code`() {
    val dj = player("Public DJ")
    val guest = player("Browsing guest")
    val room = create(dj)
    val path = "$base/${room.id}"
    getAs(dj, path).andExpect(jsonPath("$.locked").value(false))
    getAs(guest, "$base/available")
        .andExpect(jsonPath("$[0].id").value(room.id))
        .andExpect(jsonPath("$[0].playerCount").value(1))
        .andExpect(jsonPath("$[*].code").isEmpty)
    getAs(dj, "$base/available").andExpect(content().json("[]"))
    getAs(guest, path).andExpect(status().isForbidden)
    mvc.perform(post("$path/join").with(user(subject(guest)))).andExpect(status().isForbidden)
    send(guest, "$path/join").andExpect(status().isOk)
    send(guest, "$path/join").andExpect(jsonPath("$.players.length()").value(2))
    getAs(guest, "$base/available").andExpect(content().json("[]"))
    getAs(guest, path).andExpect(status().isOk)
    val roundId = send(dj, "$path/rounds/prepare").json().read<Number>("$.round.id").toLong()
    send(dj, "$path/rounds/start", round(roundId)).andExpect(status().isOk)
    send(dj, "$path/rounds/finish", round(roundId)).andExpect(jsonPath("$.phase").value("FINISHED"))
    getAs(player("New browser"), "$base/available").andExpect(content().json("[]"))
  }

  @Test
  fun `should require the code for locked rooms and preserve joined players access across lock changes`() {
    val dj = player("Private DJ")
    val guest = player("Code guest")
    val outsider = player("Outsider")
    val room =
        create(dj, config(songs = "$track,$secondTrack").replaceFirst("{", "{\"locked\":true,"))
    val path = "$base/${room.id}"
    getAs(dj, path).andExpect(jsonPath("$.locked").value(true))
    getAs(outsider, "$base/available").andExpect(content().json("[]"))
    send(outsider, "$path/join").andExpect(status().isForbidden)
    getAs(outsider, path).andExpect(status().isForbidden)
    getAs(outsider, base).andExpect(content().json("[]"))
    join(guest, room)
    getAs(guest, path).andExpect(status().isOk)
    getAs(guest, base).andExpect(jsonPath("$[0].id").value(room.id))
    mvc.perform(
            put("$path/lock")
                .with(user(subject(dj)))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"locked":false}""")
        )
        .andExpect(status().isForbidden)
    mvc.perform(
            put("$path/lock")
                .with(user(subject(guest)))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"locked":false}""")
        )
        .andExpect(status().isForbidden)
    val roundId = send(dj, "$path/rounds/prepare").json().read<Number>("$.round.id").toLong()
    send(dj, "$path/rounds/start", round(roundId)).andExpect(status().isOk)
    for (locked in listOf(false, true)) {
      mvc.perform(
              put("$path/lock")
                  .with(user(subject(dj)))
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("""{"locked":$locked}""")
          )
          .andExpect(status().isOk)
          .andExpect(jsonPath("$.locked").value(locked))
          .andExpect(jsonPath("$.phase").value("PLAYING"))
      getAs(guest, path).andExpect(status().isOk)
      getAs(outsider, "$base/available")
          .andExpect(jsonPath("$.length()").value(if (locked) 0 else 1))
    }
    send(outsider, "$path/join").andExpect(status().isForbidden)
    send(dj, "$path/rounds/finish", round(roundId)).andExpect(status().isOk)
    join(outsider, room)
    getAs(outsider, path).andExpect(status().isOk)
  }

  @Test
  fun `should add room only guests score them manually and delete only that rooms guests`() {
    val dj = player("Guest host")
    val registered = player("Registered member")
    val santaGuest =
        players.saveAndFlush(Player(name = "Secret Santa guest", phoneNumber = "+5582999999999"))
    val first = create(dj, config(target = 2))
    val second = create(dj)
    val path = "$base/${first.id}"
    join(registered, first)
    mvc.perform(
            post("$path/guests")
                .with(user(subject(dj)))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"No CSRF"}""")
        )
        .andExpect(status().isForbidden)
    send(registered, "$path/guests", """{"name":"Not allowed"}""").andExpect(status().isForbidden)
    val added =
        send(dj, "$path/guests", """{"name":"  Marina sem conta  "}""")
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.players.length()").value(3))
            .json()
    val guestRow =
        added.read<List<Map<String, Any>>>("$.players").single { it["name"] == "Marina sem conta" }
    assertEquals(true, guestRow["guest"])
    val guestId = UUID.fromString(guestRow["id"] as String)
    val guest = players.findById(guestId).orElseThrow()
    assertEquals(first.id, guest.bingoRoomId)
    assertNull(guest.user)
    assertNull(guest.phoneNumber)
    val elsewhere =
        send(dj, "$base/${second.id}/guests", """{"name":"Marina sem conta"}""")
            .andExpect(status().isOk)
            .json()
    val elsewhereId =
        UUID.fromString(
            elsewhere.read<List<Map<String, Any>>>("$.players").single { it["guest"] == true }["id"]
                as String
        )
    assertNotEquals(guestId, elsewhereId)
    getAs(dj, "$base/${second.id}/candidates")
        .andExpect(jsonPath("$[?(@.name == 'Marina sem conta')]").isEmpty)
    getAs(dj, "/api/v1/players").andExpect(jsonPath("$[?(@.name == 'Marina sem conta')]").isEmpty)
    send(dj, "$base/${second.id}/players", """{"userId":"$guestId"}""")
        .andExpect(status().isNotFound)
    send(dj, "$base/${second.id}/scores", score(guest, "1990_2009", 1))
        .andExpect(status().isForbidden)
    send(registered, "$path/scores", score(guest, "1990_2009", 1)).andExpect(status().isForbidden)
    send(dj, "$path/scores", score(guest, "EUROPE", 1)).andExpect(status().isBadRequest)
    send(dj, "$path/scores", score(guest, "1970_1989", 1)).andExpect(status().isOk)
    send(dj, "$path/scores", score(guest, "1990_2009", 1)).andExpect(status().isOk)
    val reduced =
        send(dj, "$path/scores", score(guest, "1990_2009", -1)).andExpect(status().isOk).json()
    assertEquals(0, points(reduced, guest, "1990_2009"))
    send(dj, "$path/scores", score(guest, "1990_2009", 1)).andExpect(status().isOk)
    val bingo =
        send(dj, "$path/scores", score(guest, "1990_2009", 1)).andExpect(status().isOk).json()
    assertEquals(0, points(bingo, guest, "1990_2009"))
    assertEquals(0, points(bingo, guest, "1970_1989"))
    assertEquals(
        1,
        bingo
            .read<List<Map<String, Any>>>("$.players")
            .single { it["id"] == guestId.toString() }["bingoCount"],
    )
    mvc.perform(delete(path).with(user(subject(dj))).with(csrf())).andExpect(status().isNoContent)
    entityManager.clear()
    assertFalse(players.existsById(guestId))
    assertTrue(players.existsById(elsewhereId))
    assertTrue(players.existsById(dj.id))
    assertTrue(players.existsById(registered.id))
    assertTrue(players.existsById(santaGuest.id))
    mvc.perform(delete("$base/${second.id}").with(user(subject(dj))).with(csrf()))
        .andExpect(status().isNoContent)
    entityManager.clear()
    assertFalse(players.existsById(elsewhereId))
  }

  @Test
  fun `should reject invalid names full rooms and additions during rounds without leaving orphan guests`() {
    val dj = player("Validation host")
    val room = create(dj)
    val path = "$base/${room.id}"
    fun guestCount() =
        (entityManager
                .createNativeQuery("select count(*) from players where bingo_room_id=:id")
                .setParameter("id", room.id)
                .singleResult as Number)
            .toInt()
    send(dj, "$path/guests", """{"name":"   "}""").andExpect(status().isBadRequest)
    send(dj, "$path/guests", """{"name":"${"x".repeat(101)}"}""").andExpect(status().isBadRequest)
    assertEquals(0, guestCount())
    send(dj, "$path/guests", """{"name":"A guest"}""").andExpect(status().isOk)
    val roundId = send(dj, "$path/rounds/prepare").json().read<Number>("$.round.id").toLong()
    send(dj, "$path/guests", """{"name":"During prepared round"}""").andExpect(status().isConflict)
    send(dj, "$path/rounds/start", round(roundId)).andExpect(status().isOk)
    send(dj, "$path/guests", """{"name":"During playback"}""").andExpect(status().isConflict)
    assertEquals(1, guestCount())
    send(dj, "$path/rounds/finish", round(roundId)).andExpect(status().isOk)
    send(dj, "$path/guests", """{"name":"After finish"}""").andExpect(status().isConflict)
    assertEquals(1, guestCount())
    val finished = getAs(dj, path).json()
    val finalGuestId =
        finished.read<List<Map<String, Any>>>("$.players").single { it["guest"] == true }["id"]
            as String
    val finalGuest = players.findById(UUID.fromString(finalGuestId)).orElseThrow()
    send(dj, "$path/scores", score(finalGuest, "1990_2009", 1))
        .andExpect(status().isOk)
        .andExpect(jsonPath("$.phase").value("FINISHED"))
    val scored = getAs(dj, path).json()
    assertEquals(1, points(scored, finalGuest, "1990_2009"))
    val full = create(dj)
    repeat(49) {
      val guest = players.save(Player(name = "Guest $it", bingoRoomId = full.id))
      entityManager.persist(BingoMember(bingoId = full.id, playerId = guest.id))
    }
    send(dj, "$base/${full.id}/guests", """{"name":"Overflow"}""").andExpect(status().isConflict)
    val fullCount =
        entityManager
            .createNativeQuery("select count(*) from players where bingo_room_id=:id")
            .setParameter("id", full.id)
            .singleResult as Number
    assertEquals(49, fullCount.toInt())
  }

  @Test
  fun `should combine selected regions persist filters and finish after eligible songs without repeats`() {
    val dj = player("Brazil host")
    val guest = player("Brazil guest")
    catalog.saveAll(
        listOf(
            BingoSong(
                name = "Brazil old",
                artist = "Artist",
                year = 1977,
                region = BingoRegion.BRAZIL,
            ),
            BingoSong(
                name = "Brazil new",
                artist = "Artist",
                year = 2019,
                region = BingoRegion.BRAZIL,
            ),
            BingoSong(name = "Europe", artist = "Artist", year = 1999, region = BingoRegion.EUROPE),
        )
    )
    catalog.saveAll(
        listOf(
            BingoSong(
                name = "North America",
                artist = "Artist",
                year = 1964,
                region = BingoRegion.NORTH_AMERICA,
            ),
            BingoSong(
                name = "Excluded Asia",
                artist = "Artist",
                year = 1999,
                region = BingoRegion.ASIA_EASTERN,
            ),
        )
    )
    val body =
        """{"name":"Three regions","targetPoints":3,"regionFilters":["BRAZIL","NORTH_AMERICA","EUROPE","BRAZIL"]}"""
    val json =
        send(dj, base, body)
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.type").value("YEARS"))
            .andExpect(
                jsonPath(
                    "$.regionFilters",
                    org.hamcrest.Matchers.containsInAnyOrder("BRAZIL", "NORTH_AMERICA", "EUROPE"),
                )
            )
            .andExpect(jsonPath("$.remainingSongs").value(4))
            .andExpect(jsonPath("$.buckets.length()").value(4))
            .json()
    val room = RoomRef(json.read<Number>("$.id").toLong(), json.read<String>("$.code"))
    val path = "$base/${room.id}"
    entityManager.flush()
    entityManager.clear()
    getAs(dj, base).andExpect(jsonPath("$[0].regionFilters.length()").value(3))
    getAs(guest, "$base/available").andExpect(jsonPath("$[0].regionFilters.length()").value(3))
    join(guest, room)
    mvc.perform(
            put("$path/settings")
                .with(user(subject(dj)))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Updated","durationSeconds":null,"targetPoints":3}""")
        )
        .andExpect(status().isOk)
        .andExpect(
            jsonPath(
                "$.regionFilters",
                org.hamcrest.Matchers.containsInAnyOrder("BRAZIL", "NORTH_AMERICA", "EUROPE"),
            )
        )
    send(dj, "$path/scores", score(guest, "BRAZIL", 1)).andExpect(status().isBadRequest)
    val buckets = mutableSetOf<String>()
    val playedSongs = mutableSetOf<String>()
    val playedRegions = mutableSetOf<String>()
    repeat(4) { index ->
      val ready =
          send(dj, "$path/rounds/prepare")
              .andExpect(status().isOk)
              .andExpect(
                  jsonPath(
                      "$.round.song.region",
                      org.hamcrest.Matchers.isIn(listOf("BRAZIL", "NORTH_AMERICA", "EUROPE")),
                  )
              )
              .json()
      assertTrue(playedSongs.add(ready.read<String>("$.round.song.name")))
      playedRegions.add(ready.read<String>("$.round.song.region"))
      val bucket = ready.read<String>("$.round.bucket")
      buckets.add(bucket)
      val id = ready.read<Number>("$.round.id").toLong()
      val year = ready.read<Int>("$.round.song.year")
      send(dj, "$path/rounds/start", round(id)).andExpect(status().isOk)
      send(guest, "$path/guess", guess(id, year)).andExpect(status().isOk)
      val ended =
          send(dj, "$path/rounds/finish", round(id))
              .andExpect(status().isOk)
              .andExpect(jsonPath("$.phase").value(if (index < 3) "REVEALED" else "FINISHED"))
              .andExpect(jsonPath("$.remainingSongs").value(3 - index))
              .json()
      assertEquals(1, points(ended, guest, bucket))
    }
    assertEquals(setOf("UP_TO_1969", "1970_1989", "1990_2009", "2010_PLUS"), buckets)
    assertEquals(setOf("BRAZIL", "NORTH_AMERICA", "EUROPE"), playedRegions)
    send(dj, "$path/rounds/prepare").andExpect(status().isConflict)
    assertEquals(5, catalog.count())
    mvc.perform(delete(path).with(user(subject(dj))).with(csrf())).andExpect(status().isNoContent)
    entityManager.flush()
    assertEquals(
        0L,
        (entityManager.createNativeQuery("SELECT COUNT(*) FROM musical_bingo_regions").singleResult
                as Number)
            .toLong(),
    )
  }

  @Test
  fun `should default to all regions reject removed game modes and reject unmatched region filters`() {
    val dj = player("Filter validation host")
    catalog.saveAll(
        listOf(
            BingoSong(name = "Brazil", artist = "Artist", year = 1999, region = BingoRegion.BRAZIL),
            BingoSong(name = "Europe", artist = "Artist", year = 2001, region = BingoRegion.EUROPE),
        )
    )
    send(dj, base, """{"name":"All","targetPoints":3}""")
        .andExpect(status().isCreated)
        .andExpect(jsonPath("$.type").value("YEARS"))
        .andExpect(jsonPath("$.regionFilters").isEmpty)
        .andExpect(jsonPath("$.remainingSongs").value(2))
    send(dj, base, """{"name":"Explicit all","targetPoints":3,"regionFilters":[]}""")
        .andExpect(status().isCreated)
        .andExpect(jsonPath("$.regionFilters").isEmpty)
        .andExpect(jsonPath("$.remainingSongs").value(2))
    send(dj, base, """{"name":"Invalid","type":"REGIONS","targetPoints":3}""")
        .andExpect(status().isBadRequest)
    send(dj, base, """{"name":"Invalid","targetPoints":3,"regionFilters":["UNKNOWN"]}""")
        .andExpect(status().isBadRequest)
    send(
            dj,
            base,
            """{"name":"Empty region","targetPoints":3,"regionFilters":["ASIA_EASTERN","LATAM"]}""",
        )
        .andExpect(status().isConflict)
    getAs(dj, base).andExpect(jsonPath("$.length()").value(2))
  }

  @Test
  fun `should validate only matching catalog songs for Spotify playback`() {
    val dj = player("Filtered Spotify host")
    catalog.saveAll(
        listOf(
            BingoSong(
                name = "Brazil",
                artist = "Artist",
                year = 1999,
                region = BingoRegion.BRAZIL,
                link = "https://open.spotify.com/track/1234567890123456789012",
            ),
            BingoSong(name = "Europe", artist = "Artist", year = 1999, region = BingoRegion.EUROPE),
        )
    )
    send(
            dj,
            base,
            """{"name":"Brazil Spotify","targetPoints":3,"regionFilters":["BRAZIL"],"playbackMode":"SPOTIFY","deviceId":"pc"}""",
        )
        .andExpect(status().isCreated)
        .andExpect(jsonPath("$.remainingSongs").value(1))
    send(
            dj,
            base,
            """{"name":"All Spotify","targetPoints":3,"playbackMode":"SPOTIFY","deviceId":"pc"}""",
        )
        .andExpect(status().isBadRequest)
  }

  @Test
  fun `should admit new members while prepared without leaking the song or accepting early guesses`() {
    val dj = player("Ready DJ")
    val room = create(dj)
    val path = "$base/${room.id}"
    join(player("First guest"), room)
    val ready = send(dj, "$path/rounds/prepare").andExpect(status().isOk).json()
    val id = ready.read<Number>("$.round.id").toLong()
    val guest = player("Arriving guest")
    send(guest, "$path/join")
        .andExpect(status().isOk)
        .andExpect(jsonPath("$.phase").value("PREPARED"))
        .andExpect(jsonPath("$.round.song").doesNotExist())
        .andExpect(jsonPath("$.players.length()").value(3))
    send(guest, "$path/join").andExpect(jsonPath("$.players.length()").value(3))
    send(guest, "$path/guess", guess(id, 2001)).andExpect(status().isConflict)
    send(dj, "$path/rounds/start", round(id)).andExpect(status().isOk)
    send(player("During song"), "$path/join").andExpect(status().isConflict)
    send(guest, "$path/join").andExpect(status().isOk)
    getAs(guest, path).andExpect(jsonPath("$.round.song").doesNotExist())
    send(guest, "$path/guess", guess(id, 2001)).andExpect(status().isOk)
    send(dj, "$path/rounds/finish", round(id)).andExpect(status().isOk)
    send(player("After game"), "$path/join").andExpect(status().isConflict)
  }

  private fun player(name: String): Player =
      players.saveAndFlush(
          Player(name = name, user = User(name = name, email = "${UUID.randomUUID()}@bingo.test"))
      )

  private fun subject(player: Player): String = player.user!!.id.toString()

  private fun getAs(player: Player, path: String): ResultActions =
      mvc.perform(get(path).with(user(subject(player))))

  private fun send(player: Player, path: String, body: String = ""): ResultActions =
      mvc.perform(
          post(path)
              .with(user(subject(player)))
              .with(csrf())
              .contentType(MediaType.APPLICATION_JSON)
              .content(body),
      )

  private fun points(json: DocumentContext, player: Player, bucket: String): Int {
    val row =
        json.read<List<Map<String, Any>>>("$.players").single { it["id"] == player.id.toString() }
    val scores = row["scores"] as Map<*, *>
    return (scores[bucket] as Number).toInt()
  }

  private fun ResultActions.json() = JsonPath.parse(andReturn().response.contentAsString)

  private fun seedCatalog(body: String) {
    val rows = JsonPath.parse(body).read<List<Map<String, Any?>>>("$.playlist.songs")
    rows.forEach { row ->
      if (
          catalog.findAll().none {
            it.name == row["name"] && it.artist == row["artist"] && it.year == row["year"]
          }
      )
          catalog.save(
              BingoSong(
                  name = row["name"] as String,
                  artist = row["artist"] as String,
                  year = (row["year"] as Number).toInt(),
                  region = BingoRegion.valueOf(row["region"] as String),
                  link = row["link"] as String?,
              )
          )
    }
  }

  private fun create(dj: Player, body: String = config()): RoomRef {
    seedCatalog(body)
    val json =
        send(dj, base, JsonPath.parse(body).delete("$.playlist").jsonString())
            .andExpect(status().is2xxSuccessful)
            .json()
    assertEquals("LOBBY", json.read<String>("$.phase"))
    assertEquals(dj.id.toString(), json.read<String>("$.mePlayerId"))
    return RoomRef(json.read<Number>("$.id").toLong(), json.read<String>("$.code"))
  }

  private fun join(player: Player, room: RoomRef) =
      send(player, "$base/join", """{"code":"${room.code}"}""").andExpect(status().isOk)

  private fun round(roundId: Long) = """{"roundId":$roundId}"""

  private fun guess(roundId: Long, year: Int) = """{"roundId":$roundId,"year":$year}"""

  private fun score(player: Player, bucket: String, points: Int) =
      """{"playerId":"${player.id}","bucket":"$bucket","delta":$points}"""

  private fun config(
      name: String = "Family bingo",
      type: String = "YEARS",
      target: Int = 3,
      duration: String = "null",
      songs: String = track,
  ) =
      """{"name":"$name","type":"$type","targetPoints":$target,"durationSeconds":$duration,
         |"playlist":{"name":"House playlist","songs":[$songs]}}"""
          .trimMargin()

  private data class RoomRef(val id: Long, val code: String)

  companion object {
    const val track =
        """{"name":"Northern Light","artist":"Example Artist","year":1999,"region":"BRAZIL","link":"https://example.test/northern-light"}"""
    const val secondTrack =
        """{"name":"Next Horizon","artist":"Another Artist","year":2015,"region":"EUROPE"}"""
  }
}
